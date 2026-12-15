package dev.frost819.newbv.app.data

import dev.frost819.newbv.app.data.danmaku.DanmakuFilterRepository
import dev.frost819.newbv.biliapi.entity.login.WebCookieRenewal
import dev.frost819.newbv.biliapi.entity.login.WebCookies
import dev.frost819.newbv.biliapi.entity.login.WebCredentials
import dev.frost819.newbv.biliapi.http.BiliHttpApi
import dev.frost819.newbv.biliapi.http.entity.user.MyInfoData
import dev.frost819.newbv.biliapi.repositories.AuthRepository
import dev.frost819.newbv.biliapi.repositories.ChannelRepository
import dev.frost819.newbv.biliapi.repositories.LoginRepository
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.core.util.onFailureExceptCancellation
import dev.frost819.newbv.data.datastore.Prefs
import dev.frost819.newbv.data.db.dao.UserDao
import dev.frost819.newbv.data.db.entity.UserEntity
import dev.frost819.newbv.data.repository.AccountRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.util.Date
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [AccountRepository] 的实现。
 *
 * 聚合三层数据源：
 * - [UserDao]（Room）：多账户持久化
 * - [Prefs]（DataStore）：当前登录用户凭证
 * - [AuthRepository]（内存）：bili-api 层鉴权状态
 *
 * 通过 [uiState] 暴露当前登录状态给 UI 层观察。
 *
 * @property userDao Room DAO。
 * @property authRepository bili-api 鉴权状态。
 * @property danmakuFilterRepository 账号云端弹幕屏蔽规则缓存（账号变化时通知失效）。
 * @property videoInfoRepository 进程级的视频共享状态（点赞 / 投币 / 收藏、观看进度、播放列表），账号变化时清空。
 * @property loginRepository 登录接口；[renewCredentials] 续期 Cookie 时用。
 */
@Singleton
class AccountRepositoryImpl
    @Inject
    constructor(
        private val userDao: UserDao,
        private val authRepository: AuthRepository,
        private val channelRepository: ChannelRepository,
        private val danmakuFilterRepository: DanmakuFilterRepository,
        private val videoInfoRepository: VideoInfoRepository,
        private val loginRepository: LoginRepository,
    ) : AccountRepository {
        private val logger = Loggers.get("AccountRepository")

        /** UI 状态：当前登录用户信息。 */
        private val _uiState = MutableStateFlow(AccountUiState())
        val uiState: StateFlow<AccountUiState> = _uiState.asStateFlow()

        init {
            initFromPrefs()
        }

        /**
         * 从 Prefs 初始化登录态。
         *
         * 在 Application 启动后首次构造时调用，
         * 将 Prefs 中已有的凭证同步到 [AuthRepository] 和 [uiState]。
         */
        private fun initFromPrefs() {
            if (Prefs.isLogin) {
                syncToAuthRepository(
                    uid = Prefs.uid,
                    sessData = Prefs.sessData,
                    biliJct = Prefs.biliJct,
                    accessToken = Prefs.accessToken,
                )
                _uiState.update {
                    it.copy(
                        isLogin = true,
                        uid = Prefs.uid,
                        username = "",
                        avatar = "",
                    )
                }
            }
        }

        /**
         * 将凭证同步到 [AuthRepository] 与 [BiliHttpApi]。
         *
         * bili-api 层的 Repository 通过 [AuthRepository] 读取当前凭证，
         * 此方法在用户切换或登录后调用。只写内存，不建 gRPC 通道：这里跑在主线程上，
         * 而建通道要加载 gRPC 的网络栈。登录、换号之后由 [connectChannel] 在 IO 线程上建，
         * 冷启动则由 BVApplication 自己建
         *
         * @param uid 用户 UID。
         * @param sessData SESSDATA Cookie。
         * @param biliJct bili_jct CSRF token。
         * @param accessToken App 接口 token。
         */
        private fun syncToAuthRepository(
            uid: Long,
            sessData: String,
            biliJct: String,
            accessToken: String,
        ) {
            authRepository.mid = uid
            authRepository.sessionData = sessData
            authRepository.biliJct = biliJct
            authRepository.accessToken = accessToken
            authRepository.buvid3 = Prefs.buvid3
            authRepository.buvid = Prefs.buvid

            BiliHttpApi.sessData = sessData
            BiliHttpApi.biliJct = biliJct
            BiliHttpApi.mid = uid
            BiliHttpApi.accessToken = accessToken
        }

        /**
         * 按 [accessToken] 建立或关闭 App 接口的 gRPC 通道，在 IO 线程上做。
         *
         * 建通道要加载 gRPC 的网络栈、起工作线程，放在主线程上会卡住登录页。
         */
        private suspend fun connectChannel(accessToken: String) {
            withContext(Dispatchers.IO) {
                if (accessToken.isNotBlank() && Prefs.buvid.isNotBlank()) {
                    channelRepository.initDefaultChannel(accessToken, Prefs.buvid)
                } else {
                    channelRepository.close()
                }
            }
        }

        override suspend fun getAllUsers(): List<UserEntity> = userDao.getAll()

        override suspend fun findUserByUid(uid: Long): UserEntity? = userDao.findUserByUid(uid)

        override suspend fun upsertUser(user: UserEntity) {
            val existing = userDao.findUserByUid(user.uid)
            if (existing != null) {
                existing.auth = user.auth
                userDao.update(existing)
            } else {
                userDao.insert(user)
            }
        }

        override suspend fun deleteUser(user: UserEntity) {
            userDao.delete(user)
        }

        override fun isLogin(): Boolean = Prefs.isLogin

        override fun currentUid(): Long = Prefs.uid

        /**
         * 设置当前登录用户。
         *
         * 执行步骤：
         * 1. 从 [UserEntity.auth] 反序列化 [AuthData]。
         * 2. 写入 Prefs（使 bili-api 层可读取）。
         * 3. 同步到 [AuthRepository]。
         * 4. 更新 [uiState]。
         *
         * @param user 登录成功的用户。
         */
        override suspend fun setCurrentUser(user: UserEntity) {
            val authData = AuthData.fromJson(user.auth)
            clearVideoStateIfAccountChanges(authData.uid)
            authData.saveToPrefs()
            syncToAuthRepository(
                uid = authData.uid,
                sessData = authData.sessData,
                biliJct = authData.biliJct,
                accessToken = authData.accessToken,
            )
            connectChannel(authData.accessToken)
            // 换号后云端弹幕屏蔽规则必须按新账号重拉
            danmakuFilterRepository.onAccountChanged(authData.uid)
            _uiState.update {
                it.copy(
                    isLogin = true,
                    uid = user.uid,
                    username = user.username,
                    avatar = user.avatar,
                    level = 0,
                    currentMin = 0,
                    exp = 0,
                    nextExp = 0,
                )
            }
            refreshUserInfo()
        }

        /**
         * 添加新登录用户。
         *
         * 若 UID 已存在则更新凭证，否则插入新记录。设置为当前用户。
         *
         * @param authData 登录返回的凭证。
         */
        suspend fun addUser(authData: AuthData) {
            val user =
                UserEntity(
                    uid = authData.uid,
                    username = "",
                    avatar = "",
                    auth = authData.toJson(),
                )
            upsertUser(user)
            clearVideoStateIfAccountChanges(authData.uid)
            authData.saveToPrefs()
            syncToAuthRepository(
                uid = authData.uid,
                sessData = authData.sessData,
                biliJct = authData.biliJct,
                accessToken = authData.accessToken,
            )
            connectChannel(authData.accessToken)
            danmakuFilterRepository.onAccountChanged(authData.uid)
            _uiState.update {
                it.copy(
                    isLogin = true,
                    uid = authData.uid,
                )
            }
            refreshUserInfo()
        }

        /**
         * 从网络刷新当前用户信息（用户名、头像）。
         *
         * 调用 BiliHttpApi 获取用户自身信息，更新 Room 和 [uiState]。
         *
         * 请求发出去时是哪个账号，回来就只能写进哪个账号：等响应的这段时间里用户可能已经
         * 切换了账号，这时再去读 `Prefs.uid` 会把上一个账号的名字、头像写到新账号的行上。
         */
        suspend fun refreshUserInfo() {
            if (!Prefs.isLogin) return
            val requestedUid = Prefs.uid
            runCatching {
                val response: MyInfoData = BiliHttpApi.getUserSelfInfo().getResponseData()
                if (Prefs.uid != requestedUid) return
                val user = userDao.findUserByUid(requestedUid) ?: return
                user.username = response.name
                user.avatar = response.face
                userDao.update(user)
                _uiState.update {
                    it.copy(
                        username = response.name,
                        avatar = response.face,
                        level = response.levelExp.currentLevel,
                        currentMin = response.levelExp.currentMin,
                        exp = response.levelExp.currentExp,
                        nextExp = response.levelExp.nextExp,
                    )
                }
            }.onFailureExceptCancellation { e ->
                logger.warn(e) { "Failed to refresh user info" }
            }
        }

        /**
         * 从 Room 加载当前用户的用户名和头像（不请求网络）。
         */
        suspend fun reloadAvatar() {
            if (!Prefs.isLogin) return
            val user = userDao.findUserByUid(Prefs.uid) ?: return
            _uiState.update {
                it.copy(
                    username = user.username,
                    avatar = user.avatar,
                )
            }
        }

        override suspend fun logout() {
            // 点赞 / 投币 / 收藏状态与观看进度都是按账号记的，不能留给下一个登录的人
            videoInfoRepository.reset()
            val user = userDao.findUserByUid(Prefs.uid)
            if (user != null) {
                userDao.delete(user)
            }
            Prefs.apply {
                isLogin = false
                uid = 0L
                sid = ""
                sessData = ""
                biliJct = ""
                uidCkMd5 = ""
                accessToken = ""
                refreshToken = ""
                tokenExpiredDate = java.util.Date(0)
            }
            authRepository.apply {
                mid = null
                sessionData = null
                biliJct = null
                accessToken = null
            }
            // Web 请求的 Cookie 直接取自 BiliHttpApi，不清的话退出登录后仍带着旧账号的 SESSDATA
            BiliHttpApi.clearAccountCredentials()
            danmakuFilterRepository.onAccountChanged(null)
            channelRepository.close()
            _uiState.value = AccountUiState()
        }

        /**
         * 账号变了就清掉进程级的视频共享状态。
         *
         * 里面有上一个账号的点赞 / 收藏状态与观看进度，播放器和详情页都直接读它；
         * 详情在两分钟内还会被复用（`VideoInfoRepository.isDetailFresh`），不清的话下一个账号
         * 一进来看到的就是上一个账号的收藏状态和续播位置。
         *
         * @param uid 即将成为当前账号的 UID
         */
        private fun clearVideoStateIfAccountChanges(uid: Long) {
            if (Prefs.isLogin && uid != Prefs.uid) videoInfoRepository.reset()
        }

        /**
         * 切换无痕模式。
         */
        fun toggleIncognitoMode() {
            Prefs.incognitoMode = !Prefs.incognitoMode
            _uiState.update { it.copy(incognitoMode = Prefs.incognitoMode) }
        }

        // ===== 凭证自动续期 =====

        /**
         * 登录凭证自动续期，在后台调用。
         *
         * 只有一种凭证能自动续期：Web 扫码登录的 Cookie，走接口文档「Web 端 Cookie 刷新」的流程，要不要刷由服务端说。
         * TV 扫码登录拿到的 access_token 没有公开的续期接口，固定 180 天，只能在到期前提醒重新登录；
         * 这个功能上线之前做的 Web 扫码登录没存刷新口令，同样只能提醒。
         *
         * 换到新 Cookie 先存下来，再去「确认更新」：确认之后旧的作废，新 Cookie 那时候还只在内存里的话，
         * 中间出任何问题都是把自己锁在外面。等响应的这段时间里用户可能已经退出或切换了账号，存之前再核对一遍。
         *
         * @param now 当前时间（毫秒），测试时固定
         * @return 见 [CredentialRenewal]
         */
        suspend fun renewCredentials(now: Long = System.currentTimeMillis()): CredentialRenewal {
            if (!Prefs.isLogin) return CredentialRenewal.NothingToDo

            val refreshToken = Prefs.refreshToken
            // Web 扫码登录才有 Cookie 的刷新口令；TV 扫码登录存的 refresh_token 是 App 的，用不上
            if (Prefs.accessToken.isBlank() && refreshToken.isNotBlank()) {
                val requestedUid = Prefs.uid
                val renewed =
                    runCatching { loginRepository.renewWebCookie(WebCredentials(currentWebCookies(), refreshToken)) }
                        .onFailureExceptCancellation { error ->
                            logger.warn(error) { "Failed to renew web cookies" }
                        }.getOrElse {
                            // 旧的凭证原样留着：服务端没收到确认，它们还能用
                            return CredentialRenewal.Failed
                        }
                if (renewed !is WebCookieRenewal.Refreshed) return CredentialRenewal.NothingToDo

                // 账号已经换了（退出、切换）时 storeCredentials 会拒收：这套新 Cookie 是上一个账号的
                val stored =
                    runCatching { storeCredentials(renewed.toAuthData(requestedUid)) }
                        .onFailureExceptCancellation { error ->
                            logger.warn(error) { "Failed to store renewed web cookies" }
                        }.getOrDefault(false)
                if (!stored) return CredentialRenewal.NothingToDo

                // 确认失败不算续期失败：新 Cookie 已经存好、能用，只是旧的没被作废
                val confirmed =
                    runCatching {
                        loginRepository.confirmWebCookieRenewal(
                            credentials = WebCredentials(renewed.cookies, renewed.refreshToken),
                            oldRefreshToken = refreshToken,
                        )
                    }.onFailureExceptCancellation { error ->
                        logger.warn(error) { "Failed to confirm the web cookie renewal" }
                    }.getOrDefault(false)
                if (confirmed) {
                    logger.info { "Web cookies renewed" }
                } else {
                    logger.warn { "Web cookies renewed, but the old ones were not retired" }
                }
                return CredentialRenewal.Renewed
            }

            return expiringIn(now, Prefs.tokenExpiredDate.time)
        }

        /** 当前账号在 Prefs 里的 Web Cookie。 */
        private fun currentWebCookies(): WebCookies =
            WebCookies(
                dedeUserId = Prefs.uid,
                dedeUserIdCkMd5 = Prefs.uidCkMd5,
                sid = Prefs.sid,
                biliJct = Prefs.biliJct,
                sessData = Prefs.sessData,
                expiredDate = Date(Prefs.tokenExpiredDate.time),
            )

        /** 续期拿到的凭证。账号不变，access_token 仍是空的（Web 登录没有）。 */
        private fun WebCookieRenewal.Refreshed.toAuthData(requestedUid: Long): AuthData =
            AuthData(
                uid = requestedUid,
                uidCkMd5 = cookies.dedeUserIdCkMd5,
                sid = cookies.sid,
                biliJct = cookies.biliJct,
                sessData = cookies.sessData,
                tokenExpiredDate = cookies.expiredDate.time,
                accessToken = "",
                refreshToken = refreshToken,
            )

        /**
         * 把续期后的凭证写进 Room、Prefs 和请求层。
         *
         * @return 是否写了；账号已经不是这个了（退出、切换）或者换回来的不是同一个账号时返回 false
         */
        private suspend fun storeCredentials(authData: AuthData): Boolean {
            val sameAccount = Prefs.isLogin && Prefs.uid == authData.uid && authData.uidCkMd5 == Prefs.uidCkMd5
            if (!sameAccount) {
                logger.warn { "Account changed while renewing cookies, renewed credentials dropped" }
                return false
            }
            // 多账号表里也要换：切走再切回来时用的是这里存的凭证
            userDao.findUserByUid(authData.uid)?.let { user ->
                user.auth = authData.toJson()
                userDao.update(user)
            }
            authData.saveToPrefs()
            syncToAuthRepository(
                uid = authData.uid,
                sessData = authData.sessData,
                biliJct = authData.biliJct,
                accessToken = authData.accessToken,
            )
            return true
        }

        /** 没法自动续期的凭证快到期了：从到期前 [EXPIRY_REMIND_DAYS] 天起提醒。 */
        private fun expiringIn(
            now: Long,
            expiresAt: Long,
        ): CredentialRenewal {
            if (expiresAt <= 0L) return CredentialRenewal.NothingToDo
            val daysLeft = TimeUnit.MILLISECONDS.toDays(expiresAt - now)
            return if (daysLeft in 0..EXPIRY_REMIND_DAYS.toLong()) {
                CredentialRenewal.Expiring(daysLeft.toInt())
            } else {
                CredentialRenewal.NothingToDo
            }
        }

        private companion object {
            /** 没法自动续期的凭证，从到期前这么多天开始提醒。 */
            const val EXPIRY_REMIND_DAYS = 14
        }
    }

/**
 * 登录凭证续期的结果，见 [AccountRepositoryImpl.renewCredentials]。
 */
sealed interface CredentialRenewal {
    /** 不用做什么。 */
    data object NothingToDo : CredentialRenewal

    /** Cookie 已经换成新的，也存下来了。 */
    data object Renewed : CredentialRenewal

    /** 服务端要求续期但没成功，或者凭证已经失效：旧的原样留着，但随时可能不能用，要重新登录。 */
    data object Failed : CredentialRenewal

    /**
     * 没法自动续期的凭证快到期了。
     *
     * @property daysLeft 还剩几天，0 表示今天到期
     */
    data class Expiring(
        val daysLeft: Int,
    ) : CredentialRenewal
}

/**
 * 账户 UI 状态。
 *
 * @property isLogin 是否已登录。
 * @property uid 当前用户 UID。
 * @property username 用户名。
 * @property avatar 头像 URL。
 * @property level 用户等级。
 * @property currentMin 当前等级经验最低值。
 * @property exp 当前经验值（总经验）。
 * @property nextExp 下一等级所需经验值（门槛，非剩余）。Lv6 满级时为 0。
 * @property incognitoMode 无痕模式。
 */
data class AccountUiState(
    val isLogin: Boolean = false,
    val uid: Long = 0L,
    val username: String = "",
    val avatar: String = "",
    val level: Int = 0,
    val currentMin: Int = 0,
    val exp: Int = 0,
    val nextExp: Int = 0,
    val incognitoMode: Boolean = false,
)
