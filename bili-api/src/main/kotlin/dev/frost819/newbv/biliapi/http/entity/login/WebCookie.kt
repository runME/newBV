package dev.frost819.newbv.biliapi.http.entity.login

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** `GET /x/passport-login/web/cookie/info` 的 `data`。 */
@Serializable
data class WebCookieInfoData(
    /** 服务端是否要求刷新 Cookie。 */
    val refresh: Boolean = false,
    /** 服务端当前的毫秒时间戳，生成 correspondPath 时原样带上。 */
    val timestamp: Long = 0L,
)

/** `POST /x/passport-login/web/cookie/refresh` 的 `data`。 */
@Serializable
data class WebCookieRefreshData(
    /** 新的持久化刷新口令，下次续期时用。 */
    @SerialName("refresh_token")
    val refreshToken: String = "",
)
