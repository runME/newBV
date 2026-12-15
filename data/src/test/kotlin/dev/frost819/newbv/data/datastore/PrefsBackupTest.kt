package dev.frost819.newbv.data.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.File

/**
 * [Prefs.exportSettings] / [Prefs.importSettings] 的单元测试。
 *
 * 用临时文件创建真实 DataStore：验证导出里没有账号与本机身份、导入后内存和磁盘都对得上，
 * 以及文件里有不认识的键、类型不对的值时只跳过那一项。
 */
class PrefsBackupTest {
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var tempDir: File

    private val json = Json { encodeDefaults = true }

    @BeforeEach
    fun setUp() {
        tempDir =
            kotlin.io.path
                .createTempDirectory(prefix = "prefs_backup_test")
                .toFile()
        dataStore = newStore("Test")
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

    /** PrefKeys 里声明的全部键名；新加的键不用登记，这里自动看得到。 */
    private val declaredKeyNames: Set<String>
        get() =
            PrefKeys::class.java.declaredFields
                .filter { Preferences.Key::class.java.isAssignableFrom(it.type) }
                .map { field ->
                    field.isAccessible = true
                    (field.get(null) as Preferences.Key<*>).name
                }.toSet()

    /** 在临时目录里建一份新的偏好存储，相当于另一台设备。 */
    private fun newStore(name: String): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
            produceFile = { File(tempDir, "$name.preferences_pb") },
        )

    @Test
    fun `every preference key is either backed up or declared local only`() {
        val exported = Prefs.exportSettings().keys
        val localOnly = Prefs.localOnlyKeyNames()

        // 两边不相交
        assertThat(exported).containsNoneIn(localOnly)
        // 加在一起正好是 PrefKeys 里声明的全部键
        assertThat(declaredKeyNames).isNotEmpty()
        assertThat(exported + localOnly).containsExactlyElementsIn(declaredKeyNames)
    }

    @Test
    fun `export leaves out credentials, account and device identity`() {
        Prefs.isLogin = true
        Prefs.uid = 123L
        Prefs.uidCkMd5 = "secret-ucm"
        Prefs.sessData = "secret-sessdata"
        Prefs.biliJct = "secret-csrf"
        Prefs.accessToken = "secret-access"
        Prefs.refreshToken = "secret-refresh"
        Prefs.deviceCookies = "secret-cookies"
        Prefs.buvid = "device-buvid"
        Prefs.buvid3 = "device-buvid3"
        Prefs.castDeviceUuid = "device-uuid"
        Prefs.blockedUsers = """[{"mid":1,"name":"甲"}]"""

        val exported = Prefs.exportSettings()

        // 整份内容里都不该出现，不只是看键名
        val text = json.encodeToString(exported)
        assertThat(text).doesNotContain("secret-")
        assertThat(text).doesNotContain("device-")
        assertThat(text).doesNotContain("甲")
        assertThat(exported.keys)
            .containsNoneOf(
                "il",
                "uid",
                "sid",
                "sd",
                "bj",
                "ucm",
                "ted",
                "access_token",
                "refresh_token",
                "device_cookies",
                "random_buvid",
                "random_buvid3",
                "buvid3_from_spi",
                "cast_device_uuid",
                "blocked_users",
            )
        // 其余设置都在
        assertThat(exported.keys).containsAtLeast("dq", "density", "api_type", "im", "cast_receiver_enabled")
    }

    @Test
    fun `export holds the persisted values in a stable key order`() {
        Prefs.apiType = ApiType.App
        Prefs.density = 1.5f
        Prefs.themeMode = ThemeMode.Light
        Prefs.skipIntro = false
        Prefs.playerCustomShortcuts = "menu"

        val exported = Prefs.exportSettings()

        assertThat(exported.keys.toList()).isInOrder()
        assertThat(exported["api_type"]).isEqualTo(JsonPrimitive(ApiType.App.ordinal))
        assertThat(exported["density"]).isEqualTo(JsonPrimitive(1.5f))
        assertThat(exported["theme_mode"]).isEqualTo(JsonPrimitive(ThemeMode.Light.ordinal))
        assertThat(exported["skip_intro"]).isEqualTo(JsonPrimitive(false))
        assertThat(exported["player_custom_shortcuts"]).isEqualTo(JsonPrimitive("menu"))
        // 同一份设置每次导出都一样，文件之间可以直接对比
        assertThat(Prefs.exportSettings()).isEqualTo(exported)
    }

    @Test
    fun `import overwrites memory and disk and survives a restart`() =
        runBlocking {
            val settings =
                mapOf(
                    "api_type" to JsonPrimitive(ApiType.App.ordinal),
                    "density" to JsonPrimitive(3f),
                    "theme_mode" to JsonPrimitive(ThemeMode.Light.ordinal),
                    "skip_intro" to JsonPrimitive(false),
                    "player_custom_shortcuts" to JsonPrimitive("menu,subtitle"),
                    "cache_threshold" to JsonPrimitive(2048L),
                    "dsfs" to JsonPrimitive(48),
                )

            val applied = Prefs.importSettings(settings)

            assertThat(applied).isEqualTo(settings.size)
            assertThat(Prefs.apiType).isEqualTo(ApiType.App)
            assertThat(Prefs.density).isEqualTo(3f)
            assertThat(Prefs.densityFlow.value).isEqualTo(3f)
            assertThat(Prefs.themeMode).isEqualTo(ThemeMode.Light)
            assertThat(Prefs.themeModeFlow.value).isEqualTo(ThemeMode.Light)
            assertThat(Prefs.skipIntro).isFalse()
            assertThat(Prefs.playerCustomShortcuts).isEqualTo("menu,subtitle")
            Prefs.awaitPendingWrites()
            val stored = dataStore.data.first()
            assertThat(stored[PrefKeys.density]).isEqualTo(3f)
            assertThat(stored[PrefKeys.themeMode]).isEqualTo(ThemeMode.Light.ordinal)
            assertThat(stored[PrefKeys.playerCustomShortcuts]).isEqualTo("menu,subtitle")

            // 模拟应用重启
            Prefs.resetForTesting()
            Prefs.init(dataStore)

            assertThat(Prefs.density).isEqualTo(3f)
            assertThat(Prefs.themeMode).isEqualTo(ThemeMode.Light)
        }

    @Test
    fun `what one device exports restores on another`() =
        runBlocking {
            Prefs.isLogin = true
            Prefs.uid = 42L
            Prefs.density = 3.5f
            Prefs.themeMode = ThemeMode.Light
            Prefs.skipIntro = false
            Prefs.playerCustomShortcuts = "menu"
            Prefs.cacheAutoClean = false
            val exported = Prefs.exportSettings()
            // 备份文件是 JSON 文本，中间走一遍序列化
            val file = json.encodeToString(exported)

            // 另一台设备：全新的 DataStore
            Prefs.resetForTesting()
            val other = newStore("Other")
            Prefs.init(other)
            assertThat(
                Prefs.importSettings(json.decodeFromString<Map<String, JsonElement>>(file)),
            ).isEqualTo(exported.size)

            // 两台设备的设置完全一致，账号不跟着走
            assertThat(Prefs.exportSettings()).isEqualTo(exported)
            assertThat(Prefs.isLogin).isFalse()
            assertThat(Prefs.uid).isEqualTo(0L)
            Prefs.awaitPendingWrites()
            assertThat(other.data.first()[PrefKeys.cacheAutoClean]).isEqualTo(false)
        }

    @Test
    fun `import skips keys it does not know and values of the wrong type`() =
        runBlocking {
            Prefs.density = 1.5f

            val applied =
                Prefs.importSettings(
                    mapOf(
                        // 本机没有的键：旧版本留下的、或更新的版本才有的
                        "not_a_pref" to JsonPrimitive(1),
                        "api_type" to JsonPrimitive("Web"),
                        "density" to JsonPrimitive("big"),
                        "player_custom_shortcuts" to JsonPrimitive(7),
                        "skip_intro" to JsonPrimitive(1),
                        "theme_mode" to JsonPrimitive(ThemeMode.Light.ordinal),
                    ),
                )

            assertThat(applied).isEqualTo(1)
            assertThat(Prefs.apiType).isEqualTo(ApiType.Web)
            assertThat(Prefs.density).isEqualTo(1.5f)
            assertThat(Prefs.playerCustomShortcuts).isEmpty()
            assertThat(Prefs.skipIntro).isTrue()
            assertThat(Prefs.themeMode).isEqualTo(ThemeMode.Light)
            Prefs.awaitPendingWrites()
            // 被跳过的那些没有写进磁盘
            val stored = dataStore.data.first()
            assertThat(stored.contains(PrefKeys.apiType)).isFalse()
            assertThat(stored.contains(PrefKeys.playerCustomShortcuts)).isFalse()
        }

    @Test
    fun `import refuses floats that are not finite`() =
        runBlocking {
            Prefs.defaultDanmakuScale = 2f

            val applied =
                Prefs.importSettings(
                    mapOf(
                        "dds2" to JsonPrimitive("NaN"),
                        "dda" to JsonPrimitive("Infinity"),
                    ),
                )

            assertThat(applied).isEqualTo(0)
            assertThat(Prefs.defaultDanmakuScale).isEqualTo(2f)
            assertThat(Prefs.defaultDanmakuArea).isEqualTo(0.5f)
        }

    @Test
    fun `import never touches credentials, account or device identity`() =
        runBlocking {
            Prefs.uid = 1L
            Prefs.isLogin = false

            // 手改过的备份：把账号和本机身份的键塞了进来
            val applied =
                Prefs.importSettings(
                    mapOf(
                        "il" to JsonPrimitive(true),
                        "uid" to JsonPrimitive(999L),
                        "sd" to JsonPrimitive("stolen"),
                        "bj" to JsonPrimitive("stolen"),
                        "access_token" to JsonPrimitive("stolen"),
                        "refresh_token" to JsonPrimitive("stolen"),
                        "random_buvid" to JsonPrimitive("other-device"),
                        "device_cookies" to JsonPrimitive("other-device"),
                        "cast_device_uuid" to JsonPrimitive("other-device"),
                        "blocked_users" to JsonPrimitive("""[{"mid":2,"name":"乙"}]"""),
                    ),
                )

            assertThat(applied).isEqualTo(0)
            assertThat(Prefs.isLogin).isFalse()
            assertThat(Prefs.uid).isEqualTo(1L)
            assertThat(Prefs.sessData).isEmpty()
            assertThat(Prefs.biliJct).isEmpty()
            assertThat(Prefs.accessToken).isEmpty()
            assertThat(Prefs.refreshToken).isEmpty()
            assertThat(Prefs.deviceCookies).isEmpty()
            assertThat(Prefs.buvid).isNotEqualTo("other-device")
            assertThat(Prefs.castDeviceUuid).isEmpty()
            assertThat(Prefs.blockedUsers).isEmpty()
            Prefs.awaitPendingWrites()
            val stored = dataStore.data.first()
            assertThat(stored[PrefKeys.uid]).isEqualTo(1L)
            assertThat(stored.contains(PrefKeys.sessData)).isFalse()
        }

    @Test
    fun `import pulls density back into the range the settings page allows`() =
        runBlocking {
            assertThat(Prefs.importSettings(mapOf("density" to JsonPrimitive(50f)))).isEqualTo(1)
            assertThat(Prefs.density).isEqualTo(5f)

            assertThat(Prefs.importSettings(mapOf("density" to JsonPrimitive(0.01f)))).isEqualTo(1)
            assertThat(Prefs.density).isEqualTo(0.5f)

            assertThat(Prefs.importSettings(mapOf("density" to JsonPrimitive(1.25f)))).isEqualTo(1)
            assertThat(Prefs.density).isEqualTo(1.25f)
            Prefs.awaitPendingWrites()
            assertThat(dataStore.data.first()[PrefKeys.density]).isEqualTo(1.25f)
        }

    @Test
    fun `import before init throws`() {
        Prefs.resetForTesting()

        val error = assertThrows<IllegalStateException> { Prefs.importSettings(emptyMap()) }

        assertThat(error.message).contains("未初始化")
    }

    @Test
    fun `importing an empty or older backup changes nothing`() {
        assertThat(Prefs.importSettings(emptyMap())).isEqualTo(0)

        // 旧版本的备份没有设置这一项
        assertThat(Prefs.importSettings(json.decodeFromString<Map<String, JsonElement>>("{}"))).isEqualTo(0)
        assertThat(Prefs.density).isEqualTo(2f)
    }
}
