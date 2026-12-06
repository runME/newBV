package dev.frost819.newbv.biliapi.repositories

/**
 * 当前账号与设备的凭证，供 bili-api 各 Repository 读取。
 *
 * 凭证在主线程写入（应用启动、登录、换号、退出登录），在 OkHttp / gRPC 的请求线程读取。
 * 每个字段都加了 `@Volatile`，保证写入之后请求线程立刻读到新值，而不是继续用旧账号的凭证。
 */
class AuthRepository {
    /** 登录凭证 SESSDATA Cookie；未登录为 null。 */
    @Volatile
    var sessionData: String? = null

    /** 登录凭证 bili_jct（CSRF token）；未登录为 null。 */
    @Volatile
    var biliJct: String? = null

    /** 当前登录用户的 access_token（App 接口用）；未登录为 null。 */
    @Volatile
    var accessToken: String? = null

    /** 当前登录用户的 mid；未登录为 null。 */
    @Volatile
    var mid: Long? = null

    /** 设备标识 buvid3。 */
    @Volatile
    var buvid3: String? = null

    /** 设备标识 buvid（App gRPC channel 初始化用）。 */
    @Volatile
    var buvid: String? = null

    /** 设备 cookie 字符串（buvid3 + b_nut 等），不含登录凭证。 */
    @Volatile
    var deviceCookies: String? = null
}
