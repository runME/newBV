package dev.frost819.newbv.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.data.danmaku.DanmakuFilterRepository
import dev.frost819.newbv.biliapi.entity.login.WebCookieRenewal
import dev.frost819.newbv.biliapi.entity.login.WebCookies
import dev.frost819.newbv.biliapi.entity.login.WebCredentials
import dev.frost819.newbv.biliapi.http.BiliHttpApi
import dev.frost819.newbv.biliapi.http.entity.AuthFailureException
import dev.frost819.newbv.biliapi.http.entity.BiliResponse
import dev.frost819.newbv.biliapi.http.entity.user.LevelInfo
import dev.frost819.newbv.biliapi.http.entity.user.MyInfoData
import dev.frost819.newbv.biliapi.repositories.AuthRepository
import dev.frost819.newbv.biliapi.repositories.ChannelRepository
import dev.frost819.newbv.biliapi.repositories.LoginRepository
import dev.frost819.newbv.data.datastore.Prefs
import dev.frost819.newbv.data.db.dao.UserDao
import dev.frost819.newbv.data.db.entity.UserEntity
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * [AccountRepositoryImpl] 的单元测试。
 *
 * 验证多账户管理、登录态持久化、凭证同步逻辑。
 * 使用 MockK mock [UserDao] 和 [BiliHttpApi]（静态 mock）。
 * Prefs 初始化一次，每个测试前 clear 重置。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AccountRepositoryImplTest {
    private lateinit var userDao: UserDao
    private lateinit var authRepository: AuthRepository
    private lateinit var channelRepository: ChannelRepository
    private lateinit var videoInfoRepository: VideoInfoRepository
    private lateinit var loginRepository: LoginRepository
    private lateinit var repository: AccountRepositoryImpl

    companion object {
        private lateinit var testDataStore: DataStore<Preferences>

        @JvmStatic
        @BeforeAll
        fun initPrefs() {
            Prefs.resetForTesting()
            val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
            val file = File.createTempFile("test_account_repo", ".preferences_pb")
            file.deleteOnExit()
            testDataStore =
                PreferenceDataStoreFactory.create(
                    scope = scope,
                    produceFile = { file },
                )
            Prefs.init(testDataStore)
        }

        @JvmStatic
        @AfterAll
        fun cleanup() {
            // Leave Prefs initialized to avoid async write exceptions
        }
    }

    @BeforeEach
    fun setUp() {
        runBlocking { Prefs.clear() }

        userDao = mockk(relaxed = true)
        videoInfoRepository = mockk(relaxed = true)
        authRepository = AuthRepository()
        channelRepository = mockk(relaxed = true)
        loginRepository = mockk(relaxed = true)

        mockkObject(BiliHttpApi)
        val myInfoData = mockk<MyInfoData>(relaxed = true)
        every { myInfoData.name } returns "testuser"
        every { myInfoData.face } returns "http://example.com/avatar.png"
        every { myInfoData.levelExp } returns
            LevelInfo(
                currentLevel = 6,
                currentMin = 50,
                currentExp = 100,
                nextExp = 200,
            )
        val mockResponse =
            BiliResponse<MyInfoData>(
                code = 0,
                message = "ok",
                data = myInfoData,
            )
        coEvery { BiliHttpApi.getUserSelfInfo() } returns mockResponse
        coEvery { BiliHttpApi.getDanmakuFilterRules() } returns emptyList()

        repository = newAccountRepository()
    }

    /** 构造一个凭证齐全的账号（[uid]）。 */
    private fun userWithUid(uid: Long): UserEntity =
        UserEntity(
            uid = uid,
            username = "testuser",
            avatar = "http://example.com/avatar.png",
            auth =
                AuthData(
                    uid = uid,
                    uidCkMd5 = "ckmd5",
                    sid = "sid-123",
                    biliJct = "jct-token",
                    sessData = "sess-data",
                    tokenExpiredDate = System.currentTimeMillis() + 86400000,
                ).toJson(),
        )

    /** 构造带 App 接口 token 的账号（[uid]）。 */
    private fun userWithAccessToken(uid: Long): UserEntity {
        val user = userWithUid(uid)
        user.auth = AuthData.fromJson(user.auth).copy(accessToken = "access-token").toJson()
        return user
    }

    /** 构造被测仓库；弹幕规则缓存用空实现，避免引入网络依赖。 */
    private fun newAccountRepository(): AccountRepositoryImpl {
        val danmakuFilterRepository = DanmakuFilterRepository(authRepository = authRepository)
        danmakuFilterRepository.scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        return AccountRepositoryImpl(
            userDao,
            authRepository,
            channelRepository,
            danmakuFilterRepository,
            videoInfoRepository,
            loginRepository,
        )
    }

    @AfterEach
    fun tearDown() {
        io.mockk.unmockkAll()
    }

    @Test
    fun `getAllUsers delegates to userDao`() =
        runTest {
            val users =
                listOf(
                    UserEntity(uid = 1L, username = "user1", avatar = "", auth = "{}"),
                    UserEntity(uid = 2L, username = "user2", avatar = "", auth = "{}"),
                )
            coEvery { userDao.getAll() } returns users

            val result = repository.getAllUsers()

            assertThat(result).hasSize(2)
            assertThat(result[0].username).isEqualTo("user1")
        }

    @Test
    fun `findUserByUid delegates to userDao`() =
        runTest {
            val user = UserEntity(uid = 100L, username = "test", avatar = "url", auth = "{}")
            coEvery { userDao.findUserByUid(100L) } returns user

            val result = repository.findUserByUid(100L)

            assertThat(result?.username).isEqualTo("test")
        }

    @Test
    fun `findUserByUid returns null when not found`() =
        runTest {
            coEvery { userDao.findUserByUid(any()) } returns null

            val result = repository.findUserByUid(999L)

            assertThat(result).isNull()
        }

    @Test
    fun `upsertUser updates auth when user exists`() =
        runTest {
            val existing = UserEntity(id = 1, uid = 100L, username = "old", avatar = "old_url", auth = "{}")
            val updated = UserEntity(id = null, uid = 100L, username = "", avatar = "", auth = "new_auth")
            coEvery { userDao.findUserByUid(100L) } returns existing

            repository.upsertUser(updated)

            coVerify { userDao.update(existing) }
            assertThat(existing.auth).isEqualTo("new_auth")
        }

    @Test
    fun `upsertUser inserts when user does not exist`() =
        runTest {
            val newUser = UserEntity(uid = 200L, username = "fresh", avatar = "", auth = "{}")
            coEvery { userDao.findUserByUid(200L) } returns null

            repository.upsertUser(newUser)

            coVerify { userDao.insert(newUser) }
        }

    @Test
    fun `refreshUserInfo ignores a response that arrives after the account changed`() =
        runTest {
            Prefs.isLogin = true
            Prefs.uid = 100L
            coEvery { userDao.findUserByUid(100L) } returns userWithUid(100L)
            val late = mockk<MyInfoData>(relaxed = true)
            every { late.mid } returns 100L
            every { late.name } returns "user-100"
            every { late.face } returns "http://example.com/100.png"
            every { late.levelExp } returns
                LevelInfo(
                    currentLevel = 6,
                    currentMin = 50,
                    currentExp = 100,
                    nextExp = 200,
                )
            // 100 的资料还在路上时切到了 200，接口回来的是 100 的名字和头像
            coEvery { BiliHttpApi.getUserSelfInfo() } coAnswers {
                Prefs.uid = 200L
                BiliResponse(code = 0, message = "ok", data = late)
            }

            repository.refreshUserInfo()

            // 不能查 200 的行，更不能把 100 的资料写进去
            coVerify(exactly = 0) { userDao.findUserByUid(200L) }
            coVerify(exactly = 0) { userDao.update(any()) }
            assertThat(repository.uiState.value.username).isEmpty()
        }

    @Test
    fun `deleteUser delegates to userDao`() =
        runTest {
            val user = UserEntity(uid = 100L, username = "test", avatar = "", auth = "{}")

            repository.deleteUser(user)

            coVerify { userDao.delete(user) }
        }

    @Test
    fun `isLogin reads from Prefs`() {
        Prefs.isLogin = false
        assertThat(repository.isLogin()).isFalse()

        Prefs.isLogin = true
        assertThat(repository.isLogin()).isTrue()
    }

    @Test
    fun `currentUid reads from Prefs`() {
        Prefs.uid = 42L
        assertThat(repository.currentUid()).isEqualTo(42L)
    }

    @Test
    fun `setCurrentUser saves auth to prefs and syncs to AuthRepository`() =
        runTest {
            val authData =
                AuthData(
                    uid = 100L,
                    uidCkMd5 = "ckmd5",
                    sid = "sid-123",
                    biliJct = "jct-token",
                    sessData = "sess-data",
                    tokenExpiredDate = System.currentTimeMillis() + 86400000,
                    accessToken = "access-token",
                    refreshToken = "refresh-token",
                )
            val user =
                UserEntity(
                    uid = 100L,
                    username = "testuser",
                    avatar = "http://example.com/avatar.png",
                    auth = authData.toJson(),
                )
            coEvery { userDao.findUserByUid(100L) } returns user

            repository.setCurrentUser(user)

            assertThat(Prefs.isLogin).isTrue()
            assertThat(Prefs.uid).isEqualTo(100L)
            assertThat(Prefs.sessData).isEqualTo("sess-data")
            assertThat(Prefs.biliJct).isEqualTo("jct-token")
            assertThat(Prefs.accessToken).isEqualTo("access-token")

            assertThat(authRepository.mid).isEqualTo(100L)
            assertThat(authRepository.sessionData).isEqualTo("sess-data")
            assertThat(authRepository.biliJct).isEqualTo("jct-token")
            assertThat(authRepository.accessToken).isEqualTo("access-token")
        }

    @Test
    fun `addUser persists to DB and sets current user`() =
        runTest {
            val authData =
                AuthData(
                    uid = 200L,
                    uidCkMd5 = "md5",
                    sid = "sid",
                    biliJct = "jct",
                    sessData = "sess",
                    tokenExpiredDate = System.currentTimeMillis() + 86400000,
                )
            coEvery { userDao.findUserByUid(200L) } returns null

            repository.addUser(authData)

            coVerify { userDao.insert(any()) }
            assertThat(Prefs.isLogin).isTrue()
            assertThat(Prefs.uid).isEqualTo(200L)
            assertThat(authRepository.mid).isEqualTo(200L)
        }

    @Test
    fun `cold start restores credentials without building the grpc channel`() {
        // Given: 冷启动时 Prefs 里已有登录态
        Prefs.isLogin = true
        Prefs.uid = 100L
        Prefs.accessToken = "access-token"
        Prefs.buvid = "buvid-xyz"

        // When: Application 启动，账号仓库第一次被构造
        val started = newAccountRepository()

        // Then: 凭证就位，但通道不在这里建——这里跑在主线程上，建通道要加载 gRPC 的网络栈
        assertThat(started.uiState.value.isLogin).isTrue()
        assertThat(authRepository.accessToken).isEqualTo("access-token")
        verify(exactly = 0) { channelRepository.initDefaultChannel(any(), any()) }
    }

    @Test
    fun `setCurrentUser rebuilds the grpc channel for the new account`() =
        runTest {
            // Given
            Prefs.buvid = "buvid-xyz"
            val callerThread = Thread.currentThread()
            val channelThreads = mutableListOf<Thread>()
            every { channelRepository.initDefaultChannel(any(), any()) } answers {
                channelThreads.add(Thread.currentThread())
                null
            }
            val user = userWithAccessToken(uid = 200L)
            coEvery { userDao.findUserByUid(200L) } returns user

            // When: 换号
            repository.setCurrentUser(user)

            // Then: 通道按新账号的 token 重建（旧账号的作废），而且不在调用方所在的线程上建
            verify(exactly = 1) { channelRepository.initDefaultChannel("access-token", "buvid-xyz") }
            assertThat(channelThreads).hasSize(1)
            assertThat(channelThreads).doesNotContain(callerThread)
        }

    @Test
    fun `addUser rebuilds the grpc channel for the new login`() =
        runTest {
            // Given: 登录接口返回的凭证
            Prefs.buvid = "buvid-xyz"
            val authData = AuthData.fromJson(userWithUid(200L).auth).copy(accessToken = "access-token")
            coEvery { userDao.findUserByUid(200L) } returns null

            // When
            repository.addUser(authData)

            // Then
            verify(exactly = 1) { channelRepository.initDefaultChannel("access-token", "buvid-xyz") }
        }

    @Test
    fun `logout closes the grpc channel of the account that signed out`() =
        runTest {
            Prefs.isLogin = true
            Prefs.uid = 100L
            coEvery { userDao.findUserByUid(100L) } returns null

            // When
            repository.logout()

            // Then
            verify(exactly = 1) { channelRepository.close() }
        }

    @Test
    fun `logout clears Prefs and AuthRepository`() =
        runTest {
            Prefs.isLogin = true
            Prefs.uid = 100L
            Prefs.sessData = "sess"
            Prefs.biliJct = "jct"
            authRepository.mid = 100L
            authRepository.sessionData = "sess"

            coEvery { userDao.findUserByUid(100L) } returns null

            repository.logout()

            assertThat(Prefs.isLogin).isFalse()
            assertThat(Prefs.uid).isEqualTo(0L)
            assertThat(Prefs.sessData).isEmpty()
            assertThat(authRepository.mid).isNull()
            assertThat(authRepository.sessionData).isNull()
        }

    @Test
    fun `logout clears the video state shared between the player and detail pages`() =
        runTest {
            // 点赞 / 投币 / 收藏状态与观看进度按账号记：不能留给下一个登录这台电视的人
            Prefs.isLogin = true
            Prefs.uid = 100L
            coEvery { userDao.findUserByUid(100L) } returns null

            repository.logout()

            verify(exactly = 1) { videoInfoRepository.reset() }
        }

    @Test
    fun `switching to another account clears the shared video state`() =
        runTest {
            Prefs.isLogin = true
            Prefs.uid = 100L
            val other = userWithUid(200L)
            coEvery { userDao.findUserByUid(200L) } returns other

            repository.setCurrentUser(other)

            verify(exactly = 1) { videoInfoRepository.reset() }
        }

    @Test
    fun `signing in again as the same account keeps the shared video state`() =
        runTest {
            // 同一个账号刷新了一下凭证：播放列表、观看进度都还是他的，不必清
            Prefs.isLogin = true
            Prefs.uid = 100L
            val same = userWithUid(100L)
            coEvery { userDao.findUserByUid(100L) } returns same

            repository.setCurrentUser(same)

            verify(exactly = 0) { videoInfoRepository.reset() }
        }

    @Test
    fun `logout clears the credentials the HTTP layer sends with Web requests`() =
        runTest {
            val authData =
                AuthData(
                    uid = 100L,
                    uidCkMd5 = "ckmd5",
                    sid = "sid-123",
                    biliJct = "jct-token",
                    sessData = "sess-data",
                    tokenExpiredDate = System.currentTimeMillis() + 86400000,
                    accessToken = "access-token",
                    refreshToken = "refresh-token",
                )
            val user =
                UserEntity(
                    uid = 100L,
                    username = "testuser",
                    avatar = "http://example.com/avatar.png",
                    auth = authData.toJson(),
                )
            coEvery { userDao.findUserByUid(100L) } returns user
            repository.setCurrentUser(user)
            // 先确认凭证确实到了 HTTP 层，否则下面的断言说明不了问题
            assertThat(BiliHttpApi.sessData).isEqualTo("sess-data")
            assertThat(BiliHttpApi.accessToken).isEqualTo("access-token")
            BiliHttpApi.buvid3 = "device-buvid"

            repository.logout()

            assertThat(BiliHttpApi.sessData).isEmpty()
            assertThat(BiliHttpApi.biliJct).isEmpty()
            assertThat(BiliHttpApi.mid).isNull()
            assertThat(BiliHttpApi.accessToken).isEmpty()
            // 设备标识不属于账号，退出登录后保留
            assertThat(BiliHttpApi.buvid3).isEqualTo("device-buvid")
        }

    @Test
    fun `logout deletes user from DB if exists`() =
        runTest {
            val user = UserEntity(uid = 100L, username = "test", avatar = "", auth = "{}")
            Prefs.isLogin = true
            Prefs.uid = 100L
            coEvery { userDao.findUserByUid(100L) } returns user

            repository.logout()

            coVerify { userDao.delete(user) }
        }

    @Test
    fun `toggleIncognitoMode toggles Prefs`() {
        val initial = Prefs.incognitoMode
        repository.toggleIncognitoMode()
        assertThat(Prefs.incognitoMode).isEqualTo(!initial)
        repository.toggleIncognitoMode()
        assertThat(Prefs.incognitoMode).isEqualTo(initial)
    }

    @Test
    fun `initFromPrefs syncs when already logged in`() {
        Prefs.isLogin = true
        Prefs.uid = 300L
        Prefs.sessData = "test-sess"
        Prefs.biliJct = "test-jct"
        Prefs.accessToken = "test-token"

        val newRepo = newAccountRepository()

        assertThat(authRepository.mid).isEqualTo(300L)
        assertThat(authRepository.sessionData).isEqualTo("test-sess")
        assertThat(authRepository.biliJct).isEqualTo("test-jct")
        assertThat(authRepository.accessToken).isEqualTo("test-token")
        assertThat(newRepo.uiState.value.isLogin).isTrue()
        assertThat(newRepo.uiState.value.uid).isEqualTo(300L)
    }

    @Test
    fun `initFromPrefs does nothing when not logged in`() {
        Prefs.isLogin = false

        val newRepo = newAccountRepository()

        assertThat(authRepository.mid).isNull()
        assertThat(newRepo.uiState.value.isLogin).isFalse()
    }

    // ── refreshUserInfo ──────────────────────────────────────────────

    @Test
    fun `refreshUserInfo updates username avatar and level from API`() =
        runTest {
            Prefs.isLogin = true
            Prefs.uid = 100L
            val user = UserEntity(uid = 100L, username = "old_name", avatar = "old_avatar", auth = "{}")
            coEvery { userDao.findUserByUid(100L) } returns user

            repository.refreshUserInfo()

            assertThat(repository.uiState.value.username).isEqualTo("testuser")
            assertThat(repository.uiState.value.avatar).isEqualTo("http://example.com/avatar.png")
            assertThat(repository.uiState.value.level).isEqualTo(6)
            assertThat(repository.uiState.value.currentMin).isEqualTo(50)
            assertThat(repository.uiState.value.exp).isEqualTo(100)
            assertThat(repository.uiState.value.nextExp).isEqualTo(200)
        }

    @Test
    fun `refreshUserInfo does nothing when not logged in`() =
        runTest {
            Prefs.isLogin = false

            repository.refreshUserInfo()

            coVerify(exactly = 0) { userDao.findUserByUid(any()) }
        }

    @Test
    fun `refreshUserInfo returns when user not found in DB`() =
        runTest {
            Prefs.isLogin = true
            Prefs.uid = 999L
            coEvery { userDao.findUserByUid(999L) } returns null

            repository.refreshUserInfo()

            assertThat(repository.uiState.value.username).isEmpty()
        }

    @Test
    fun `refreshUserInfo persists updated username and avatar to DB`() =
        runTest {
            Prefs.isLogin = true
            Prefs.uid = 100L
            val user = UserEntity(uid = 100L, username = "old", avatar = "old", auth = "{}")
            coEvery { userDao.findUserByUid(100L) } returns user

            repository.refreshUserInfo()

            coVerify {
                userDao.update(
                    match { it.username == "testuser" && it.avatar == "http://example.com/avatar.png" },
                )
            }
        }

    @Test
    fun `refreshUserInfo catches exception without crashing`() =
        runTest {
            Prefs.isLogin = true
            Prefs.uid = 100L
            coEvery { BiliHttpApi.getUserSelfInfo() } throws RuntimeException("network error")
            coEvery { userDao.findUserByUid(100L) } returns
                UserEntity(uid = 100L, username = "u", avatar = "a", auth = "{}")

            repository.refreshUserInfo()

            assertThat(repository.uiState.value.username).isEmpty()
        }

    // ── reloadAvatar ────────────────────────────────────────────────

    @Test
    fun `reloadAvatar updates username and avatar from DB`() =
        runTest {
            Prefs.isLogin = true
            Prefs.uid = 100L
            val user = UserEntity(uid = 100L, username = "db_user", avatar = "db_avatar", auth = "{}")
            coEvery { userDao.findUserByUid(100L) } returns user

            repository.reloadAvatar()

            assertThat(repository.uiState.value.username).isEqualTo("db_user")
            assertThat(repository.uiState.value.avatar).isEqualTo("db_avatar")
        }

    @Test
    fun `reloadAvatar does nothing when not logged in`() =
        runTest {
            Prefs.isLogin = false

            repository.reloadAvatar()

            coVerify(exactly = 0) { userDao.findUserByUid(any()) }
        }

    @Test
    fun `reloadAvatar returns when user not found in DB`() =
        runTest {
            Prefs.isLogin = true
            Prefs.uid = 999L
            coEvery { userDao.findUserByUid(999L) } returns null

            repository.reloadAvatar()

            assertThat(repository.uiState.value.username).isEmpty()
        }

    // ── uiState ─────────────────────────────────────────────────────

    @Test
    fun `uiState reflects level info after setCurrentUser`() =
        runTest {
            val authData =
                AuthData(
                    uid = 100L,
                    uidCkMd5 = "ckmd5",
                    sid = "sid",
                    biliJct = "jct",
                    sessData = "sess",
                    tokenExpiredDate = System.currentTimeMillis() + 86400000,
                )
            val user =
                UserEntity(
                    uid = 100L,
                    username = "testuser",
                    avatar = "http://example.com/avatar.png",
                    auth = authData.toJson(),
                )
            coEvery { userDao.findUserByUid(100L) } returns user

            repository.setCurrentUser(user)

            assertThat(repository.uiState.value.isLogin).isTrue()
            assertThat(repository.uiState.value.uid).isEqualTo(100L)
            assertThat(repository.uiState.value.level).isEqualTo(6)
            assertThat(repository.uiState.value.exp).isEqualTo(100)
        }

    @Test
    fun `uiState shows login state after addUser`() =
        runTest {
            val authData =
                AuthData(
                    uid = 200L,
                    uidCkMd5 = "md5",
                    sid = "sid",
                    biliJct = "jct",
                    sessData = "sess",
                    tokenExpiredDate = System.currentTimeMillis() + 86400000,
                )
            coEvery { userDao.findUserByUid(200L) } returns null

            repository.addUser(authData)

            assertThat(repository.uiState.value.isLogin).isTrue()
            assertThat(repository.uiState.value.uid).isEqualTo(200L)
        }

    @Test
    fun `uiState resets to default after logout`() =
        runTest {
            Prefs.isLogin = true
            Prefs.uid = 100L
            coEvery { userDao.findUserByUid(100L) } returns null

            repository.logout()

            val state = repository.uiState.value
            assertThat(state.isLogin).isFalse()
            assertThat(state.uid).isEqualTo(0L)
            assertThat(state.username).isEmpty()
        }

    @Test
    fun `toggleIncognitoMode updates uiState`() {
        val initial = repository.uiState.value.incognitoMode

        repository.toggleIncognitoMode()
        assertThat(repository.uiState.value.incognitoMode).isEqualTo(!initial)

        repository.toggleIncognitoMode()
        assertThat(repository.uiState.value.incognitoMode).isEqualTo(initial)
    }

    // ===== 凭证自动续期 =====

    /** 固定的「现在」。 */
    private val now = 1_800_000_000_000L

    /** 服务端换回来的一套新 Cookie。 */
    private val renewed
        get() =
            WebCookieRenewal.Refreshed(
                cookies =
                    WebCookies(
                        dedeUserId = 42L,
                        dedeUserIdCkMd5 = "ckmd5",
                        sid = "sid-new",
                        biliJct = "jct-new",
                        sessData = "sess-new",
                        expiredDate = Date(now + TimeUnit.DAYS.toMillis(180)),
                    ),
                refreshToken = "refresh-new",
            )

    /** 当前的 Web 扫码登录账号写进 Prefs（没有 access_token，带 Cookie 的刷新口令）。 */
    private fun logInAsWeb(refreshToken: String = "refresh-old") {
        AuthData(
            uid = 42L,
            uidCkMd5 = "ckmd5",
            sid = "sid-old",
            biliJct = "jct-old",
            sessData = "sess-old",
            tokenExpiredDate = now + TimeUnit.DAYS.toMillis(30),
            accessToken = "",
            refreshToken = refreshToken,
        ).saveToPrefs()
    }

    @Test
    fun `renewCredentials does nothing when logged out`() =
        runTest {
            assertThat(repository.renewCredentials(now = now)).isEqualTo(CredentialRenewal.NothingToDo)

            coVerify(exactly = 0) { loginRepository.renewWebCookie(any()) }
        }

    @Test
    fun `renewCredentials stores renewed cookies everywhere before confirming with the old token`() =
        runTest {
            logInAsWeb()
            coEvery { loginRepository.renewWebCookie(any()) } returns renewed
            coEvery { loginRepository.confirmWebCookieRenewal(any(), any()) } coAnswers {
                // 确认之后旧 Cookie 就作废了，所以走到这一步时新的必须已经存好
                assertThat(Prefs.sessData).isEqualTo("sess-new")
                true
            }
            val stored = userWithUid(42L)
            coEvery { userDao.findUserByUid(42L) } returns stored

            assertThat(repository.renewCredentials(now = now)).isEqualTo(CredentialRenewal.Renewed)

            val sent = slot<WebCredentials>()
            coVerify(exactly = 1) { loginRepository.renewWebCookie(capture(sent)) }
            assertThat(sent.captured.cookies.sessData).isEqualTo("sess-old")
            assertThat(sent.captured.cookies.biliJct).isEqualTo("jct-old")
            assertThat(sent.captured.refreshToken).isEqualTo("refresh-old")
            coVerify(exactly = 1) {
                loginRepository.confirmWebCookieRenewal(match { it.cookies.biliJct == "jct-new" }, "refresh-old")
            }

            assertThat(Prefs.sessData).isEqualTo("sess-new")
            assertThat(Prefs.biliJct).isEqualTo("jct-new")
            assertThat(Prefs.sid).isEqualTo("sid-new")
            assertThat(Prefs.refreshToken).isEqualTo("refresh-new")
            assertThat(Prefs.tokenExpiredDate.time).isEqualTo(renewed.cookies.expiredDate.time)
            assertThat(Prefs.accessToken).isEmpty()
            assertThat(authRepository.sessionData).isEqualTo("sess-new")
            assertThat(authRepository.biliJct).isEqualTo("jct-new")
            // 多账号表里存的是同一套
            val saved = AuthData.fromJson(stored.auth)
            assertThat(saved.sessData).isEqualTo("sess-new")
            assertThat(saved.refreshToken).isEqualTo("refresh-new")
            assertThat(saved.tokenExpiredDate).isEqualTo(renewed.cookies.expiredDate.time)
        }

    @Test
    fun `renewCredentials keeps everything when the server says no refresh is needed`() =
        runTest {
            logInAsWeb()
            coEvery { loginRepository.renewWebCookie(any()) } returns WebCookieRenewal.NotNeeded

            assertThat(repository.renewCredentials(now = now)).isEqualTo(CredentialRenewal.NothingToDo)

            assertThat(Prefs.sessData).isEqualTo("sess-old")
            coVerify(exactly = 0) { loginRepository.confirmWebCookieRenewal(any(), any()) }
        }

    @Test
    fun `renewCredentials keeps the old cookies when the server rejects the renewal`() =
        runTest {
            logInAsWeb()
            coEvery { loginRepository.renewWebCookie(any()) } throws IllegalStateException("refresh_csrf 错误")

            assertThat(repository.renewCredentials(now = now)).isEqualTo(CredentialRenewal.Failed)

            assertThat(Prefs.sessData).isEqualTo("sess-old")
            assertThat(Prefs.refreshToken).isEqualTo("refresh-old")
            assertThat(Prefs.isLogin).isTrue()
            coVerify(exactly = 0) { loginRepository.confirmWebCookieRenewal(any(), any()) }
        }

    @Test
    fun `renewCredentials reports cookies the server no longer accepts`() =
        runTest {
            logInAsWeb()
            coEvery { loginRepository.renewWebCookie(any()) } throws AuthFailureException("账号未登录")

            assertThat(repository.renewCredentials(now = now)).isEqualTo(CredentialRenewal.Failed)

            assertThat(Prefs.sessData).isEqualTo("sess-old")
        }

    @Test
    fun `renewCredentials still counts as renewed when only the confirmation fails`() =
        runTest {
            logInAsWeb()
            coEvery { loginRepository.renewWebCookie(any()) } returns renewed
            coEvery { loginRepository.confirmWebCookieRenewal(any(), any()) } throws IllegalStateException("boom")

            assertThat(repository.renewCredentials(now = now)).isEqualTo(CredentialRenewal.Renewed)

            assertThat(Prefs.sessData).isEqualTo("sess-new")
            assertThat(authRepository.sessionData).isEqualTo("sess-new")
        }

    @Test
    fun `renewCredentials drops renewed cookies when the account was switched meanwhile`() =
        runTest {
            logInAsWeb()
            coEvery { loginRepository.renewWebCookie(any()) } coAnswers {
                // 等响应的这段时间里用户换了号
                AuthData(
                    uid = 7L,
                    uidCkMd5 = "other-md5",
                    sid = "sid-other",
                    biliJct = "jct-other",
                    sessData = "sess-other",
                    tokenExpiredDate = now + TimeUnit.DAYS.toMillis(30),
                ).saveToPrefs()
                renewed
            }

            assertThat(repository.renewCredentials(now = now)).isEqualTo(CredentialRenewal.NothingToDo)

            // 新 Cookie 是 42 号的，不能盖到 7 号头上；也不去确认，免得把 42 号的旧 Cookie 作废
            assertThat(Prefs.uid).isEqualTo(7L)
            assertThat(Prefs.sessData).isEqualTo("sess-other")
            coVerify(exactly = 0) { loginRepository.confirmWebCookieRenewal(any(), any()) }
        }

    @Test
    fun `renewCredentials drops renewed cookies when the user signed out meanwhile`() =
        runTest {
            logInAsWeb()
            coEvery { loginRepository.renewWebCookie(any()) } coAnswers {
                Prefs.isLogin = false
                renewed
            }

            assertThat(repository.renewCredentials(now = now)).isEqualTo(CredentialRenewal.NothingToDo)

            assertThat(Prefs.isLogin).isFalse()
            assertThat(Prefs.sessData).isEqualTo("sess-old")
        }

    @Test
    fun `renewCredentials does not touch tv logins and reports them when they are about to expire`() =
        runTest {
            AuthData
                .fromJson(
                    userWithAccessToken(42L).auth,
                ).copy(tokenExpiredDate = now + TimeUnit.DAYS.toMillis(5))
                .saveToPrefs()

            assertThat(repository.renewCredentials(now = now)).isEqualTo(CredentialRenewal.Expiring(daysLeft = 5))

            coVerify(exactly = 0) { loginRepository.renewWebCookie(any()) }
        }

    @Test
    fun `renewCredentials reports credentials that expire today as zero days left`() =
        runTest {
            AuthData
                .fromJson(
                    userWithAccessToken(42L).auth,
                ).copy(tokenExpiredDate = now + TimeUnit.HOURS.toMillis(3))
                .saveToPrefs()

            assertThat(repository.renewCredentials(now = now)).isEqualTo(CredentialRenewal.Expiring(daysLeft = 0))
        }

    @Test
    fun `renewCredentials stays quiet while the credentials are far from expiring`() =
        runTest {
            AuthData
                .fromJson(
                    userWithAccessToken(42L).auth,
                ).copy(tokenExpiredDate = now + TimeUnit.DAYS.toMillis(15))
                .saveToPrefs()

            assertThat(repository.renewCredentials(now = now)).isEqualTo(CredentialRenewal.NothingToDo)
        }

    @Test
    fun `renewCredentials cannot renew a web login made before refresh tokens were kept`() =
        runTest {
            // 旧版本做的 Web 扫码登录：没有 access_token，也没有刷新口令
            logInAsWeb(refreshToken = "")
            AuthData.fromPrefs().copy(tokenExpiredDate = now + TimeUnit.DAYS.toMillis(3)).saveToPrefs()

            assertThat(repository.renewCredentials(now = now)).isEqualTo(CredentialRenewal.Expiring(daysLeft = 3))

            coVerify(exactly = 0) { loginRepository.renewWebCookie(any()) }
        }
}
