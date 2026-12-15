package dev.frost819.newbv.app.viewmodel.settings

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.frost819.newbv.app.network.DiagnosticsBundleStore
import dev.frost819.newbv.app.network.HttpServer
import dev.frost819.newbv.core.log.CrashHandler
import dev.frost819.newbv.core.log.Loggers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import javax.inject.Inject

/**
 * 日志查看页 ViewModel。
 *
 * 管理 [HttpServer] 生命周期、日志文件列表与诊断包导出。
 * 进入页面时启动 HTTP 服务器，离开时停止。
 *
 * 诊断包：电视端按「导出诊断包」生成 zip（[exportDiagnostics]），右侧二维码切到该包的
 * 下载地址，手机扫码取走；也可以在网页端一键生成并下载。
 *
 * @param application 用于获取 filesDir 和 assets。
 * @param httpServer 本地 HTTP 日志服务器。
 * @param crashHandler 崩溃处理器（提供崩溃/手动日志列表）。
 * @param diagnosticsBundleStore 诊断包来源（生成、列出）。
 */
@HiltViewModel
class LogViewerViewModel
    @Inject
    constructor(
        application: Application,
        private val httpServer: HttpServer,
        private val crashHandler: CrashHandler,
        private val diagnosticsBundleStore: DiagnosticsBundleStore,
    ) : AndroidViewModel(application) {
        private val logger = Loggers.get("LogViewerViewModel")

        private val _uiState = MutableStateFlow(LogViewerUiState())
        val uiState: StateFlow<LogViewerUiState> = _uiState.asStateFlow()

        /** 服务器启动任务：离开页面时先取消它再停服务，免得启动在停止之后才落地，留下没有界面的常驻服务。 */
        private var serverJob: Job? = null

        init {
            startServer()
            refreshLogs()
        }

        /**
         * 启动 HTTP 服务器并解析本地 IP。
         *
         * 在 IO 线程启动服务器，获取端口后更新 UI 状态（含本次启动的访问码）。
         * 同时扫描 wlan0 接口获取 IPv4 地址，用于生成二维码 URL。
         */
        private fun startServer() {
            serverJob =
                viewModelScope.launch(Dispatchers.IO) {
                    httpServer.start()
                    val port = httpServer.getPort() ?: 0
                    val host = getLocalIpAddress()
                    _uiState.value =
                        _uiState.value.copy(
                            serverAddress = "$host:$port",
                            accessToken = httpServer.getAccessToken().orEmpty(),
                            isServerReady = port > 0,
                        )
                }
        }

        /**
         * 刷新日志文件列表。
         *
         * 合并崩溃日志和手动日志，按最后修改时间降序排列。
         */
        fun refreshLogs() {
            viewModelScope.launch(Dispatchers.IO) {
                val logs =
                    (
                        crashHandler.listManualLogs() +
                            crashHandler.listCrashLogs()
                    ).sortedByDescending { it.lastModified() }
                _uiState.value = _uiState.value.copy(logFiles = logs)
            }
        }

        /**
         * 创建手动日志（含 logcat 输出）。
         *
         * 创建后刷新列表。
         */
        fun createManualLog() {
            viewModelScope.launch(Dispatchers.IO) {
                crashHandler.createManualLog()
                refreshLogs()
            }
        }

        /**
         * 生成诊断包（设备 / 编解码 / 网络 / 日志的 zip）。
         *
         * 要跑 logcat、getprop 与网络探测，耗时数秒：期间 [LogViewerUiState.diagnosticsExporting] 为 true，
         * 遥控器连按不会重复生成。生成中保留上一次的包，失败时置 [LogViewerUiState.diagnosticsError]。
         */
        fun exportDiagnostics() {
            if (_uiState.value.diagnosticsExporting) return
            // 必须在启动协程前同步置位：连按确认键时第二次调用可能先于协程调度
            _uiState.update { it.copy(diagnosticsExporting = true, diagnosticsError = false) }
            viewModelScope.launch(Dispatchers.IO) {
                val bundle = diagnosticsBundleStore.create()
                _uiState.update {
                    it.copy(
                        diagnosticsExporting = false,
                        diagnosticsBundle = bundle ?: it.diagnosticsBundle,
                        diagnosticsError = bundle == null,
                    )
                }
            }
        }

        /**
         * 获取诊断包的下载 URL（带访问码）。
         *
         * @param file [LogViewerUiState.diagnosticsBundle]
         * @return 形如 `http://192.168.1.100:12345/api/diagnostics/newbv_diagnostics_xxx.zip?token=<访问码>` 的 URL
         */
        fun getDiagnosticsUrl(file: File): String {
            val addr = _uiState.value.serverAddress
            val path = "/api/diagnostics/${file.name}"
            return httpServer.getAuthorizedUrl(addr, path) ?: "http://$addr$path"
        }

        /**
         * 获取当前选中日志文件的下载 URL（带访问码）。
         *
         * @param file 日志文件。
         * @return 形如 `http://192.168.1.100:12345/api/logs/filename.log?token=<访问码>` 的 URL。
         */
        fun getFileUrl(file: File): String {
            val addr = _uiState.value.serverAddress
            val path = "/api/logs/${file.name}"
            return httpServer.getAuthorizedUrl(addr, path) ?: "http://$addr$path"
        }

        /**
         * 获取服务器首页 URL（带访问码，用于生成二维码）。
         *
         * @return 形如 `http://192.168.1.100:12345/?token=<访问码>` 的 URL。
         */
        fun getServerUrl(): String {
            val addr = _uiState.value.serverAddress
            return httpServer.getAuthorizedUrl(addr) ?: "http://$addr/"
        }

        override fun onCleared() {
            // 先取消启动协程再停服务：HttpServer 的 start 与 stop 互斥，停完之后它不可能再被拉起来
            serverJob?.cancel()
            httpServer.stop()
            super.onCleared()
        }

        /**
         * 获取局域网 IPv4 地址。
         *
         * 优先取系统当前活动网络的地址：电视可能同时存在有线、Wi-Fi、Wi-Fi Direct、
         * VPN 等多个网卡，[NetworkInterface] 的枚举顺序不可靠，取到其他网卡的地址
         * 会让手机无法访问日志服务器。旧系统（API 21/22）没有
         * [ConnectivityManager.getLinkProperties]，回退到遍历网卡。
         *
         * @return IPv4 地址字符串，获取失败返回空字符串。
         */
        private fun getLocalIpAddress(): String {
            val activeNetworkAddress =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    runCatching {
                        val connectivityManager =
                            getApplication<Application>()
                                .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                        val network = connectivityManager?.activeNetwork ?: return@runCatching null
                        connectivityManager
                            .getLinkProperties(network)
                            ?.linkAddresses
                            ?.asSequence()
                            ?.map { it.address }
                            ?.filterIsInstance<Inet4Address>()
                            ?.firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                            ?.hostAddress
                    }.getOrNull()
                } else {
                    null
                }

            if (!activeNetworkAddress.isNullOrEmpty()) return activeNetworkAddress

            return runCatching {
                NetworkInterface
                    .getNetworkInterfaces()
                    .toList()
                    .filter { it.isUp && !it.isLoopback }
                    .flatMap { it.inetAddresses.toList() }
                    .filterIsInstance<Inet4Address>()
                    .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                    ?.hostAddress ?: ""
            }.getOrDefault("")
        }

        /**
         * 获取日志文件的类型显示名。
         */
        fun getLogTypeDisplayName(file: File): String =
            when {
                file.name.startsWith(CrashHandler.MANUAL_LOG_PREFIX) -> "手动日志"
                file.name.startsWith(CrashHandler.CRASH_LOG_PREFIX) -> "崩溃日志"
                else -> "未知"
            }
    }

/**
 * 日志查看页 UI 状态。
 *
 * @property logFiles 日志文件列表（按时间降序）。
 * @property serverAddress HTTP 服务器地址（`host:port`）。
 * @property accessToken 本次启动的访问码：局域网里的每个请求都要带它，见 [HttpServer]。
 * @property isServerReady 服务器是否已启动并获取到端口。
 * @property diagnosticsExporting 是否正在生成诊断包。
 * @property diagnosticsBundle 最近一次生成的诊断包；重新生成失败时保留上一次的。
 * @property diagnosticsError 最近一次生成诊断包是否失败。
 */
data class LogViewerUiState(
    val logFiles: List<File> = emptyList(),
    val serverAddress: String = "",
    val accessToken: String = "",
    val isServerReady: Boolean = false,
    val diagnosticsExporting: Boolean = false,
    val diagnosticsBundle: File? = null,
    val diagnosticsError: Boolean = false,
)
