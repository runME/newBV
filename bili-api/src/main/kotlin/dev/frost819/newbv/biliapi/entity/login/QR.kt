package dev.frost819.newbv.biliapi.entity.login

import java.util.Date

/**
 * 获取扫码登录的二维码
 *
 * @param url 二维码内容
 * @param key 用于查询扫码登录结果
 */
data class QrLoginData(
    val url: String,
    val key: String,
)

/**
 * 扫码登录结果
 *
 * @param state 登录结果状态
 * @param accessToken App 接口的 access_token（TV 扫码登录有值；Web 扫码登录为 null）
 * @param refreshToken 刷新口令：TV 扫码登录是 App 的 refresh_token；Web 扫码登录是 Cookie 的刷新口令
 *   （网页上存在 localStorage 的 `ac_time_value` 里），续期 Cookie 时用。登录失败或没有时为 null
 * @param cookies 登录成功的 cookies
 * @param message 服务端返回的提示信息（失败时用于展示）
 */
data class QrLoginResult(
    val state: QrLoginState,
    val accessToken: String? = null,
    val refreshToken: String? = null,
    val cookies: WebCookies? = null,
    val message: String = "",
)

enum class QrLoginState {
    Ready,
    RequestingQRCode,
    WaitingForScan,
    WaitingForConfirm,
    Expired,
    Success,
    Error,
    Unknown,
}

data class WebCookies(
    val dedeUserId: Long,
    val dedeUserIdCkMd5: String,
    val sid: String,
    val biliJct: String,
    val sessData: String,
    val expiredDate: Date,
)

/**
 * Web 端登录凭证：一套 Cookie 加登录时拿到的刷新口令。
 *
 * @param cookies 当前这一套 Cookie
 * @param refreshToken 持久化刷新口令（`ac_time_value`），续期 Cookie 时要带上
 */
data class WebCredentials(
    val cookies: WebCookies,
    val refreshToken: String,
)

/**
 * 续期 Web Cookie 的结果。
 *
 * 失败不走这里：Cookie 已经失效抛 [dev.frost819.newbv.biliapi.http.entity.AuthFailureException]，
 * 其它情况抛 [IllegalStateException]，都带着服务端给的原因。
 */
sealed interface WebCookieRenewal {
    /** 服务端说现在不用刷新。 */
    data object NotNeeded : WebCookieRenewal

    /**
     * 已经换到一套新 Cookie。
     *
     * 新 Cookie 此时已经可用，旧的还没作废；要等「确认更新」之后旧的才失效，
     * 所以拿到它先存下来，再去做确认。
     *
     * @property cookies 新的这一套 Cookie，过期时间也是新的
     * @property refreshToken 新的持久化刷新口令，下次续期时用
     */
    data class Refreshed(
        val cookies: WebCookies,
        val refreshToken: String,
    ) : WebCookieRenewal
}
