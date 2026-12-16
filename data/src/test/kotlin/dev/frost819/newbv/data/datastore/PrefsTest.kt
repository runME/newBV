package dev.frost819.newbv.data.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.data.security.CredentialCipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.Path.Companion.toPath
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * [Prefs] 的单元测试。
 *
 * 验证偏好设置的默认值、读写、枚举映射、buvid 自动生成。
 * 使用临时文件创建真实 DataStore，不依赖 Android 环境。
 */
class PrefsTest {
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var tempDir: File

    @BeforeEach
    fun setUp() {
        tempDir =
            kotlin.io.path
                .createTempDirectory(prefix = "prefs_test")
                .toFile()
        dataStore =
            PreferenceDataStoreFactory.create(
                scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
                produceFile = { File(tempDir, "Test.preferences_pb") },
            )
        Prefs.resetForTesting()
        Prefs.init(dataStore)
    }

    @AfterEach
    fun tearDown() {
        // 先等后台写入结束，再删 DataStore 文件，否则写入失败会以未捕获异常报到后面的测试里
        runBlocking { Prefs.awaitPendingWrites() }
        Prefs.resetForTesting()
        tempDir.deleteRecursively()
    }

    // ===== 默认值测试 =====

    @Test
    fun `default isLogin is false`() {
        assertThat(Prefs.isLogin).isFalse()
    }

    @Test
    fun `default uid is zero`() {
        assertThat(Prefs.uid).isEqualTo(0L)
    }

    @Test
    fun `default sessData is empty`() {
        assertThat(Prefs.sessData).isEmpty()
    }

    @Test
    fun `default biliJct is empty`() {
        assertThat(Prefs.biliJct).isEmpty()
    }

    @Test
    fun `default incognitoMode is false`() {
        assertThat(Prefs.incognitoMode).isFalse()
    }

    @Test
    fun `default apiType is Web`() {
        assertThat(Prefs.apiType).isEqualTo(ApiType.Web)
    }

    @Test
    fun `default quality is R1080P`() {
        assertThat(Prefs.defaultQuality).isEqualTo(Resolution.R1080P)
    }

    @Test
    fun `default videoCodec is AVC`() {
        assertThat(Prefs.defaultVideoCodec).isEqualTo(VideoCodec.AVC)
    }

    @Test
    fun `default audio is A192K`() {
        assertThat(Prefs.defaultAudio).isEqualTo(Audio.A192K)
    }

    @Test
    fun `default actionAfterPlay is PlayNext`() {
        assertThat(Prefs.actionAfterPlay).isEqualTo(ActionAfterPlay.PlayNext)
    }

    @Test
    fun `default playSpeed is X1`() {
        assertThat(Prefs.defaultPlaySpeed).isEqualTo(PlaySpeed.X1)
    }

    @Test
    fun `default danmakuScale is 1_75`() {
        assertThat(Prefs.defaultDanmakuScale).isEqualTo(1.75f)
    }

    @Test
    fun `default danmakuOpacity is 0_7`() {
        assertThat(Prefs.defaultDanmakuOpacity).isEqualTo(0.7f)
    }

    @Test
    fun `default danmakuArea is 0_5`() {
        assertThat(Prefs.defaultDanmakuArea).isEqualTo(0.5f)
    }

    @Test
    fun `default danmakuMask is false`() {
        assertThat(Prefs.defaultDanmakuMask).isFalse()
    }

    @Test
    fun `default subtitleFontSize is 24`() {
        assertThat(Prefs.defaultSubtitleFontSize).isEqualTo(24)
    }

    @Test
    fun `default subtitleBackgroundOpacity is 0_4`() {
        assertThat(Prefs.defaultSubtitleBackgroundOpacity).isEqualTo(0.4f)
    }

    @Test
    fun `default subtitleBottomPadding is 12`() {
        assertThat(Prefs.defaultSubtitleBottomPadding).isEqualTo(12)
    }

    @Test
    fun `default showVideoInfo is true`() {
        assertThat(Prefs.showVideoInfo).isTrue()
    }

    @Test
    fun `default showPersistentSeek is false`() {
        assertThat(Prefs.showPersistentSeek).isFalse()
    }

    @Test
    fun `default showCommentReplyPreview is false`() {
        assertThat(Prefs.showCommentReplyPreview).isFalse()
    }

    @Test
    fun `default density is 2f`() {
        assertThat(Prefs.density).isEqualTo(2f)
    }

    @Test
    fun `default homeLeftNavItem is Home`() {
        assertThat(Prefs.homeLeftNavItem).isEqualTo(LeftNaviItem.Home)
    }

    @Test
    fun `default firstHomeTopNavItem is Dynamics`() {
        assertThat(Prefs.firstHomeTopNavItem).isEqualTo(HomeTopNavItem.Dynamics)
    }

    @Test
    fun `default firstPersonalTopNavItem is Favorite`() {
        // 个人页默认从收藏开始：页签顺序是收藏、历史、追番、稍后再看
        assertThat(Prefs.firstPersonalTopNavItem).isEqualTo(PersonalTopNavItem.Favorite)
    }

    @Test
    fun `default showHotword is true`() {
        assertThat(Prefs.showHotword).isTrue()
    }

    @Test
    fun `default themeMode is FollowSystem`() {
        assertThat(Prefs.themeMode).isEqualTo(ThemeMode.FollowSystem)
    }

    @Test
    fun `default cacheThreshold is 0`() {
        assertThat(Prefs.cacheThreshold).isEqualTo(0)
    }

    @Test
    fun `default cacheAutoClean is true`() {
        assertThat(Prefs.cacheAutoClean).isTrue()
    }

    @Test
    fun `default crashReportEnabled is false`() {
        assertThat(Prefs.crashReportEnabled).isFalse()
    }

    @Test
    fun `default enableSoftwareVideoDecoder is false`() {
        assertThat(Prefs.enableSoftwareVideoDecoder).isFalse()
    }

    @Test
    fun `default hdrQualityEnabled is true`() {
        assertThat(Prefs.hdrQualityEnabled).isTrue()
    }

    @Test
    fun `default playerCustomShortcuts is empty`() {
        assertThat(Prefs.playerCustomShortcuts).isEmpty()
    }

    @Test
    fun `default tokenExpiredDate is epoch`() {
        assertThat(Prefs.tokenExpiredDate.time).isEqualTo(0L)
    }

    @Test
    fun `default danmakuTypes contains All Rolling Top Bottom`() {
        assertThat(Prefs.defaultDanmakuTypes).containsExactly(
            DanmakuType.All,
            DanmakuType.Rolling,
            DanmakuType.Top,
            DanmakuType.Bottom,
        )
    }

    // ===== 读写测试 =====

    @Test
    fun `write and read basic types`() =
        runBlocking {
            Prefs.isLogin = true
            Prefs.uid = 12345L
            Prefs.sessData = "test_sessdata"
            Prefs.biliJct = "test_bili_jct"
            Prefs.incognitoMode = true
            Prefs.density = 2.5f
            Prefs.cacheThreshold = 1000

            awaitAsyncWrite()

            assertThat(Prefs.isLogin).isTrue()
            assertThat(Prefs.uid).isEqualTo(12345L)
            assertThat(Prefs.sessData).isEqualTo("test_sessdata")
            assertThat(Prefs.biliJct).isEqualTo("test_bili_jct")
            assertThat(Prefs.incognitoMode).isTrue()
            assertThat(Prefs.density).isEqualTo(2.5f)
            assertThat(Prefs.cacheThreshold).isEqualTo(1000)
        }

    @Test
    fun `write and read hdrQualityEnabled`() =
        runBlocking {
            Prefs.hdrQualityEnabled = false

            awaitAsyncWrite()

            assertThat(Prefs.hdrQualityEnabled).isFalse()
        }

    @Test
    fun `write and read enum types`() =
        runBlocking {
            Prefs.apiType = ApiType.App
            Prefs.defaultQuality = Resolution.R4K
            Prefs.defaultVideoCodec = VideoCodec.HEVC
            Prefs.defaultAudio = Audio.AHiRes
            Prefs.actionAfterPlay = ActionAfterPlay.Exit
            Prefs.defaultPlaySpeed = PlaySpeed.X2
            Prefs.themeMode = ThemeMode.Dark
            Prefs.homeLeftNavItem = LeftNaviItem.Search

            awaitAsyncWrite()

            assertThat(Prefs.apiType).isEqualTo(ApiType.App)
            assertThat(Prefs.defaultQuality).isEqualTo(Resolution.R4K)
            assertThat(Prefs.defaultVideoCodec).isEqualTo(VideoCodec.HEVC)
            assertThat(Prefs.defaultAudio).isEqualTo(Audio.AHiRes)
            assertThat(Prefs.actionAfterPlay).isEqualTo(ActionAfterPlay.Exit)
            assertThat(Prefs.defaultPlaySpeed).isEqualTo(PlaySpeed.X2)
            assertThat(Prefs.themeMode).isEqualTo(ThemeMode.Dark)
            assertThat(Prefs.homeLeftNavItem).isEqualTo(LeftNaviItem.Search)
        }

    @Test
    fun `write and read date type`() =
        runBlocking {
            val testDate = java.util.Date(1700000000000L)
            Prefs.tokenExpiredDate = testDate

            awaitAsyncWrite()

            assertThat(Prefs.tokenExpiredDate.time).isEqualTo(1700000000000L)
        }

    @Test
    fun `write and read danmaku types list`() =
        runBlocking {
            val types = listOf(DanmakuType.Top, DanmakuType.Bottom)
            Prefs.defaultDanmakuTypes = types

            awaitAsyncWrite()

            assertThat(Prefs.defaultDanmakuTypes).containsExactly(DanmakuType.Top, DanmakuType.Bottom)
        }

    @Test
    fun `write persists to DataStore and survives reinit`() =
        runBlocking {
            Prefs.uid = 99999L
            Prefs.isLogin = true
            awaitAsyncWrite()

            // 重置并重新初始化（模拟应用重启）
            Prefs.resetForTesting()
            Prefs.init(dataStore)

            assertThat(Prefs.uid).isEqualTo(99999L)
            assertThat(Prefs.isLogin).isTrue()
        }

    // ===== buvid 自动生成测试 =====

    @Test
    fun `buvid is auto generated when missing`() {
        val buvid = Prefs.buvid
        assertThat(buvid).startsWith("XY")
        assertThat(buvid.length).isEqualTo(37)
    }

    @Test
    fun `buvid3 is auto generated when missing`() {
        val buvid3 = Prefs.buvid3
        assertThat(buvid3).endsWith("infoc")
    }

    @Test
    fun `custom buvid is preserved across reinit`() =
        runBlocking {
            Prefs.buvid = "custom_buvid_value"
            awaitAsyncWrite()

            Prefs.resetForTesting()
            Prefs.init(dataStore)

            assertThat(Prefs.buvid).isEqualTo("custom_buvid_value")
        }

    // ===== init 约束测试 =====

    @Test
    fun `init throws when called twice without reset`() =
        runBlocking {
            try {
                Prefs.init(dataStore)
                assert(false) { "应该抛出 IllegalStateException" }
            } catch (e: IllegalStateException) {
                assertThat(e.message).contains("已经初始化")
            }
        }

    @Test
    fun `clear resets all prefs to defaults`() =
        runBlocking {
            Prefs.isLogin = true
            Prefs.uid = 999L
            Prefs.density = 5f
            awaitAsyncWrite()

            Prefs.clear()
            awaitAsyncWrite()

            assertThat(Prefs.isLogin).isFalse()
            assertThat(Prefs.uid).isEqualTo(0L)
            assertThat(Prefs.density).isEqualTo(2f)
        }

    // ===== flowOf 测试 =====

    @Test
    fun `flowOf returns StateFlow for existing key`() {
        val flow = Prefs.flowOf(PrefKeys.isLogin)
        assertThat(flow).isNotNull()
    }

    @Test
    fun `flowOf returns null for unregistered key`() {
        val unregisteredKey =
            androidx.datastore.preferences.core
                .booleanPreferencesKey("nonexistent_key")
        val flow = Prefs.flowOf(unregisteredKey)
        assertThat(flow).isNull()
    }

    // ===== 枚举安全解析测试 =====

    @Test
    fun `Resolution fromCode returns default for invalid`() {
        assertThat(Resolution.fromCode(99999)).isEqualTo(Resolution.R1080P)
    }

    @Test
    fun `VideoCodec fromCode returns default for invalid`() {
        assertThat(VideoCodec.fromCode(99999)).isEqualTo(VideoCodec.AVC)
    }

    @Test
    fun `Audio fromCode returns default for invalid`() {
        assertThat(Audio.fromCode(99999)).isEqualTo(Audio.A192K)
    }

    @Test
    fun `ActionAfterPlay fromCode returns default for invalid`() {
        assertThat(ActionAfterPlay.fromCode(99999)).isEqualTo(ActionAfterPlay.PlayNext)
    }

    @Test
    fun `PlaySpeed fromCode returns default for invalid`() {
        assertThat(PlaySpeed.fromCode(99999)).isEqualTo(PlaySpeed.X1)
    }

    @Test
    fun `ApiType fromOrdinal returns default for invalid`() {
        assertThat(ApiType.fromOrdinal(99999)).isEqualTo(ApiType.Web)
    }

    @Test
    fun `LeftNaviItem fromOrdinal returns default for invalid`() {
        assertThat(LeftNaviItem.fromOrdinal(99999)).isEqualTo(LeftNaviItem.Home)
    }

    @Test
    fun `PersonalTopNavItem fromOrdinal returns default for invalid`() {
        assertThat(PersonalTopNavItem.fromOrdinal(99999)).isEqualTo(PersonalTopNavItem.Favorite)
    }

    @Test
    fun `ThemeMode fromOrdinal returns default for invalid`() {
        assertThat(ThemeMode.fromOrdinal(99999)).isEqualTo(ThemeMode.FollowSystem)
    }

    @Test
    fun `VideoCodec fromCodecString matches by prefix`() {
        assertThat(VideoCodec.fromCodecString("avc1.640028")).isEqualTo(VideoCodec.AVC)
        assertThat(VideoCodec.fromCodecString("hev1.1.6.L120.B0")).isEqualTo(VideoCodec.HEVC)
    }

    @Test
    fun `VideoCodec fromCodecString returns null for unknown`() {
        assertThat(VideoCodec.fromCodecString("unknown")).isNull()
    }

    @Test
    fun `VideoCodec fromCodecId returns AVC for unknown`() {
        assertThat(VideoCodec.fromCodecId(999)).isEqualTo(VideoCodec.AVC)
    }

    @Test
    fun `PlaySpeed fromSpeed matches correctly`() {
        assertThat(PlaySpeed.fromSpeed(1f)).isEqualTo(PlaySpeed.X1)
        assertThat(PlaySpeed.fromSpeed(2f)).isEqualTo(PlaySpeed.X2)
        assertThat(PlaySpeed.fromSpeed(0.5f)).isEqualTo(PlaySpeed.X0_5)
        assertThat(PlaySpeed.fromSpeed(0.75f)).isEqualTo(PlaySpeed.X0_75)
    }

    @Test
    fun `PlaySpeed fromCode round trips every entry`() {
        // code 是持久化标识：每个档位必须能被自身 code 解析回来，
        // 且 code 不能重复，否则旧配置会串档
        PlaySpeed.entries.forEach { speed ->
            assertThat(PlaySpeed.fromCode(speed.code)).isEqualTo(speed)
        }
        assertThat(PlaySpeed.entries.map { it.code }).containsNoDuplicates()
    }

    @Test
    fun `PlaySpeed fromSpeed returns X1 for invalid`() {
        assertThat(PlaySpeed.fromSpeed(999f)).isEqualTo(PlaySpeed.X1)
    }

    @Test
    fun `HomeTopNavItem fromCode handles invalid`() {
        assertThat(HomeTopNavItem.fromCode(999)).isEqualTo(HomeTopNavItem.Dynamics)
    }

    /** 等待 Prefs 的异步写入（launchPersist 在 IO 协程执行）全部完成，DataStore 确实落盘。 */
    private suspend fun awaitAsyncWrite() {
        Prefs.awaitPendingWrites()
    }

    // ===== 损坏与读写失败 =====
    //
    // init 跑在 Application.onCreate 里：这里抛异常等于每次启动都崩，用户只能清掉应用数据

    @Test
    fun `corrupted preferences file starts from defaults and the next write is kept`() =
        runBlocking {
            // Given: 断电后留下只写了一半的文件
            val file = File(tempDir, "Corrupted.preferences_pb")
            file.writeBytes(byteArrayOf(0x0A, 0x7F, -1, -1, -1))
            Prefs.resetForTesting()

            // When: 启动（不抛异常），用户改了一项设置
            Prefs.init(createPrefsDataStore(file, CoroutineScope(Dispatchers.IO + SupervisorJob())))
            assertThat(Prefs.uid).isEqualTo(0L)
            Prefs.uid = 42L
            awaitAsyncWrite()

            // Then: 新值写进了文件。读文件的副本：同一个文件上同时只能开一个 DataStore
            val copy = File(tempDir, "Reopened.preferences_pb")
            copy.writeBytes(file.readBytes())
            val reopened =
                createPrefsDataStore(copy, CoroutineScope(Dispatchers.IO + SupervisorJob()))
                    .data
                    .first()
            assertThat(reopened[PrefKeys.uid]).isEqualTo(42L)
        }

    @Test
    fun `unreadable preferences start from defaults instead of crashing on startup`() =
        runBlocking {
            // Given: 读盘出错（文件损坏由 createPrefsDataStore 的处理器负责，这里是别的读错误）。
            // 文件得先存在：不存在时 DataStore 直接按空偏好处理，不会去读
            File(tempDir, "Unreadable.preferences_pb").writeBytes(ByteArray(16))
            Prefs.resetForTesting()
            val store = storeWith(FailingSerializer(failRead = true), "Unreadable")

            // When
            Prefs.init(store)

            // Then
            assertThat(Prefs.isLogin).isFalse()
            assertThat(Prefs.uid).isEqualTo(0L)
        }

    @Test
    fun `failed write does not crash the app`() =
        runBlocking {
            // 协程里没人处理的异常最后交给线程的默认未捕获异常处理器，Android 上就是闪退
            val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
            val uncaught = CopyOnWriteArrayList<Throwable>()
            Thread.setDefaultUncaughtExceptionHandler { _, error -> uncaught.add(error) }
            try {
                // Given: 存储写不进去（写满、只读）
                Prefs.resetForTesting()
                Prefs.init(storeWith(FailingSerializer(failRead = false), "DiskFull"))

                // When: 用户切了一项设置
                Prefs.isLogin = true
                awaitAsyncWrite()

                // Then: 没有未捕获异常；界面读到的仍是新值（内存先更新）
                assertThat(uncaught).isEmpty()
                assertThat(Prefs.isLogin).isTrue()
            } finally {
                Thread.setDefaultUncaughtExceptionHandler(previousHandler)
            }
        }

    // ===== 登录凭证落盘加密（CredentialCipher）=====

    @Test
    fun `credential fields are encrypted at rest when a key is available`() =
        runBlocking {
            // Given: 能拿到密钥（生产上是 AndroidKeyStore）
            Prefs.resetForTesting()
            Prefs.credentialCipher = CredentialCipher { persistedKey }
            Prefs.init(dataStore)

            // When
            Prefs.sessData = "secret-sessdata"
            Prefs.accessToken = "secret-token"
            Prefs.isLogin = true
            Prefs.awaitPendingWrites()

            // Then: 盘上是密文，内存里是明文，非凭证字段照旧
            val raw = dataStore.data.first()
            assertThat(raw[PrefKeys.sessData]).startsWith(CredentialCipher.ENCRYPTED_PREFIX)
            assertThat(raw[PrefKeys.sessData]).doesNotContain("secret-sessdata")
            assertThat(raw[PrefKeys.accessToken]).doesNotContain("secret-token")
            assertThat(Prefs.sessData).isEqualTo("secret-sessdata")
            assertThat(Prefs.accessToken).isEqualTo("secret-token")
            assertThat(raw[PrefKeys.isLogin]).isTrue()
        }

    @Test
    fun `credentials survive a restart through the cipher`() =
        runBlocking {
            // Given
            Prefs.resetForTesting()
            Prefs.credentialCipher = CredentialCipher { persistedKey }
            Prefs.init(dataStore)
            Prefs.sessData = "persist-me"
            Prefs.biliJct = "csrf"
            Prefs.refreshToken = "refresh"
            Prefs.awaitPendingWrites()

            // When: 模拟重启
            Prefs.resetForTesting()
            Prefs.credentialCipher = CredentialCipher { persistedKey }
            Prefs.init(dataStore)

            // Then
            assertThat(Prefs.sessData).isEqualTo("persist-me")
            assertThat(Prefs.biliJct).isEqualTo("csrf")
            assertThat(Prefs.refreshToken).isEqualTo("refresh")
        }

    @Test
    fun `legacy plaintext credentials still read and are re-encrypted at rest`() =
        runBlocking {
            // Given: 升级前写下的明文
            dataStore.edit { stored ->
                stored[PrefKeys.sessData] = "legacy"
                stored[PrefKeys.biliJct] = "legacy-csrf"
            }
            Prefs.resetForTesting()
            Prefs.credentialCipher = CredentialCipher { persistedKey }
            Prefs.init(dataStore)

            // When
            Prefs.awaitPendingWrites()

            // Then: 读得到，盘上已变成密文
            assertThat(Prefs.sessData).isEqualTo("legacy")
            assertThat(Prefs.biliJct).isEqualTo("legacy-csrf")
            val raw = dataStore.data.first()
            assertThat(raw[PrefKeys.sessData]).startsWith(CredentialCipher.ENCRYPTED_PREFIX)
            assertThat(raw[PrefKeys.biliJct]).startsWith(CredentialCipher.ENCRYPTED_PREFIX)
            assertThat(raw.asMap().values.none { it == "legacy" || it == "legacy-csrf" }).isTrue()
        }

    @Test
    fun `without a key credentials stay plaintext and still work`() =
        runBlocking {
            // Given: API 21–22 / KeyStore 不可用
            Prefs.resetForTesting()
            Prefs.credentialCipher = CredentialCipher { null }
            Prefs.init(dataStore)

            // When
            Prefs.sessData = "plain"
            Prefs.awaitPendingWrites()

            // Then
            assertThat(dataStore.data.first()[PrefKeys.sessData]).isEqualTo("plain")
            assertThat(Prefs.sessData).isEqualTo("plain")
        }

    @Test
    fun `ciphertext that lost its key reads as empty instead of crashing`() =
        runBlocking {
            // Given: 备份恢复到别的设备 / 密钥被清，密文还在
            dataStore.edit { stored -> stored[PrefKeys.sessData] = CredentialCipher { persistedKey }.encrypt("gone") }
            Prefs.resetForTesting()
            Prefs.credentialCipher = CredentialCipher { null }
            Prefs.init(dataStore)

            // Then: 相当于未登录
            assertThat(Prefs.sessData).isEmpty()
        }

    /** 同一把密钥贯穿「重启」前后：模拟 AndroidKeyStore 里 alias 不变、密钥不变。 */
    private val persistedKey: SecretKey by lazy {
        KeyGenerator
            .getInstance("AES")
            .apply { init(256) }
            .generateKey()
    }

    /** 在临时目录里用指定的序列化器建一份偏好存储。 */
    private fun storeWith(
        serializer: OkioSerializer<Preferences>,
        name: String,
    ): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            storage =
                OkioStorage(FileSystem.SYSTEM, serializer) {
                    File(tempDir, "$name.preferences_pb").absolutePath.toPath()
                },
        )
}

/** 读或写必然失败的偏好文件：模拟磁盘读错误与存储写满。 */
private class FailingSerializer(
    private val failRead: Boolean,
) : OkioSerializer<Preferences> {
    override val defaultValue: Preferences = emptyPreferences()

    override suspend fun readFrom(source: BufferedSource): Preferences {
        if (failRead) throw IOException("disk unreadable")
        return PreferencesSerializer.readFrom(source)
    }

    override suspend fun writeTo(
        t: Preferences,
        sink: BufferedSink,
    ) {
        if (!failRead) throw IOException("disk full")
        PreferencesSerializer.writeTo(t, sink)
    }
}
