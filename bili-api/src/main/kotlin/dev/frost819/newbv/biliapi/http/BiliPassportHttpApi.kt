package dev.frost819.newbv.biliapi.http

import dev.frost819.newbv.biliapi.http.entity.BiliResponse
import dev.frost819.newbv.biliapi.http.entity.BiliResponseWithoutData
import dev.frost819.newbv.biliapi.http.entity.login.CaptchaData
import dev.frost819.newbv.biliapi.http.entity.login.WebCookieInfoData
import dev.frost819.newbv.biliapi.http.entity.login.WebCookieRefreshData
import dev.frost819.newbv.biliapi.http.entity.login.qr.AppQRDataRequest
import dev.frost819.newbv.biliapi.http.entity.login.qr.AppQRLoginData
import dev.frost819.newbv.biliapi.http.entity.login.qr.RequestWebQRData
import dev.frost819.newbv.biliapi.http.entity.login.qr.WebQRLoginData
import dev.frost819.newbv.biliapi.http.entity.login.sms.SendSmsResponse
import dev.frost819.newbv.biliapi.http.entity.login.sms.SmsLoginResponse
import dev.frost819.newbv.biliapi.http.plugins.BiliUserAgent
import dev.frost819.newbv.biliapi.http.util.REQUEST_RETRY_COUNT
import dev.frost819.newbv.biliapi.http.util.REQUEST_TIMEOUT_MS
import dev.frost819.newbv.biliapi.http.util.SOCKET_TIMEOUT_MS
import dev.frost819.newbv.biliapi.http.util.encApiSign
import dev.frost819.newbv.biliapi.http.util.shouldRetryOnException
import dev.frost819.newbv.biliapi.http.util.useSharedBiliClient
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.compression.ContentEncoding
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Cookie
import io.ktor.http.HttpHeaders
import io.ktor.http.Parameters
import io.ktor.http.URLProtocol
import io.ktor.http.setCookie
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json

object BiliPassportHttpApi {
    private lateinit var client: HttpClient

    init {
        createClient()
    }

    private fun createClient() {
        client =
            HttpClient(OkHttp) {
                engine {
                    useSharedBiliClient()
                }
                BiliUserAgent()
                install(ContentNegotiation) {
                    json(
                        Json {
                            coerceInputValues = true
                            ignoreUnknownKeys = true
                            prettyPrint = true
                        },
                    )
                }
                install(ContentEncoding) {
                    deflate(1.0F)
                    gzip(0.9F)
                }
                // 与 BiliHttpApi 一致：整体请求超时由 Ktor 兜底，只重试幂等请求（这类接口里的 POST 不重放）
                install(HttpRequestRetry) {
                    retryOnExceptionIf(maxRetries = REQUEST_RETRY_COUNT) { request, cause ->
                        shouldRetryOnException(request, cause)
                    }
                }
                install(HttpTimeout) {
                    requestTimeoutMillis = REQUEST_TIMEOUT_MS
                    socketTimeoutMillis = SOCKET_TIMEOUT_MS
                }
                defaultRequest {
                    url {
                        host = "passport.bilibili.com"
                        protocol = URLProtocol.HTTPS
                    }
                }
            }.apply {
                encApiSign()
            }
    }

    /**
     * 申请二维码（Web）
     */
    suspend fun getWebQRUrl(): BiliResponse<RequestWebQRData> =
        client.get("/x/passport-login/web/qrcode/generate").body()

    /**
     * 使用[qrcodeKey]进行二维码登录
     */
    suspend fun loginWithWebQR(qrcodeKey: String): Pair<BiliResponse<WebQRLoginData>, List<Cookie>> {
        val loginResponse =
            client.get("/x/passport-login/web/qrcode/poll") {
                parameter("qrcode_key", qrcodeKey)
            }
        return Pair(loginResponse.body(), loginResponse.setCookie())
    }

    /**
     * 申请二维码（App）
     */
    suspend fun getAppQRUrl(
        localId: String? = null,
        ts: Int,
        mobiApp: String? = null,
    ): BiliResponse<AppQRDataRequest> =
        client
            .post("/x/passport-tv-login/qrcode/auth_code") {
                setBody(
                    FormDataContent(
                        Parameters.build {
                            localId?.let { append("local_id", it) }
                            append("ts", "$ts")
                            mobiApp?.let { append("mobi_app", it) }
                        },
                    ),
                )
            }.body()

    /**
     * 使用[authCode]进行二维码登录
     */
    suspend fun loginWithAppQR(
        authCode: String,
        localId: String? = null,
        ts: Int,
    ): BiliResponse<AppQRLoginData> =
        client
            .post("/x/passport-tv-login/qrcode/poll") {
                setBody(
                    FormDataContent(
                        Parameters.build {
                            append("auth_code", authCode)
                            localId?.let { append("local_id", it) }
                            append("ts", "$ts")
                        },
                    ),
                )
            }.body()

    /**
     * 申请 captcha 验证码
     *
     * @param source 获取来源 已知：main_web
     */
    suspend fun getCaptcha(source: String? = null): BiliResponse<CaptchaData> =
        client
            .get("/x/passport-login/captcha") {
                source?.let { parameter("source", it) }
            }.body()

    /**
     * 发送短信验证码
     *
     * @param cid 国际冠字码
     * @param tel 手机号码
     * @param loginSessionId 登录标识 uuid去掉'-'后得到
     * @param channel 一般固定值为"bili"
     * @param buvid
     * @param statistics 一般固定为{"appId":1,"platform":3,"version":"7.27.0","abtest":""}
     */
    suspend fun sendSms(
        cid: Long,
        tel: Long,
        loginSessionId: String,
        recaptchaToken: String? = null,
        geeChallenge: String? = null,
        geeValidate: String? = null,
        geeSeccode: String? = null,
        channel: String,
        buvid: String,
        statistics: String,
        ts: Long,
    ): BiliResponse<SendSmsResponse> =
        client
            .post("/x/passport-login/sms/send") {
                setBody(
                    FormDataContent(
                        Parameters.build {
                            append("cid", "$cid")
                            append("tel", "$tel")
                            append("login_session_id", loginSessionId)
                            recaptchaToken?.let { append("recaptcha_token", it) }
                            geeChallenge?.let { append("gee_challenge", it) }
                            geeValidate?.let { append("gee_validate", it) }
                            geeSeccode?.let { append("gee_seccode", it) }
                            append("channel", channel)
                            append("buvid", buvid)
                            append("statistics", statistics)
                            append("ts", "$ts")
                        },
                    ),
                )
            }.body()

    suspend fun loginWithSms(
        cid: Long,
        tel: Long,
        loginSessionId: String,
        code: Int,
        captchaKey: String,
    ): BiliResponse<SmsLoginResponse> =
        client
            .post("/x/passport-login/login/sms") {
                setBody(
                    FormDataContent(
                        Parameters.build {
                            append("cid", "$cid")
                            append("tel", "$tel")
                            append("login_session_id", loginSessionId)
                            append("code", "$code")
                            append("captcha_key", captchaKey)
                            append("ts", "0")
                        },
                    ),
                )
            }.body()

    // ===== Web 端 Cookie 续期 =====
    // 四个接口都靠 Cookie 鉴权（SESSDATA + bili_jct + DedeUserID），不读全局的登录态：
    // 调用方给哪一套 Cookie 就用哪一套，换到新 Cookie 之后「确认更新」要带的也是新的 bili_jct。

    /**
     * 问服务端当前的 Web Cookie 要不要刷新。
     *
     * @param credentials 用来鉴权的 Cookie
     */
    suspend fun getWebCookieInfo(credentials: CookieCredentials): BiliResponse<WebCookieInfoData> =
        client
            .get("/x/passport-login/web/cookie/info") {
                header(HttpHeaders.Cookie, cookieHeader(credentials))
                parameter("csrf", credentials.biliJct)
            }.body()

    /**
     * 取实时刷新口令所在的页面。
     *
     * 页面是服务端渲染的 HTML，口令在 `<div id="1-name">` 里；[correspondPath] 不对或过期时是 404。
     *
     * @param correspondPath 由 `cookie/info` 的时间戳算出，见 [dev.frost819.newbv.biliapi.http.util.correspondPath]
     * @param credentials 用来鉴权的 Cookie
     * @return 页面的 HTML
     */
    suspend fun getCorrespondPage(
        correspondPath: String,
        credentials: CookieCredentials,
    ): String =
        client
            .get("https://www.bilibili.com/correspond/1/$correspondPath") {
                header(HttpHeaders.Cookie, cookieHeader(credentials))
            }.bodyAsText()

    /**
     * 换一套新的 Cookie。
     *
     * 成功时响应头里带新的 `sid` / `DedeUserID` / `DedeUserID__ckMd5` / `SESSDATA` / `bili_jct`，
     * 响应体里带新的持久化刷新口令。
     *
     * @param credentials 当前这一套 Cookie
     * @param refreshCsrf 实时刷新口令，取自 [getCorrespondPage]
     * @param refreshToken 登录时拿到的持久化刷新口令
     */
    suspend fun refreshWebCookie(
        credentials: CookieCredentials,
        refreshCsrf: String,
        refreshToken: String,
    ): Pair<BiliResponse<WebCookieRefreshData>, List<Cookie>> {
        val response =
            client.post("/x/passport-login/web/cookie/refresh") {
                header(HttpHeaders.Cookie, cookieHeader(credentials))
                setBody(
                    FormDataContent(
                        Parameters.build {
                            append("csrf", credentials.biliJct)
                            append("refresh_csrf", refreshCsrf)
                            append("source", "main_web")
                            append("refresh_token", refreshToken)
                        },
                    ),
                )
            }
        return Pair(response.body(), response.setCookie())
    }

    /**
     * 确认更新：让旧的刷新口令对应的那一套 Cookie 作废。
     *
     * 必须在换到新 Cookie **并且把它存下来之后**再调，并且带的是**旧的**刷新口令。
     *
     * @param credentials 新的这一套 Cookie
     * @param oldRefreshToken 换之前用的刷新口令
     */
    suspend fun confirmWebCookieRefresh(
        credentials: CookieCredentials,
        oldRefreshToken: String,
    ): BiliResponseWithoutData =
        client
            .post("/x/passport-login/web/confirm/refresh") {
                header(HttpHeaders.Cookie, cookieHeader(credentials))
                setBody(
                    FormDataContent(
                        Parameters.build {
                            append("csrf", credentials.biliJct)
                            append("refresh_token", oldRefreshToken)
                        },
                    ),
                )
            }.body()

    private fun cookieHeader(credentials: CookieCredentials): String =
        "SESSDATA=${credentials.sessData}; bili_jct=${credentials.biliJct}; DedeUserID=${credentials.dedeUserId}"
}

/** 续期 Cookie 的接口用来鉴权的一套 Cookie。 */
data class CookieCredentials(
    val dedeUserId: Long,
    val biliJct: String,
    val sessData: String,
)
