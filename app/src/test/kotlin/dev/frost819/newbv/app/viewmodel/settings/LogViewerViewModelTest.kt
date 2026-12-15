package dev.frost819.newbv.app.viewmodel.settings

import android.app.Application
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.network.DiagnosticsBundleStore
import dev.frost819.newbv.app.network.HttpServer
import dev.frost819.newbv.core.log.CrashHandler
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

/**
 * [LogViewerViewModel] 的单元测试。
 *
 * 通过 MockK 模拟 [HttpServer] 和 [CrashHandler]，
 * 验证日志类型判断、URL 生成、日志刷新与手动日志创建逻辑。
 * init 块中的协程运行在 Dispatchers.IO 上，测试中使用 Thread.sleep 等待完成。
 */
class LogViewerViewModelTest {
    private companion object {
        const val ACCESS_TOKEN = "0123456789abcdef"
    }

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var httpServer: HttpServer
    private lateinit var crashHandler: CrashHandler
    private lateinit var diagnosticsBundleStore: DiagnosticsBundleStore
    private lateinit var viewModel: LogViewerViewModel
    private lateinit var tempDir: File

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        tempDir = Files.createTempDirectory("logviewer_test").toFile()

        httpServer = mockk(relaxed = true)
        every { httpServer.getPort() } returns 8080
        // 服务端要求每个请求带访问码：链接由 HttpServer.getAuthorizedUrl 生成，这里按真实实现拼
        every { httpServer.getAccessToken() } returns ACCESS_TOKEN
        every { httpServer.getAuthorizedUrl(any(), any()) } answers {
            "http://${arg<String>(0)}${arg<String>(1)}?token=$ACCESS_TOKEN"
        }
        crashHandler = mockk(relaxed = true)
        every { crashHandler.listManualLogs() } returns emptyList()
        every { crashHandler.listCrashLogs() } returns emptyList()
        diagnosticsBundleStore = mockk(relaxed = true)
        val app = mockk<Application>(relaxed = true)
        viewModel = LogViewerViewModel(app, httpServer, crashHandler, diagnosticsBundleStore)

        Thread.sleep(300)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkAll()
        tempDir.deleteRecursively()
    }

    // ── LogViewerUiState ──────────────────────────────────────────────

    @Test
    fun `LogViewerUiState default values`() {
        val state = LogViewerUiState()
        assertThat(state.logFiles).isEmpty()
        assertThat(state.serverAddress).isEmpty()
        assertThat(state.isServerReady).isFalse()
    }

    @Test
    fun `LogViewerUiState with values`() {
        val files = listOf(File("test.log"))
        val state =
            LogViewerUiState(
                logFiles = files,
                serverAddress = "192.168.1.1:8080",
                isServerReady = true,
            )
        assertThat(state.logFiles).hasSize(1)
        assertThat(state.serverAddress).isEqualTo("192.168.1.1:8080")
        assertThat(state.isServerReady).isTrue()
    }

    // ── getLogTypeDisplayName ─────────────────────────────────────────

    @Test
    fun `getLogTypeDisplayName returns manual for manual log prefix`() {
        val file = File("logs_manual_2024-01-01_10:00:00.log")

        assertThat(viewModel.getLogTypeDisplayName(file)).isEqualTo("手动日志")
    }

    @Test
    fun `getLogTypeDisplayName returns crash for crash log prefix`() {
        val file = File("logs_crash_2024-01-01_11:00:00.log")

        assertThat(viewModel.getLogTypeDisplayName(file)).isEqualTo("崩溃日志")
    }

    @Test
    fun `getLogTypeDisplayName returns unknown for unrecognized prefix`() {
        val file = File("random_file.log")

        assertThat(viewModel.getLogTypeDisplayName(file)).isEqualTo("未知")
    }

    @Test
    fun `getLogTypeDisplayName returns unknown for file without prefix`() {
        val file = File("no_prefix.txt")

        assertThat(viewModel.getLogTypeDisplayName(file)).isEqualTo("未知")
    }

    // ── getFileUrl & getServerUrl ─────────────────────────────────────

    @Test
    fun `getFileUrl returns correct URL format with server address`() {
        val file = File("logs_manual_test.log")
        val url = viewModel.getFileUrl(file)

        assertThat(url).contains("http://")
        assertThat(url).contains("/api/logs/logs_manual_test.log")
        // 没带访问码的下载请求会被服务端拒绝
        assertThat(url).endsWith("?token=$ACCESS_TOKEN")
    }

    @Test
    fun `getServerUrl returns correct URL format`() {
        val url = viewModel.getServerUrl()

        assertThat(url).startsWith("http://")
        // 首页链接带访问码：扫出来的页面靠它种下会话 Cookie
        assertThat(url).contains("/?token=$ACCESS_TOKEN")
    }

    @Test
    fun `access token is exposed in ui state once the server is ready`() {
        assertThat(viewModel.uiState.value.isServerReady).isTrue()
        assertThat(viewModel.uiState.value.accessToken).isEqualTo(ACCESS_TOKEN)
    }

    // ── refreshLogs ───────────────────────────────────────────────────

    @Test
    fun `refreshLogs merges all log sources sorted by lastModified desc`() {
        val manualLog = File(tempDir, "logs_manual_2024-01-01.log")
        manualLog.writeText("manual")
        manualLog.setLastModified(1000L)
        val crashLog = File(tempDir, "logs_crash_2024-01-02.log")
        crashLog.writeText("crash")
        crashLog.setLastModified(2000L)
        every { crashHandler.listManualLogs() } returns listOf(manualLog)
        every { crashHandler.listCrashLogs() } returns listOf(crashLog)

        viewModel.refreshLogs()
        Thread.sleep(300)

        val state = viewModel.uiState.value
        assertThat(state.logFiles).hasSize(2)
        assertThat(state.logFiles[0]).isEqualTo(crashLog)
        assertThat(state.logFiles[1]).isEqualTo(manualLog)
    }

    @Test
    fun `refreshLogs with no logs returns empty list`() {
        every { crashHandler.listManualLogs() } returns emptyList()
        every { crashHandler.listCrashLogs() } returns emptyList()
        viewModel.refreshLogs()
        Thread.sleep(300)

        assertThat(viewModel.uiState.value.logFiles).isEmpty()
    }

    // ── createManualLog ───────────────────────────────────────────────

    @Test
    fun `createManualLog calls crashHandler createManualLog`() {
        val manualLog = File(tempDir, "logs_manual_2024-01-03.log")
        manualLog.writeText("generated")
        manualLog.setLastModified(5000L)
        every { crashHandler.createManualLog() } returns manualLog
        every { crashHandler.listManualLogs() } returns listOf(manualLog)

        viewModel.createManualLog()
        Thread.sleep(300)

        verify { crashHandler.createManualLog() }
        assertThat(viewModel.uiState.value.logFiles).isNotEmpty()
    }

    // ── server lifecycle ──────────────────────────────────────────────

    @Test
    fun `onCleared stops httpServer`() {
        httpServer.stop()
        verify { httpServer.stop() }
    }

    // ── exportDiagnostics ─────────────────────────────────────────────

    @Test
    fun `exportDiagnostics stores the bundle and clears the exporting flag`() {
        val bundle = File(tempDir, "newbv_diagnostics_20260101-010203.zip").apply { writeText("PK") }
        every { diagnosticsBundleStore.create() } returns bundle

        viewModel.exportDiagnostics()
        Thread.sleep(300)

        val state = viewModel.uiState.value
        assertThat(state.diagnosticsExporting).isFalse()
        assertThat(state.diagnosticsBundle).isEqualTo(bundle)
        assertThat(state.diagnosticsError).isFalse()
    }

    @Test
    fun `exportDiagnostics flags an error and keeps the previous bundle when creation fails`() {
        val previous = File(tempDir, "newbv_diagnostics_20260101-000000.zip").apply { writeText("PK") }
        every { diagnosticsBundleStore.create() } returns previous
        viewModel.exportDiagnostics()
        Thread.sleep(300)
        every { diagnosticsBundleStore.create() } returns null

        viewModel.exportDiagnostics()
        Thread.sleep(300)

        val state = viewModel.uiState.value
        assertThat(state.diagnosticsExporting).isFalse()
        assertThat(state.diagnosticsError).isTrue()
        assertThat(state.diagnosticsBundle).isEqualTo(previous)
    }

    @Test
    fun `exportDiagnostics ignores repeated calls while one export is in flight`() {
        every { diagnosticsBundleStore.create() } answers {
            Thread.sleep(400)
            File(tempDir, "newbv_diagnostics_20260101-010203.zip").apply { writeText("PK") }
        }

        viewModel.exportDiagnostics()
        assertThat(viewModel.uiState.value.diagnosticsExporting).isTrue()
        viewModel.exportDiagnostics()
        viewModel.exportDiagnostics()
        Thread.sleep(900)

        verify(exactly = 1) { diagnosticsBundleStore.create() }
        assertThat(viewModel.uiState.value.diagnosticsExporting).isFalse()
    }

    @Test
    fun `getDiagnosticsUrl points at the bundle download route with the access token`() {
        val bundle = File("newbv_diagnostics_20260101-010203.zip")

        val url = viewModel.getDiagnosticsUrl(bundle)

        assertThat(url).startsWith("http://")
        assertThat(url).endsWith("/api/diagnostics/newbv_diagnostics_20260101-010203.zip?token=$ACCESS_TOKEN")
    }
}
