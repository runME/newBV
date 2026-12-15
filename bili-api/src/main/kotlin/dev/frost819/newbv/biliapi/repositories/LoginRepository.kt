package dev.frost819.newbv.biliapi.repositories

import dev.frost819.newbv.biliapi.entity.login.Captcha
import dev.frost819.newbv.biliapi.entity.login.QrLoginData
import dev.frost819.newbv.biliapi.entity.login.QrLoginResult
import dev.frost819.newbv.biliapi.entity.login.QrLoginState
import dev.frost819.newbv.biliapi.entity.login.SmsLoginResult
import dev.frost819.newbv.biliapi.entity.login.WebCookieRenewal
import dev.frost819.newbv.biliapi.entity.login.WebCookies
import dev.frost819.newbv.biliapi.entity.login.WebCredentials
import dev.frost819.newbv.biliapi.http.BiliPassportHttpApi
import dev.frost819.newbv.biliapi.http.CookieCredentials
import dev.frost819.newbv.biliapi.http.entity.AuthFailureException
import dev.frost819.newbv.biliapi.http.util.correspondPath
import dev.frost819.newbv.biliapi.util.BiliLogger
import io.ktor.http.Cookie
import io.ktor.util.date.toJvmDate
import java.util.Date
import java.util.UUID

/** B 站服务端返回：当前账号不支持 TV 端登录。 */
private const val ACCOUNT_NOT_SUPPORTED = 48007

/** 48007 的用户提示：说明是账号限制。 */
private const val ACCOUNT_NOT_SUPPORTED_MESSAGE = "当前账号无法登录"

class LoginRepository {
    private val logger = BiliLogger

    /**
     * 请求扫码登录的二维码，仅支持 Http 接口使用
     */
    suspend fun requestWebQrLogin(): QrLoginData {
        val response = BiliPassportHttpApi.getWebQRUrl().getResponseData()
        return QrLoginData(
            url = response.url,
            key = response.qrcodeKey,
        )
    }

    /**
     * 检查扫码登录情况
     *
     * @param qrcodeKey 二维码内容
     */
    suspend fun checkWebQrLoginState(qrcodeKey: String): QrLoginResult {
        val (response, cookies) = BiliPassportHttpApi.loginWithWebQR(qrcodeKey)
        val responseData = response.getResponseData()
        var resultCookies: WebCookies? = null
        val resultState =
            when (responseData.code) {
                0 -> {
                    resultCookies = cookies.toWebCookies()
                    QrLoginState.Success
                }

                86101 -> QrLoginState.WaitingForScan
                86090 -> QrLoginState.WaitingForConfirm
                86038 -> QrLoginState.Expired
                else -> QrLoginState.Unknown
            }
        // data.refresh_token 是 Cookie 的刷新口令（网页上的 ac_time_value），续期 Cookie 时要用，得存下来
        return QrLoginResult(
            state = resultState,
            accessToken = null,
            refreshToken = responseData.refreshToken.takeIf { resultState == QrLoginState.Success },
            cookies = resultCookies,
            message = responseData.message,
        )
    }

    /**
     * 续期 Web 端的 Cookie：问服务端要不要刷新，要就换一套新的回来。
     *
     * 是接口文档「Web 端 Cookie 刷新」四步里的前三步（查状态、取实时刷新口令、换新 Cookie）。
     * 第四步「确认更新」在 [confirmWebCookieRenewal]，没有放在这里：确认之后旧 Cookie 就作废了，
     * 而新 Cookie 这时还只在内存里——调用方要先把它存下来再去确认。
     *
     * 换到新 Cookie 之前失败（口令对不上、超时）不会影响旧 Cookie：服务端没有收到确认，旧的就还能用。
     *
     * @param credentials 当前这一套 Web Cookie 和登录时拿到的刷新口令
     * @return 不用刷新时是 [WebCookieRenewal.NotNeeded]，否则是带着新 Cookie 的 [WebCookieRenewal.Refreshed]
     * @throws AuthFailureException Cookie 已经失效（-101），要重新登录
     * @throws IllegalStateException 服务端拒绝了其中一步，或页面上没找到实时刷新口令
     * @throws kotlinx.coroutines.CancellationException 协程被取消时原样抛出
     */
    suspend fun renewWebCookie(credentials: WebCredentials): WebCookieRenewal {
        val auth = credentials.cookies.toCookieCredentials()
        val info = BiliPassportHttpApi.getWebCookieInfo(auth).getResponseData()
        if (!info.refresh) return WebCookieRenewal.NotNeeded

        val page = BiliPassportHttpApi.getCorrespondPage(correspondPath(info.timestamp), auth)
        val refreshCsrf =
            REFRESH_CSRF_REGEX.find(page)?.groupValues?.get(1)
                ?: throw IllegalStateException("refresh_csrf not found in correspond page")
        val (response, cookies) = BiliPassportHttpApi.refreshWebCookie(auth, refreshCsrf, credentials.refreshToken)
        // 先看业务码再解析 Cookie：被拒绝的响应里没有新 Cookie，先解析会把「被拒绝」盖成「Cookie 缺字段」
        val newRefreshToken = response.getResponseData().refreshToken
        return WebCookieRenewal.Refreshed(cookies.toWebCookies(), newRefreshToken)
    }

    /**
     * 续期 Web Cookie 的第四步：确认更新，让旧的刷新口令对应的那一套 Cookie 作废。
     *
     * 调用之前必须已经把 [credentials] 这一套新 Cookie 存下来了。
     *
     * @param credentials 新的这一套 Cookie
     * @param oldRefreshToken 换之前用的刷新口令，不是换完拿到的新值
     * @return 是否确认成功
     * @throws AuthFailureException 新 Cookie 不可用（-101）
     * @throws kotlinx.coroutines.CancellationException 协程被取消时原样抛出
     */
    suspend fun confirmWebCookieRenewal(
        credentials: WebCredentials,
        oldRefreshToken: String,
    ): Boolean =
        BiliPassportHttpApi
            .confirmWebCookieRefresh(credentials.cookies.toCookieCredentials(), oldRefreshToken)
            .code == 0

    /**
     * 请求扫码登录的二维码，支持 Http+gRPC 接口使用
     */
    suspend fun requestAppQrLogin(): QrLoginData {
        val response =
            BiliPassportHttpApi
                .getAppQRUrl(
                    localId = "0",
                    ts = (System.currentTimeMillis() / 1000).toInt(),
                    mobiApp = "android_hd",
                ).getResponseData()
        return QrLoginData(
            url = response.url,
            key = response.authCode,
        )
    }

    /**
     * 检查扫码登录情况
     *
     * @param authCode 二维码内容
     */
    suspend fun checkAppQrLoginState(authCode: String): QrLoginResult {
        val response =
            BiliPassportHttpApi.loginWithAppQR(
                authCode = authCode,
                localId = "0",
                ts = (System.currentTimeMillis() / 1000).toInt(),
            )
        // 登录成功时响应里带 access_token、refresh_token 与全部 Cookie，只能记业务码，不能记整个响应
        logger.debug { "App QR login poll: code=${response.code}" }
        var resultCookies: WebCookies? = null
        val resultState =
            when (response.code) {
                0 -> {
                    resultCookies =
                        WebCookies(
                            dedeUserId =
                                response
                                    .getResponseData()
                                    .cookieInfo.cookies
                                    .find { it.name == "DedeUserID" }
                                    ?.value
                                    ?.toLong()
                                    ?: throw IllegalArgumentException("Cookie DedeUserID not found"),
                            dedeUserIdCkMd5 =
                                response
                                    .getResponseData()
                                    .cookieInfo.cookies
                                    .find { it.name == "DedeUserID__ckMd5" }
                                    ?.value
                                    ?: throw IllegalArgumentException("Cookie DedeUserID__ckMd5 not found"),
                            sid =
                                response
                                    .getResponseData()
                                    .cookieInfo.cookies
                                    .find { it.name == "sid" }
                                    ?.value
                                    ?: throw IllegalArgumentException("Cookie sid not found"),
                            biliJct =
                                response
                                    .getResponseData()
                                    .cookieInfo.cookies
                                    .find { it.name == "bili_jct" }
                                    ?.value
                                    ?: throw IllegalArgumentException("Cookie bili_jct not found"),
                            sessData =
                                response
                                    .getResponseData()
                                    .cookieInfo.cookies
                                    .find { it.name == "SESSDATA" }
                                    ?.value
                                    ?: throw IllegalArgumentException("Cookie SESSDATA not found"),
                            expiredDate =
                                Date(
                                    response
                                        .getResponseData()
                                        .cookieInfo.cookies
                                        .first()
                                        .expires * 1000L,
                                ),
                        )
                    QrLoginState.Success
                }

                86039 -> QrLoginState.WaitingForScan
                86090 -> QrLoginState.WaitingForConfirm
                86038 -> QrLoginState.Expired
                ACCOUNT_NOT_SUPPORTED -> QrLoginState.Error
                else -> QrLoginState.Unknown
            }
        return QrLoginResult(
            state = resultState,
            accessToken = response.data?.accessToken,
            refreshToken = response.data?.refreshToken,
            cookies = resultCookies,
            message =
                if (response.code == ACCOUNT_NOT_SUPPORTED) {
                    ACCOUNT_NOT_SUPPORTED_MESSAGE
                } else {
                    response.message
                },
        )
    }

    /**
     * 申请 captcha 验证码
     */
    suspend fun getCaptcha(): Captcha {
        val captchaData = BiliPassportHttpApi.getCaptcha().getResponseData()
        return Captcha(
            token = captchaData.token,
            challenge = captchaData.geetest.challenge,
            gt = captchaData.geetest.gt,
        )
    }

    fun generateLoginSessionId() = UUID.randomUUID().toString().replace("-", "")

    /**
     * 请求验证码
     */
    suspend fun requestSms(
        phone: Long,
        loginSessionId: String,
        buvid: String,
        recaptchaToken: String? = null,
        geetestChallenge: String? = null,
        geetestValidate: String? = null,
    ): SendSmsResult {
        val response =
            BiliPassportHttpApi.sendSms(
                cid = 86,
                tel = phone,
                loginSessionId = loginSessionId,
                recaptchaToken = recaptchaToken,
                geeChallenge = geetestChallenge,
                geeValidate = geetestValidate,
                geeSeccode = "$geetestValidate|jordan",
                channel = "bili",
                buvid = buvid,
                statistics = """{"appId":1,"platform":3,"version":"7.27.0","abtest":""}""",
                ts = System.currentTimeMillis() / 1000,
            )
        return if (response.code == 0 && response.data != null) {
            if (response.data.captchaKey != "") {
                SendSmsResult(
                    state = SendSmsState.Success,
                    captchaKey = response.data.captchaKey,
                )
            } else {
                SendSmsResult(
                    state = SendSmsState.RecaptchaRequire,
                    recaptchaUrl = response.data.recaptchaUrl,
                )
            }
        } else {
            SendSmsResult(
                state = SendSmsState.Error,
                message = response.message,
            )
        }
    }

    /**
     * 验证码登录
     */
    suspend fun loginWithSms(
        phone: Long,
        loginSessionId: String,
        code: Int,
        captchaKey: String,
    ): SmsLoginResult {
        val response =
            BiliPassportHttpApi
                .loginWithSms(
                    cid = 86,
                    tel = phone,
                    loginSessionId = loginSessionId,
                    code = code,
                    captchaKey = captchaKey,
                ).getResponseData()
        return SmsLoginResult.fromSmsLoginResponse(response)
    }
}

data class SendSmsResult(
    val state: SendSmsState,
    val message: String = "",
    val captchaKey: String? = null,
    val recaptchaUrl: String? = null,
)

enum class SendSmsState {
    Ready,
    Error,
    Success,
    RecaptchaRequire,
}

/** 对应页面里放实时刷新口令的标签：`<div id="1-name">口令</div>`。 */
private val REFRESH_CSRF_REGEX = Regex("""id="1-name">\s*([^<]+?)\s*<""")

/**
 * 从响应头里挑出登录用的 Cookie。
 *
 * @throws IllegalArgumentException 缺了哪一个，或没有过期时间
 */
private fun List<Cookie>.toWebCookies(): WebCookies {
    fun valueOf(name: String): String =
        find { it.name == name }?.value ?: throw IllegalArgumentException("Cookie $name not found")
    return WebCookies(
        dedeUserId = valueOf("DedeUserID").toLong(),
        dedeUserIdCkMd5 = valueOf("DedeUserID__ckMd5"),
        sid = valueOf("sid"),
        biliJct = valueOf("bili_jct"),
        sessData = valueOf("SESSDATA"),
        expiredDate = firstNotNullOf { it.expires }.toJvmDate(),
    )
}

private fun WebCookies.toCookieCredentials(): CookieCredentials =
    CookieCredentials(dedeUserId = dedeUserId, biliJct = biliJct, sessData = sessData)
