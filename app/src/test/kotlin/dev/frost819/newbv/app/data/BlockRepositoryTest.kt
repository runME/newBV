package dev.frost819.newbv.app.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.biliapi.http.BiliHttpApi
import dev.frost819.newbv.biliapi.http.entity.danmaku.DanmakuFilterRule
import dev.frost819.newbv.data.datastore.Prefs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.io.File

/**
 * 黑名单与屏蔽备份的单元测试：增删、过滤、备份文件的编解码与导入。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BlockRepositoryTest {
    companion object {
        @JvmStatic
        @BeforeAll
        fun initPrefs() {
            Prefs.resetForTesting()
            val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
            val file = File.createTempFile("test_block_repo", ".preferences_pb")
            file.deleteOnExit()
            Prefs.init(PreferenceDataStoreFactory.create(scope = scope, produceFile = { file }))
        }

        @JvmStatic
        @AfterAll
        fun cleanup() {
            // 与其它测试一样不关 DataStore：关了之后后台写入会抛异常
        }
    }

    private lateinit var repository: BlockRepository

    private val rules =
        listOf(
            DanmakuFilterRule(id = 1, type = 0, filter = "关键词"),
            DanmakuFilterRule(id = 2, type = 1, filter = "^foo"),
            DanmakuFilterRule(id = 3, type = 2, filter = "5254a244"),
        )

    @BeforeEach
    fun setUp() {
        runBlocking { Prefs.clear() }
        mockkObject(BiliHttpApi)
        repository = BlockRepository()
    }

    @AfterEach
    fun tearDown() {
        unmockkObject(BiliHttpApi)
    }

    @Test
    fun `block unblock and isBlocked`() {
        assertThat(repository.isBlocked(42L)).isFalse()
        assertThat(repository.isBlocked(null)).isFalse()

        repository.block(mid = 42L, name = "UP 甲")

        assertThat(repository.isBlocked(42L)).isTrue()
        assertThat(repository.blockedUsers.value).containsExactly(BlockedUser(42L, "UP 甲"))

        repository.unblock(42L)
        repository.unblock(7L)

        assertThat(repository.isBlocked(42L)).isFalse()
        assertThat(repository.blockedUsers.value).isEmpty()
    }

    @Test
    fun `blocking an already blocked user only renames and invalid mids are ignored`() {
        repository.block(mid = 42L, name = "旧名")
        repository.block(mid = 42L, name = "新名")
        repository.block(mid = 0L, name = "无效")

        assertThat(repository.blockedUsers.value).containsExactly(BlockedUser(42L, "新名"))
    }

    @Test
    fun `blocked users survive a restart`() {
        repository.block(mid = 42L, name = "UP 甲")
        repository.block(mid = 7L, name = "UP 乙")

        val reloaded = BlockRepository()

        assertThat(
            reloaded.blockedUsers.value,
        ).containsExactly(BlockedUser(7L, "UP 乙"), BlockedUser(42L, "UP 甲")).inOrder()
        assertThat(reloaded.isBlocked(42L)).isTrue()
    }

    @Test
    fun `a corrupted pref is treated as an empty list`() {
        Prefs.blockedUsers = "{not json"

        assertThat(BlockRepository().blockedUsers.value).isEmpty()
    }

    @Test
    fun `filterUnblocked drops blocked authors and keeps unknown ones`() {
        repository.block(mid = 2L, name = "UP 乙")

        val items = listOf(1L to "甲", 2L to "乙", null to "未知", 3L to "丙")

        assertThat(
            repository.filterUnblocked(items) { it.first },
        ).containsExactly(1L to "甲", null to "未知", 3L to "丙").inOrder()
    }

    @Test
    fun `backup round trips rules and users`() {
        repository.block(mid = 42L, name = "UP 甲")
        repository.now = { 1_700_000_000_000L }

        val text = repository.encodeBackup(rules)
        val backup = repository.decodeBackup(text)

        assertThat(text).contains("\"version\":1")
        assertThat(backup.exportedAt).isEqualTo(1_700_000_000_000L)
        assertThat(backup.danmakuRules).isEqualTo(rules)
        assertThat(backup.blockedUsers).containsExactly(BlockedUser(42L, "UP 甲"))
    }

    @Test
    fun `decodeBackup rejects foreign files and unknown versions`() {
        val foreign = runCatching { repository.decodeBackup("""{"hello":"world"}""") }.exceptionOrNull()
        val garbage = runCatching { repository.decodeBackup("not json") }.exceptionOrNull()
        val future = runCatching { repository.decodeBackup("""{"version":99}""") }.exceptionOrNull()

        assertThat(foreign).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(garbage).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(future).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `import merges the blacklist and adds only missing rules`() =
        runTest {
            repository.ruleAddDelay = {}
            Prefs.isLogin = true
            repository.block(mid = 1L, name = "本机已有")
            coEvery { BiliHttpApi.addDanmakuFilterRule(type = 1, filter = "^foo", csrf = any()) } returns (true to "0")
            coEvery { BiliHttpApi.addDanmakuFilterRule(type = 2, filter = "5254a244", csrf = any()) } returns
                (false to "重复的规则")

            val result =
                repository.importBackup(
                    backup =
                        BlockBackup(
                            version = 1,
                            danmakuRules = rules,
                            blockedUsers = listOf(BlockedUser(1L, "备份里的名字"), BlockedUser(9L, "新拉黑")),
                        ),
                    currentRules = listOf(DanmakuFilterRule(type = 0, filter = "关键词")),
                )

            // 关键词已存在不加；正则成功；用户规则被拒
            assertThat(
                result,
            ).isEqualTo(
                BlockImportResult(
                    settingsApplied = 0,
                    blockedUsersAdded = 1,
                    danmakuRulesAdded = 1,
                    danmakuRulesFailed = 1,
                    danmakuSkippedForLogin = false,
                ),
            )
            coVerify(exactly = 0) { BiliHttpApi.addDanmakuFilterRule(type = 0, filter = "关键词", csrf = any()) }
            coVerify(exactly = 2) { BiliHttpApi.addDanmakuFilterRule(any(), any(), any()) }
            assertThat(
                repository.blockedUsers.value,
            ).containsExactly(BlockedUser(1L, "本机已有"), BlockedUser(9L, "新拉黑")).inOrder()
        }

    @Test
    fun `import without login only merges the blacklist`() =
        runTest {
            Prefs.isLogin = false

            val result =
                repository.importBackup(
                    backup =
                        BlockBackup(
                            version = 1,
                            danmakuRules = rules,
                            blockedUsers = listOf(BlockedUser(9L, "新拉黑")),
                        ),
                    currentRules = emptyList(),
                )

            assertThat(result.danmakuSkippedForLogin).isTrue()
            assertThat(result.blockedUsersAdded).isEqualTo(1)
            coVerify(exactly = 0) { BiliHttpApi.addDanmakuFilterRule(any(), any(), any()) }
        }

    @Test
    fun `import counts a throwing request as a failure and carries on`() =
        runTest {
            repository.ruleAddDelay = {}
            Prefs.isLogin = true
            coEvery { BiliHttpApi.addDanmakuFilterRule(type = 0, filter = "关键词", csrf = any()) } throws
                RuntimeException("network")
            coEvery { BiliHttpApi.addDanmakuFilterRule(type = 1, filter = any(), csrf = any()) } returns (true to "0")

            val result =
                repository.importBackup(
                    backup =
                        BlockBackup(
                            version = 1,
                            danmakuRules = rules.take(2),
                        ),
                    currentRules = emptyList(),
                )

            assertThat(result.danmakuRulesAdded).isEqualTo(1)
            assertThat(result.danmakuRulesFailed).isEqualTo(1)
        }

    @Test
    fun `backup carries the settings and keeps credentials out`() {
        Prefs.density = 3f
        Prefs.skipIntro = false
        Prefs.isLogin = true
        Prefs.sessData = "secret-sessdata"
        Prefs.biliJct = "secret-csrf"

        val text = repository.encodeBackup(rules)
        val backup = repository.decodeBackup(text)

        assertThat(backup.settings["density"]).isEqualTo(JsonPrimitive(3f))
        assertThat(backup.settings["skip_intro"]).isEqualTo(JsonPrimitive(false))
        assertThat(text).doesNotContain("secret-")
        assertThat(backup.settings.keys).containsNoneOf("il", "sd", "bj", "uid")
    }

    @Test
    fun `import applies the settings and only the ones it knows`() =
        runTest {
            Prefs.isLogin = false

            val result =
                repository.importBackup(
                    backup =
                        BlockBackup(
                            version = 1,
                            settings =
                                mapOf(
                                    "density" to JsonPrimitive(1.5f),
                                    // 类型对不上的、只留在本机的，都不认
                                    "theme_mode" to JsonPrimitive("深色"),
                                    "il" to JsonPrimitive(true),
                                    "sd" to JsonPrimitive("stolen"),
                                ),
                        ),
                    currentRules = emptyList(),
                )

            assertThat(result.settingsApplied).isEqualTo(1)
            assertThat(Prefs.density).isEqualTo(1.5f)
            assertThat(Prefs.isLogin).isFalse()
            assertThat(Prefs.sessData).isEmpty()
        }

    @Test
    fun `backups from before settings were included still import`() =
        runTest {
            val backup =
                repository.decodeBackup(
                    """{"version":1,"danmakuRules":[],"blockedUsers":[{"mid":9,"name":"乙"}]}""",
                )

            val result = repository.importBackup(backup, currentRules = emptyList())

            assertThat(backup.settings).isEmpty()
            assertThat(result.settingsApplied).isEqualTo(0)
            assertThat(result.blockedUsersAdded).isEqualTo(1)
        }
}
