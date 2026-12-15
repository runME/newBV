package dev.frost819.newbv.biliapi.repositories

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.biliapi.entity.login.QrLoginState
import dev.frost819.newbv.biliapi.entity.login.WebCookieRenewal
import dev.frost819.newbv.biliapi.entity.login.WebCookies
import dev.frost819.newbv.biliapi.entity.login.WebCredentials
import dev.frost819.newbv.biliapi.http.BiliPassportHttpApi
import dev.frost819.newbv.biliapi.http.CookieCredentials
import dev.frost819.newbv.biliapi.http.entity.AuthFailureException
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
import dev.frost819.newbv.biliapi.util.BiliLogger
import io.ktor.http.Cookie
import io.ktor.util.date.GMTDate
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.util.Date

/**
 * [LoginRepository] 的单元测试。
 *
 * 通过 MockK 模拟 [BiliPassportHttpApi] 单例，验证二维码登录流程、验证码申请、
 * 短信发送等逻辑。不依赖真实网络。
 */
class LoginRepositoryUnitTest {
    private lateinit var repository: LoginRepository

    @BeforeEach
    fun setUp() {
        mockkObject(BiliPassportHttpApi)
        repository = LoginRepository()
    }

    @AfterEach
    fun tearDown() {
        unmockkObject(BiliPassportHttpApi)
    }

    // ------------------------------------------------------------------
    // requestWebQrLogin
    // ------------------------------------------------------------------

    @Test
    fun `requestWebQrLogin maps url and qrcodeKey`() =
        runTest {
            coEvery { BiliPassportHttpApi.getWebQRUrl() } returns
                BiliResponse(
                    code = 0,
                    message = "",
                    data =
                        RequestWebQRData(
                            url = "https://example.com/qr",
                            qrcodeKey = "abc123",
                        ),
                )

            val result = repository.requestWebQrLogin()

            assertThat(result.url).isEqualTo("https://example.com/qr")
            assertThat(result.key).isEqualTo("abc123")
        }

    // ------------------------------------------------------------------
    // checkWebQrLoginState
    // ------------------------------------------------------------------

    @Test
    fun `checkWebQrLoginState returns WaitingForScan when data code is 86101`() =
        runTest {
            coEvery { BiliPassportHttpApi.loginWithWebQR(any()) } returns
                Pair(
                    BiliResponse(
                        code = 0,
                        message = "",
                        data =
                            WebQRLoginData(
                                url = "",
                                refreshToken = "",
                                timestamp = 0L,
                                code = 86101,
                                message = "请使用B站手机APP扫码登录",
                            ),
                    ),
                    emptyList(),
                )

            val result = repository.checkWebQrLoginState("test-key")

            assertThat(result.state).isEqualTo(QrLoginState.WaitingForScan)
            assertThat(result.cookies).isNull()
        }

    @Test
    fun `checkWebQrLoginState returns WaitingForConfirm when data code is 86090`() =
        runTest {
            coEvery { BiliPassportHttpApi.loginWithWebQR(any()) } returns
                Pair(
                    BiliResponse(
                        code = 0,
                        message = "",
                        data =
                            WebQRLoginData(
                                url = "",
                                refreshToken = "",
                                timestamp = 0L,
                                code = 86090,
                                message = "请确认登录",
                            ),
                    ),
                    emptyList(),
                )

            val result = repository.checkWebQrLoginState("test-key")

            assertThat(result.state).isEqualTo(QrLoginState.WaitingForConfirm)
        }

    @Test
    fun `checkWebQrLoginState returns Expired when data code is 86038`() =
        runTest {
            coEvery { BiliPassportHttpApi.loginWithWebQR(any()) } returns
                Pair(
                    BiliResponse(
                        code = 0,
                        message = "",
                        data =
                            WebQRLoginData(
                                url = "",
                                refreshToken = "",
                                timestamp = 0L,
                                code = 86038,
                                message = "二维码已失效",
                            ),
                    ),
                    emptyList(),
                )

            val result = repository.checkWebQrLoginState("test-key")

            assertThat(result.state).isEqualTo(QrLoginState.Expired)
        }

    @Test
    fun `checkWebQrLoginState returns Unknown for unrecognized data code`() =
        runTest {
            coEvery { BiliPassportHttpApi.loginWithWebQR(any()) } returns
                Pair(
                    BiliResponse(
                        code = 0,
                        message = "",
                        data =
                            WebQRLoginData(
                                url = "",
                                refreshToken = "",
                                timestamp = 0L,
                                code = 99999,
                                message = "未知状态",
                            ),
                    ),
                    emptyList(),
                )

            val result = repository.checkWebQrLoginState("test-key")

            assertThat(result.state).isEqualTo(QrLoginState.Unknown)
        }

    @Test
    fun `checkWebQrLoginState returns Success with cookies when data code is 0`() =
        runTest {
            val cookies =
                listOf(
                    Cookie(name = "DedeUserID", value = "12345", expires = GMTDate(0)),
                    Cookie(name = "DedeUserID__ckMd5", value = "abc", expires = null),
                    Cookie(name = "sid", value = "sid123", expires = null),
                    Cookie(name = "bili_jct", value = "jct456", expires = null),
                    Cookie(name = "SESSDATA", value = "sess789", expires = null),
                )
            coEvery { BiliPassportHttpApi.loginWithWebQR(any()) } returns
                Pair(
                    BiliResponse(
                        code = 0,
                        message = "成功",
                        data =
                            WebQRLoginData(
                                url = "https://example.com",
                                refreshToken = "rt",
                                timestamp = 0L,
                                code = 0,
                                message = "成功",
                            ),
                    ),
                    cookies,
                )

            val result = repository.checkWebQrLoginState("test-key")

            assertThat(result.state).isEqualTo(QrLoginState.Success)
            assertThat(result.cookies).isNotNull()
            assertThat(result.cookies!!.dedeUserId).isEqualTo(12345L)
            assertThat(result.cookies!!.dedeUserIdCkMd5).isEqualTo("abc")
            assertThat(result.cookies!!.sid).isEqualTo("sid123")
            assertThat(result.cookies!!.biliJct).isEqualTo("jct456")
            assertThat(result.cookies!!.sessData).isEqualTo("sess789")
        }

    // ------------------------------------------------------------------
    // requestAppQrLogin
    // ------------------------------------------------------------------

    @Test
    fun `requestAppQrLogin maps url and authCode`() =
        runTest {
            coEvery { BiliPassportHttpApi.getAppQRUrl(any(), any(), any()) } returns
                BiliResponse(
                    code = 0,
                    message = "",
                    data =
                        AppQRDataRequest(
                            url = "https://example.com/app-qr",
                            authCode = "auth-code-xyz",
                        ),
                )

            val result = repository.requestAppQrLogin()

            assertThat(result.url).isEqualTo("https://example.com/app-qr")
            assertThat(result.key).isEqualTo("auth-code-xyz")
        }

    // ------------------------------------------------------------------
    // checkAppQrLoginState
    // ------------------------------------------------------------------

    @Test
    fun `checkAppQrLoginState returns WaitingForScan when response code is 86039`() =
        runTest {
            coEvery { BiliPassportHttpApi.loginWithAppQR(any(), any(), any()) } returns
                BiliResponse(code = 86039, message = "请使用B站手机APP扫码登录")

            val result = repository.checkAppQrLoginState("test-auth-code")

            assertThat(result.state).isEqualTo(QrLoginState.WaitingForScan)
            assertThat(result.cookies).isNull()
        }

    @Test
    fun `checkAppQrLoginState returns WaitingForConfirm when response code is 86090`() =
        runTest {
            coEvery { BiliPassportHttpApi.loginWithAppQR(any(), any(), any()) } returns
                BiliResponse(code = 86090, message = "请确认登录")

            val result = repository.checkAppQrLoginState("test-auth-code")

            assertThat(result.state).isEqualTo(QrLoginState.WaitingForConfirm)
        }

    @Test
    fun `checkAppQrLoginState returns Expired when response code is 86038`() =
        runTest {
            coEvery { BiliPassportHttpApi.loginWithAppQR(any(), any(), any()) } returns
                BiliResponse(code = 86038, message = "二维码已失效")

            val result = repository.checkAppQrLoginState("test-auth-code")

            assertThat(result.state).isEqualTo(QrLoginState.Expired)
        }

    @Test
    fun `checkAppQrLoginState maps 48007 to Error with server message`() =
        runTest {
            coEvery { BiliPassportHttpApi.loginWithAppQR(any(), any(), any()) } returns
                BiliResponse(code = 48007, message = "当前账号暂不支持在本APP登录")

            val result = repository.checkAppQrLoginState("test-auth-code")

            assertThat(result.state).isEqualTo(QrLoginState.Error)
            assertThat(result.message).isEqualTo("当前账号无法登录")
        }

    @Test
    fun `checkAppQrLoginState returns Unknown for unrecognized response code`() =
        runTest {
            coEvery { BiliPassportHttpApi.loginWithAppQR(any(), any(), any()) } returns
                BiliResponse(code = 99999, message = "未知状态")

            val result = repository.checkAppQrLoginState("test-auth-code")

            assertThat(result.state).isEqualTo(QrLoginState.Unknown)
        }

    @Test
    fun `checkAppQrLoginState returns Success with cookies and tokens when response code is 0`() =
        runTest {
            val appQrLoginData =
                AppQRLoginData(
                    isNew = false,
                    mid = 12345L,
                    accessToken = "access-token-123",
                    refreshToken = "refresh-token-456",
                    expiresIn = 7776000,
                    tokenInfo =
                        AppQRLoginData.TokenInfo(
                            mid = 12345L,
                            expiresIn = 7776000,
                            accessToken = "access-token-123",
                            refreshToken = "refresh-token-456",
                        ),
                    cookieInfo =
                        AppQRLoginData.CookieInfo(
                            cookies =
                                listOf(
                                    AppQRLoginData.CookieInfo.Cookie(
                                        name = "DedeUserID",
                                        value = "12345",
                                        httpOnly = 1,
                                        expires = 1700000000,
                                        secure = 1,
                                    ),
                                    AppQRLoginData.CookieInfo.Cookie(
                                        name = "DedeUserID__ckMd5",
                                        value = "ckmd5abc",
                                        httpOnly = 1,
                                        expires = 0,
                                        secure = 1,
                                    ),
                                    AppQRLoginData.CookieInfo.Cookie(
                                        name = "sid",
                                        value = "sid123",
                                        httpOnly = 1,
                                        expires = 0,
                                        secure = 1,
                                    ),
                                    AppQRLoginData.CookieInfo.Cookie(
                                        name = "bili_jct",
                                        value = "jct456",
                                        httpOnly = 1,
                                        expires = 0,
                                        secure = 1,
                                    ),
                                    AppQRLoginData.CookieInfo.Cookie(
                                        name = "SESSDATA",
                                        value = "sess789",
                                        httpOnly = 1,
                                        expires = 0,
                                        secure = 1,
                                    ),
                                ),
                            domains = listOf(".bilibili.com"),
                        ),
                )
            coEvery { BiliPassportHttpApi.loginWithAppQR(any(), any(), any()) } returns
                BiliResponse(code = 0, message = "成功", data = appQrLoginData)

            val result = repository.checkAppQrLoginState("test-auth-code")

            assertThat(result.state).isEqualTo(QrLoginState.Success)
            assertThat(result.cookies).isNotNull()
            assertThat(result.cookies!!.dedeUserId).isEqualTo(12345L)
            assertThat(result.cookies!!.dedeUserIdCkMd5).isEqualTo("ckmd5abc")
            assertThat(result.cookies!!.sid).isEqualTo("sid123")
            assertThat(result.cookies!!.biliJct).isEqualTo("jct456")
            assertThat(result.cookies!!.sessData).isEqualTo("sess789")
            assertThat(result.accessToken).isEqualTo("access-token-123")
            assertThat(result.refreshToken).isEqualTo("refresh-token-456")
        }

    @Test
    fun `checkAppQrLoginState never writes credentials to the log`() {
        runTest {
            val accessToken = "secret-access-token"
            val refreshToken = "secret-refresh-token"
            val sessData = "secret-sess-data"
            val biliJct = "secret-bili-jct"
            val appQrLoginData =
                AppQRLoginData(
                    isNew = false,
                    mid = 12345L,
                    accessToken = accessToken,
                    refreshToken = refreshToken,
                    expiresIn = 7776000,
                    tokenInfo =
                        AppQRLoginData.TokenInfo(
                            mid = 12345L,
                            expiresIn = 7776000,
                            accessToken = accessToken,
                            refreshToken = refreshToken,
                        ),
                    cookieInfo =
                        AppQRLoginData.CookieInfo(
                            cookies =
                                listOf(
                                    cookie("DedeUserID", "12345"),
                                    cookie("DedeUserID__ckMd5", "ckmd5abc"),
                                    cookie("sid", "sid123"),
                                    cookie("bili_jct", biliJct),
                                    cookie("SESSDATA", sessData),
                                ),
                            domains = listOf(".bilibili.com"),
                        ),
                )
            coEvery { BiliPassportHttpApi.loginWithAppQR(any(), any(), any()) } returns
                BiliResponse(code = 0, message = "0", data = appQrLoginData)

            val logged = captureBiliApiLog { repository.checkAppQrLoginState("test-auth-code") }

            // 登录成功的响应里带着全部凭证，日志里一条都不能出现
            assertThat(logged).contains("App QR login poll: code=0")
            assertThat(logged).doesNotContain(accessToken)
            assertThat(logged).doesNotContain(refreshToken)
            assertThat(logged).doesNotContain(sessData)
            assertThat(logged).doesNotContain(biliJct)
        }
    }

    private fun cookie(
        name: String,
        value: String,
    ) = AppQRLoginData.CookieInfo.Cookie(
        name = name,
        value = value,
        httpOnly = 1,
        expires = 0,
        secure = 1,
    )

    /** 执行 [block]，返回这段时间里 bili-api 写到日志出口与标准输出的全部文本。 */
    private suspend fun captureBiliApiLog(block: suspend () -> Unit): String {
        val written = StringBuilder()
        val originalOut = System.out
        val stdout = ByteArrayOutputStream()
        System.setOut(PrintStream(stdout))
        BiliLogger.installSink { _, _, message -> written.appendLine(message) }
        try {
            block()
        } finally {
            BiliLogger.resetSink()
            System.setOut(originalOut)
        }
        return written.toString() + stdout.toString("UTF-8")
    }

    // ------------------------------------------------------------------
    // checkWebQrLoginState - error cases
    // ------------------------------------------------------------------

    @Test
    fun `checkWebQrLoginState throws IllegalArgumentException when DedeUserID cookie is missing on success`() =
        runTest {
            val cookies =
                listOf(
                    Cookie(name = "DedeUserID__ckMd5", value = "abc", expires = null),
                    Cookie(name = "sid", value = "sid123", expires = null),
                    Cookie(name = "bili_jct", value = "jct456", expires = null),
                    Cookie(name = "SESSDATA", value = "sess789", expires = null),
                )
            coEvery { BiliPassportHttpApi.loginWithWebQR(any()) } returns
                Pair(
                    BiliResponse(
                        code = 0,
                        message = "成功",
                        data =
                            WebQRLoginData(
                                url = "https://example.com",
                                refreshToken = "rt",
                                timestamp = 0L,
                                code = 0,
                                message = "成功",
                            ),
                    ),
                    cookies,
                )

            org.junit.jupiter.api.assertThrows<IllegalArgumentException> {
                repository.checkWebQrLoginState("test-key")
            }
        }

    // ------------------------------------------------------------------
    // getCaptcha
    // ------------------------------------------------------------------

    @Test
    fun `getCaptcha maps token challenge and gt`() =
        runTest {
            coEvery { BiliPassportHttpApi.getCaptcha(any()) } returns
                BiliResponse(
                    code = 0,
                    message = "",
                    data =
                        CaptchaData(
                            type = "geetest",
                            token = "captcha-token",
                            geetest = CaptchaData.Geetest(challenge = "challenge-key", gt = "gt-id"),
                            tencent = CaptchaData.Tencent(appId = ""),
                        ),
                )

            val result = repository.getCaptcha()

            assertThat(result.token).isEqualTo("captcha-token")
            assertThat(result.challenge).isEqualTo("challenge-key")
            assertThat(result.gt).isEqualTo("gt-id")
        }

    // ------------------------------------------------------------------
    // generateLoginSessionId
    // ------------------------------------------------------------------

    @Test
    fun `generateLoginSessionId returns UUID without dashes`() {
        val sessionId = repository.generateLoginSessionId()

        assertThat(sessionId).doesNotContain("-")
        assertThat(sessionId.length).isEqualTo(32)
    }

    // ------------------------------------------------------------------
    // requestSms
    // ------------------------------------------------------------------

    @Test
    fun `requestSms returns Success when captchaKey is not empty`() =
        runTest {
            coEvery {
                BiliPassportHttpApi.sendSms(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
            } returns
                BiliResponse(
                    code = 0,
                    message = "",
                    data = SendSmsResponse(captchaKey = "sms-key-123", recaptchaUrl = ""),
                )

            val result =
                repository.requestSms(
                    phone = 13800138000L,
                    loginSessionId = "session-id",
                    buvid = "buvid-xxx",
                )

            assertThat(result.state).isEqualTo(SendSmsState.Success)
            assertThat(result.captchaKey).isEqualTo("sms-key-123")
        }

    @Test
    fun `requestSms returns RecaptchaRequire when captchaKey is empty`() =
        runTest {
            coEvery {
                BiliPassportHttpApi.sendSms(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
            } returns
                BiliResponse(
                    code = 0,
                    message = "",
                    data = SendSmsResponse(captchaKey = "", recaptchaUrl = "https://recaptcha.example.com"),
                )

            val result =
                repository.requestSms(
                    phone = 13800138000L,
                    loginSessionId = "session-id",
                    buvid = "buvid-xxx",
                )

            assertThat(result.state).isEqualTo(SendSmsState.RecaptchaRequire)
            assertThat(result.recaptchaUrl).isEqualTo("https://recaptcha.example.com")
        }

    @Test
    fun `requestSms returns Error when response code is non-zero`() =
        runTest {
            coEvery {
                BiliPassportHttpApi.sendSms(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
            } returns
                BiliResponse(
                    code = -105,
                    message = "手机号格式错误",
                    data = null,
                )

            val result =
                repository.requestSms(
                    phone = 123L,
                    loginSessionId = "session-id",
                    buvid = "buvid-xxx",
                )

            assertThat(result.state).isEqualTo(SendSmsState.Error)
            assertThat(result.message).isEqualTo("手机号格式错误")
        }

    // ------------------------------------------------------------------
    // loginWithSms
    // ------------------------------------------------------------------

    @Test
    fun `loginWithSms maps response to SmsLoginResult`() =
        runTest {
            coEvery { BiliPassportHttpApi.loginWithSms(any(), any(), any(), any(), any()) } returns
                BiliResponse(
                    code = 0,
                    message = "",
                    data =
                        SmsLoginResponse(
                            status = 0,
                            message = "",
                            url = "",
                            tokenInfo =
                                SmsLoginResponse.TokenInfo(
                                    mid = 12345L,
                                    expiresIn = 7776000,
                                    accessToken = "access-token-123",
                                    refreshToken = "refresh-token-456",
                                ),
                            cookieInfo =
                                SmsLoginResponse.CookieInfo(
                                    cookies =
                                        listOf(
                                            SmsLoginResponse.CookieInfo.Cookie(
                                                name = "DedeUserID",
                                                value = "12345",
                                                httpOnly = 1,
                                                expires = 1700000000,
                                                secure = 1,
                                                sameSite = 0,
                                            ),
                                            SmsLoginResponse.CookieInfo.Cookie(
                                                name = "DedeUserID__ckMd5",
                                                value = "ckmd5abc",
                                                httpOnly = 1,
                                                expires = 0,
                                                secure = 1,
                                                sameSite = 0,
                                            ),
                                            SmsLoginResponse.CookieInfo.Cookie(
                                                name = "sid",
                                                value = "sid123",
                                                httpOnly = 1,
                                                expires = 0,
                                                secure = 1,
                                                sameSite = 0,
                                            ),
                                            SmsLoginResponse.CookieInfo.Cookie(
                                                name = "bili_jct",
                                                value = "jct456",
                                                httpOnly = 1,
                                                expires = 0,
                                                secure = 1,
                                                sameSite = 0,
                                            ),
                                            SmsLoginResponse.CookieInfo.Cookie(
                                                name = "SESSDATA",
                                                value = "sess789",
                                                httpOnly = 1,
                                                expires = 0,
                                                secure = 1,
                                                sameSite = 0,
                                            ),
                                        ),
                                    domains = listOf(".bilibili.com"),
                                ),
                            sso = emptyList(),
                            isNew = false,
                            isTourist = false,
                        ),
                )

            val result =
                repository.loginWithSms(
                    phone = 13800138000L,
                    loginSessionId = "session-id",
                    code = 123456,
                    captchaKey = "captcha-key",
                )

            assertThat(result.status).isEqualTo(0)
            assertThat(result.accessToken).isEqualTo("access-token-123")
            assertThat(result.refreshToken).isEqualTo("refresh-token-456")
            assertThat(result.sessData).isEqualTo("sess789")
            assertThat(result.biliJct).isEqualTo("jct456")
            assertThat(result.dedeUserId).isEqualTo(12345L)
            assertThat(result.dedeUserIdCkMd5).isEqualTo("ckmd5abc")
            assertThat(result.sid).isEqualTo("sid123")
        }

    // ------------------------------------------------------------------
    // Web Cookie 续期
    // ------------------------------------------------------------------

    private val newExpiresAt = 1_900_000_000_000L

    private val webCredentials =
        WebCredentials(
            cookies =
                WebCookies(
                    dedeUserId = 12345L,
                    dedeUserIdCkMd5 = "abc",
                    sid = "sid123",
                    biliJct = "jct456",
                    sessData = "sess789",
                    expiredDate = Date(0),
                ),
            refreshToken = "rt-old",
        )

    private val renewedCredentials =
        WebCredentials(
            cookies =
                WebCookies(
                    dedeUserId = 12345L,
                    dedeUserIdCkMd5 = "abc",
                    sid = "sid-new",
                    biliJct = "jct-new",
                    sessData = "sess-new",
                    expiredDate = Date(newExpiresAt),
                ),
            refreshToken = "rt-new",
        )

    /** `cookie/info` 说要刷新，对应页面里有实时刷新口令。 */
    private fun stubRenewalUpToRefreshCsrf() {
        coEvery { BiliPassportHttpApi.getWebCookieInfo(any()) } returns
            BiliResponse(
                code = 0,
                message = "0",
                data = WebCookieInfoData(refresh = true, timestamp = 1_800_000_000_000L),
            )
        coEvery { BiliPassportHttpApi.getCorrespondPage(any(), any()) } returns
            """<html><body><div id="1-name">csrf-live</div></body></html>"""
    }

    @Test
    fun `checkWebQrLoginState keeps the cookie refresh token`() =
        runTest {
            coEvery { BiliPassportHttpApi.loginWithWebQR(any()) } returns
                Pair(
                    BiliResponse(
                        code = 0,
                        message = "成功",
                        data =
                            WebQRLoginData(
                                url = "",
                                refreshToken = "rt",
                                timestamp = 0L,
                                code = 0,
                                message = "成功",
                            ),
                    ),
                    listOf(
                        Cookie(name = "DedeUserID", value = "12345", expires = GMTDate(0)),
                        Cookie(name = "DedeUserID__ckMd5", value = "abc"),
                        Cookie(name = "sid", value = "sid123"),
                        Cookie(name = "bili_jct", value = "jct456"),
                        Cookie(name = "SESSDATA", value = "sess789"),
                    ),
                )

            val result = repository.checkWebQrLoginState("test-key")

            assertThat(result.state).isEqualTo(QrLoginState.Success)
            assertThat(result.refreshToken).isEqualTo("rt")
        }

    @Test
    fun `renewWebCookie stops when the server says no refresh is needed`() =
        runTest {
            coEvery { BiliPassportHttpApi.getWebCookieInfo(any()) } returns
                BiliResponse(code = 0, message = "0", data = WebCookieInfoData(refresh = false, timestamp = 1L))

            assertThat(repository.renewWebCookie(webCredentials)).isEqualTo(WebCookieRenewal.NotNeeded)

            coVerify(exactly = 0) { BiliPassportHttpApi.getCorrespondPage(any(), any()) }
        }

    @Test
    fun `renewWebCookie returns the new cookies and refresh token`() =
        runTest {
            stubRenewalUpToRefreshCsrf()
            coEvery { BiliPassportHttpApi.refreshWebCookie(any(), any(), any()) } returns
                Pair(
                    BiliResponse(code = 0, message = "0", data = WebCookieRefreshData(refreshToken = "rt-new")),
                    listOf(
                        Cookie(name = "DedeUserID", value = "12345", expires = GMTDate(newExpiresAt)),
                        Cookie(name = "DedeUserID__ckMd5", value = "abc"),
                        Cookie(name = "sid", value = "sid-new"),
                        Cookie(name = "bili_jct", value = "jct-new"),
                        Cookie(name = "SESSDATA", value = "sess-new"),
                    ),
                )

            val result = repository.renewWebCookie(webCredentials)

            assertThat(result).isEqualTo(WebCookieRenewal.Refreshed(renewedCredentials.cookies, "rt-new"))
            // 鉴权用当前这一套 Cookie，实时刷新口令取自对应页面，持久化口令带的是旧的
            coVerify(exactly = 1) {
                BiliPassportHttpApi.getWebCookieInfo(
                    CookieCredentials(dedeUserId = 12345L, biliJct = "jct456", sessData = "sess789"),
                )
            }
            coVerify(exactly = 1) { BiliPassportHttpApi.refreshWebCookie(any(), "csrf-live", "rt-old") }
        }

    @Test
    fun `renewWebCookie throws when the correspond page has no refresh csrf`() =
        runTest {
            coEvery { BiliPassportHttpApi.getWebCookieInfo(any()) } returns
                BiliResponse(code = 0, message = "0", data = WebCookieInfoData(refresh = true, timestamp = 1L))
            // correspondPath 不对或过期时是一个 404 页面
            coEvery { BiliPassportHttpApi.getCorrespondPage(any(), any()) } returns "<html>404</html>"

            val error = runCatching { repository.renewWebCookie(webCredentials) }.exceptionOrNull()

            assertThat(error).isInstanceOf(IllegalStateException::class.java)
            coVerify(exactly = 0) { BiliPassportHttpApi.refreshWebCookie(any(), any(), any()) }
        }

    @Test
    fun `renewWebCookie passes a rejected refresh through`() =
        runTest {
            stubRenewalUpToRefreshCsrf()
            coEvery { BiliPassportHttpApi.refreshWebCookie(any(), any(), any()) } returns
                Pair(
                    BiliResponse(code = 86095, message = "refresh_token 与 cookie 不匹配", data = WebCookieRefreshData()),
                    emptyList(),
                )

            val error = runCatching { repository.renewWebCookie(webCredentials) }.exceptionOrNull()

            assertThat(error).isInstanceOf(IllegalStateException::class.java)
            // 原因是服务端给的那句话
            assertThat(error?.message).contains("不匹配")
        }

    @Test
    fun `renewWebCookie surfaces expired cookies as an auth failure`() =
        runTest {
            coEvery { BiliPassportHttpApi.getWebCookieInfo(any()) } returns
                BiliResponse(code = -101, message = "账号未登录", data = null)

            val error = runCatching { repository.renewWebCookie(webCredentials) }.exceptionOrNull()

            assertThat(error).isInstanceOf(AuthFailureException::class.java)
        }

    @Test
    fun `confirmWebCookieRenewal says whether the server accepted`() =
        runTest {
            coEvery { BiliPassportHttpApi.confirmWebCookieRefresh(any(), any()) } returns
                BiliResponseWithoutData(code = 0, message = "0", ttl = 1)
            assertThat(repository.confirmWebCookieRenewal(renewedCredentials, oldRefreshToken = "rt-old")).isTrue()

            coEvery { BiliPassportHttpApi.confirmWebCookieRefresh(any(), any()) } returns
                BiliResponseWithoutData(code = -400, message = "请求错误", ttl = 1)
            assertThat(repository.confirmWebCookieRenewal(renewedCredentials, oldRefreshToken = "rt-old")).isFalse()

            // 带的是新的 Cookie（csrf 取新的 bili_jct）和旧的持久化口令
            coVerify(exactly = 2) {
                BiliPassportHttpApi.confirmWebCookieRefresh(
                    CookieCredentials(dedeUserId = 12345L, biliJct = "jct-new", sessData = "sess-new"),
                    "rt-old",
                )
            }
        }

    @Test
    fun `renewWebCookie never writes credentials to the log`() =
        runTest {
            stubRenewalUpToRefreshCsrf()
            coEvery { BiliPassportHttpApi.refreshWebCookie(any(), any(), any()) } returns
                Pair(
                    BiliResponse(code = 0, message = "0", data = WebCookieRefreshData(refreshToken = "rt-new")),
                    listOf(
                        Cookie(name = "DedeUserID", value = "12345", expires = GMTDate(newExpiresAt)),
                        Cookie(name = "DedeUserID__ckMd5", value = "abc"),
                        Cookie(name = "sid", value = "sid-new"),
                        Cookie(name = "bili_jct", value = "jct-new"),
                        Cookie(name = "SESSDATA", value = "sess-new"),
                    ),
                )

            val logged = captureBiliApiLog { repository.renewWebCookie(webCredentials) }

            for (secret in listOf("sess789", "jct456", "rt-old", "csrf-live", "sess-new", "jct-new", "rt-new")) {
                assertThat(logged).doesNotContain(secret)
            }
        }
}
