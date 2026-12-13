package dev.frost819.newbv.app.data

import dev.frost819.newbv.app.data.danmaku.DanmakuFilterRepository
import dev.frost819.newbv.biliapi.http.BiliHttpApi
import dev.frost819.newbv.biliapi.http.entity.user.MyInfoData
import dev.frost819.newbv.biliapi.repositories.AuthRepository
import dev.frost819.newbv.biliapi.repositories.ChannelRepository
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
