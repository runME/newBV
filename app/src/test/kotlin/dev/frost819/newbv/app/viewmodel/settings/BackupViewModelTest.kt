package dev.frost819.newbv.app.viewmodel.settings

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.viewModelScope
import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.data.BlockImportResult
import dev.frost819.newbv.app.data.BlockRepository
import dev.frost819.newbv.app.data.BlockedUser
import dev.frost819.newbv.app.data.danmaku.DanmakuFilterRepository
import dev.frost819.newbv.biliapi.http.BiliHttpApi
import dev.frost819.newbv.biliapi.http.entity.danmaku.DanmakuFilterRule
import dev.frost819.newbv.data.datastore.Prefs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 备份与恢复 ViewModel 的单元测试：导出、导入与结果提示。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BackupViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private val context = mockk<Context>(relaxed = true)

    companion object {
        @JvmStatic
        @BeforeAll
        fun initPrefs() {
            Prefs.resetForTesting()
            val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
            val file = File.createTempFile("test_backup_vm", ".preferences_pb")
            file.deleteOnExit()
            Prefs.init(PreferenceDataStoreFactory.create(scope = scope, produceFile = { file }))
        }

        @JvmStatic
        @AfterAll
        fun cleanup() {
            // Leave Prefs initialized to avoid async write exceptions
        }
    }

    private lateinit var blockRepository: BlockRepository
    private lateinit var danmakuFilterRepository: DanmakuFilterRepository
    private lateinit var viewModel: BackupViewModel

    /** JVM 单测里 `Uri.parse` 不可用（android.jar 是桩），随便 mock 一个。 */
    private val uri = mockk<android.net.Uri>()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        runBlocking { Prefs.clear() }
        mockkObject(BiliHttpApi)
        blockRepository = BlockRepository()
        danmakuFilterRepository = mockk(relaxed = true)
        viewModel = BackupViewModel(blockRepository, danmakuFilterRepository, context)
    }

    @AfterEach
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        unmockkObject(BiliHttpApi)
        Dispatchers.resetMain()
    }

    @Test
    fun `exportBackup writes the file and tells the user where`() =
        runTest(testDispatcher) {
            Prefs.isLogin = true
            coEvery { BiliHttpApi.getDanmakuFilterRules() } returns listOf(DanmakuFilterRule(type = 0, filter = "关键词"))
            blockRepository.block(mid = 42L, name = "UP 甲")
            var written: String? = null
            viewModel.backupFileWriter = { text ->
                written = text
                "/tmp/backup.json"
            }

            viewModel.uiEffect.test {
                viewModel.exportBackup()
                assertThat(viewModel.busy.value).isTrue()
                assertThat(awaitItem()).isEqualTo("已导出备份：/tmp/backup.json")
            }

            assertThat(viewModel.busy.value).isFalse()
            assertThat(written).contains("\"filter\":\"关键词\"")
            assertThat(written).contains("\"mid\":42")
        }

    @Test
    fun `exportBackup carries the settings and no credentials`() =
        runTest(testDispatcher) {
            Prefs.isLogin = true
            Prefs.sessData = "secret-sessdata"
            Prefs.density = 3f
            var written: String? = null
            viewModel.backupFileWriter = { text ->
                written = text
                "path"
            }

            viewModel.uiEffect.test {
                viewModel.exportBackup()
                awaitItem()
            }

            assertThat(written).contains("\"settings\":{")
            assertThat(written).contains("\"density\":3.0")
            assertThat(written).doesNotContain("secret-")
        }

    @Test
    fun `exportBackup without login skips the cloud rules`() =
        runTest(testDispatcher) {
            Prefs.isLogin = false
            var written: String? = null
            viewModel.backupFileWriter = { text ->
                written = text
                "path"
            }

            viewModel.uiEffect.test {
                viewModel.exportBackup()
                awaitItem()
            }

            coVerify(exactly = 0) { BiliHttpApi.getDanmakuFilterRules() }
            assertThat(written).contains("\"danmakuRules\":[]")
        }

    @Test
    fun `exportBackup when the cloud rules cannot be fetched still writes the file`() =
        runTest(testDispatcher) {
            Prefs.isLogin = true
            coEvery { BiliHttpApi.getDanmakuFilterRules() } throws IllegalStateException("offline")
            var written: String? = null
            viewModel.backupFileWriter = { text ->
                written = text
                "path"
            }

            viewModel.uiEffect.test {
                viewModel.exportBackup()
                assertThat(awaitItem()).isEqualTo("已导出备份：path")
            }

            assertThat(written).isNotNull()
            assertThat(viewModel.busy.value).isFalse()
        }

    @Test
    fun `exportBackup reports a write failure`() =
        runTest(testDispatcher) {
            viewModel.backupFileWriter = { throw java.io.IOException("disk full") }

            viewModel.uiEffect.test {
                viewModel.exportBackup()
                assertThat(awaitItem()).contains("导出失败")
            }
            assertThat(viewModel.busy.value).isFalse()
        }

    @Test
    fun `a second tap while an export is running is ignored`() =
        runTest(testDispatcher) {
            val release = CountDownLatch(1)
            var writes = 0
            viewModel.backupFileWriter = { text ->
                writes += 1
                release.await(5, TimeUnit.SECONDS)
                "path"
            }

            viewModel.uiEffect.test {
                viewModel.exportBackup()
                // 第一回还卡在写文件上，这时候再按一次不该再写一遍
                assertThat(viewModel.busy.value).isTrue()
                viewModel.exportBackup()
                release.countDown()

                assertThat(awaitItem()).isEqualTo("已导出备份：path")
                expectNoEvents()
            }
            assertThat(writes).isEqualTo(1)
            assertThat(viewModel.busy.value).isFalse()
        }

    @Test
    fun `importBackup applies settings adds rules refreshes the cache and summarises`() =
        runTest(testDispatcher) {
            Prefs.isLogin = true
            viewModel.backupReader =
                { _ ->
                    """{"version":1,"settings":{"density":1.5,"skip_intro":false},"danmakuRules":""" +
                        """[{"type":0,"filter":"新词"}],"blockedUsers":[{"mid":9,"name":"乙"}]}"""
                }
            coEvery { BiliHttpApi.getDanmakuFilterRules() } returns emptyList()
            coEvery { BiliHttpApi.addDanmakuFilterRule(type = 0, filter = "新词", csrf = any()) } returns (true to "0")

            viewModel.uiEffect.test {
                viewModel.importBackup(uri)
                assertThat(awaitItem()).isEqualTo("设置导入 2 项；黑名单新增 1 个；弹幕规则导入 1 条")
            }

            assertThat(Prefs.density).isEqualTo(1.5f)
            assertThat(Prefs.skipIntro).isFalse()
            verify(exactly = 1) { danmakuFilterRepository.prefetch() }
            assertThat(blockRepository.blockedUsers.value).containsExactly(BlockedUser(9L, "乙"))
            assertThat(viewModel.busy.value).isFalse()
        }

    @Test
    fun `importBackup of a backup made before settings were included says so`() =
        runTest(testDispatcher) {
            Prefs.isLogin = false
            viewModel.backupReader = { _ -> """{"version":1,"danmakuRules":[],"blockedUsers":[]}""" }

            viewModel.uiEffect.test {
                viewModel.importBackup(uri)
                assertThat(awaitItem()).isEqualTo("没有新的内容")
            }

            verify(exactly = 0) { danmakuFilterRepository.prefetch() }
        }

    @Test
    fun `importBackup with a broken file reports the format problem`() =
        runTest(testDispatcher) {
            viewModel.backupReader = { _ -> "garbage" }

            viewModel.uiEffect.test {
                viewModel.importBackup(uri)
                assertThat(awaitItem()).isEqualTo("导入失败：not a newBV backup")
            }
            assertThat(viewModel.busy.value).isFalse()
            verify(exactly = 0) { danmakuFilterRepository.prefetch() }
        }

    @Test
    fun `importBackup with an unreadable file reports it`() =
        runTest(testDispatcher) {
            viewModel.backupReader = { _ -> throw FileNotFoundException("打不开") }

            viewModel.uiEffect.test {
                viewModel.importBackup(uri)
                assertThat(awaitItem()).isEqualTo("导入失败：打不开")
            }
            assertThat(viewModel.busy.value).isFalse()
        }

    @Test
    fun `describe covers every outcome`() {
        assertThat(
            viewModel.describe(BlockImportResult(0, 0, 0, 0, danmakuSkippedForLogin = true)),
        ).isEqualTo("弹幕规则需要登录后才能导入")
        assertThat(viewModel.describe(BlockImportResult(5, 2, 3, 1, false)))
            .isEqualTo("设置导入 5 项；黑名单新增 2 个；弹幕规则导入 3 条，1 条失败")
        assertThat(viewModel.describe(BlockImportResult(0, 0, 2, 0, false))).isEqualTo("弹幕规则导入 2 条")
        assertThat(viewModel.describe(BlockImportResult(0, 0, 0, 5, false))).isEqualTo("弹幕规则全部导入失败（5 条）")
        assertThat(viewModel.describe(BlockImportResult(3, 0, 0, 0, false))).isEqualTo("设置导入 3 项")
        assertThat(viewModel.describe(BlockImportResult(0, 2, 0, 0, false))).isEqualTo("黑名单新增 2 个")
        assertThat(
            viewModel.describe(BlockImportResult(3, 1, 0, 0, true)),
        ).isEqualTo("设置导入 3 项；黑名单新增 1 个；弹幕规则需要登录后才能导入")
        assertThat(viewModel.describe(BlockImportResult(0, 0, 0, 0, false))).isEqualTo("没有新的内容")
    }
}
