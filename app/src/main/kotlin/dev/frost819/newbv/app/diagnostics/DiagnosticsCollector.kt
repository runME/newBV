package dev.frost819.newbv.app.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Debug
import android.os.StatFs
import android.provider.Settings
import android.view.Display
import android.view.WindowManager
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import dev.frost819.newbv.BuildConfig
import dev.frost819.newbv.app.network.DiagnosticsBundleStore
import dev.frost819.newbv.app.util.CodecUtil
import dev.frost819.newbv.app.util.softwareDecoderSelector
import dev.frost819.newbv.biliapi.http.util.BiliNetworkConfig
import dev.frost819.newbv.biliapi.http.util.BiliOkHttpClient
import dev.frost819.newbv.core.log.CrashHandler
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.data.datastore.Prefs
import okhttp3.OkHttpClient
import java.io.File
import java.net.Inet6Address
import java.net.NetworkInterface
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit

/** 每条 dumpsys / getprop / ping 命令的超时。 */
private const val COMMAND_TIMEOUT_MS = 8_000L

/** 单次网络探测的上限。 */
private const val PROBE_TIMEOUT_MS = 8_000L

/** 全部探测的总预算：DNS 解析不可中断，只能靠总预算兜底。 */
private const val PROBE_BUDGET_MS = 20_000L

/** 诊断包最多保留的份数。 */
private const val KEEP_BUNDLES = 3

/** 诊断包里最多收录的每类日志份数（手动、崩溃各算一类）。 */
private const val MAX_LOGS_PER_KIND = 5

/** 解码能力查询失败时的返回值：低两位为 `0b11`，[FormatSupportReport.supportLabel] 会标成 `unknown`。 */
private const val SUPPORT_QUERY_FAILED = -1

private val daemonThreads =
    ThreadFactory { runnable ->
        Thread(runnable, "newbv-diagnostics-probe").apply { isDaemon = true }
    }

/**
 * 诊断包采集器：把设备、应用、编解码、网络、日志几方面打成一个 zip。
 *
 * 用来排查特定机型的问题（如小米电视 4A 播放 4K 失败、TCL 电视安装失败）。包里的内容：
 * - `manifest.txt`：生成时刻、应用与设备概要、各条目大小
 * - `device.txt` / `getprop.txt`：Build 字段、内存（整机与本进程）、存储、显示（分辨率、刷新率、HDR）、语言；
 *   getprop 里的序列号与 MAC 已遮掉
 * - `app.txt`：版本、安装来源、签名证书摘要、安装时选的 ABI 目录、与播放 / 网络相关的设置（白名单，不含凭证）
 * - `codecs.txt` / `format_support.txt`：编解码信息页的全部条目；常见 B 站规格的解码能力矩阵
 * - `network.txt`：链路信息与应用自身网络栈对各域名的探测（DNS、TLS、状态码）、ping
 * - `logcat.txt`：当前 logcat（API 24+ 只取本进程）
 * - `logs` 目录：最近几份手动 / 崩溃日志
 *
 * 不收 `dumpsys`：普通应用没有 `android.permission.DUMP`，四条 `dumpsys` 在真机上全是 Permission Denial
 * （显示、包信息、内存改从 `Display` / `PackageInfo` / `Debug.getMemoryInfo` 取，不需要权限）。
 *
 * 所有文本写包前都经过 [DiagnosticsRedactor]。须在后台线程调用 [create]。
 *
 * @param context 应用 Context
 * @param crashHandler 崩溃处理器（取当前 logcat 与已有日志）
 * @param outputDir 诊断包输出目录（建议在 cacheDir 下，空间不足时系统可以清）
 * @param playerHttpClient 播放器媒体请求用的 OkHttpClient（带 bilivideo 的自定义 CA），用来探测视频 CDN
 * @param runCommand 子进程执行函数，测试可替换
 */
@OptIn(UnstableApi::class)
internal class DiagnosticsCollector(
    private val context: Context,
    private val crashHandler: CrashHandler,
    private val outputDir: File,
    private val playerHttpClient: OkHttpClient,
    private val runCommand: (Array<String>, Long) -> String? = { command, timeout ->
        DiagnosticsCommands.run(command, timeout)
    },
) : DiagnosticsBundleStore {
    private val logger = Loggers.get("Diagnostics")

    override fun create(): File? {
        val started = System.currentTimeMillis()
        val fileName = uniqueBundleName(outputDir, DiagnosticsBundleStore.fileNameFor(Date(started)))
        return runCatching {
            val bundle =
                DiagnosticsBundle.write(
                    outputDir = outputDir,
                    fileName = fileName,
                    header = manifestHeader(),
                    sections = buildSections(),
                    attachments = logAttachments(),
                )
            val pruned = DiagnosticsBundle.prune(outputDir, KEEP_BUNDLES)
            logger.info {
                "Diagnostics bundle ${bundle.name} (${DiagnosticsBundle.formatSize(bundle.length())}) " +
                    "written in ${System.currentTimeMillis() - started}ms, pruned $pruned"
            }
            bundle
        }.onFailure { error ->
            logger.error(error) { "Failed to create diagnostics bundle" }
        }.getOrNull()
    }

    override fun list(): List<File> =
        outputDir
            .listFiles { file -> DiagnosticsBundleStore.isBundleFileName(file.name) }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

    // ── 条目 ──────────────────────────────────────────────────────────

    private fun buildSections(): List<DiagnosticsSection> =
        listOf(
            section("device") { deviceReport() },
            section("app") { appReport() },
            section("codecs") { CodecReport.format(CodecUtil.parseCodecs()) },
            section("format_support") { formatSupportReport() },
            section("network") { networkReport() },
            section("logcat") { crashHandler.collectLogcatText() },
            section("getprop") {
                DiagnosticsCommands.sanitizeGetProp(
                    runCommand(arrayOf("getprop"), COMMAND_TIMEOUT_MS) ?: "getprop unavailable\n",
                )
            },
        )

    private fun manifestHeader(): String {
        val info = packageInfo()
        return buildString {
            appendLine("new BV 诊断包")
            appendLine("generated : ${formatTime(System.currentTimeMillis())}")
            appendLine(
                "app       : ${info?.versionName ?: "unknown"} (${info?.versionCodeText() ?: "?"}) ${BuildConfig.BUILD_TYPE}",
            )
            appendLine(
                "device    : ${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
            )
        }
    }

    /** 带签名标志取包信息：不带 `GET_SIGNING_CERTIFICATES` 时 `signingInfo` 为 null，摘要就算不出来。 */
    @Suppress("DEPRECATION")
    private fun packageInfo(): PackageInfo? =
        runCatching {
            val flags =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    PackageManager.GET_SIGNING_CERTIFICATES
                } else {
                    PackageManager.GET_SIGNATURES
                }
            context.packageManager.getPackageInfo(context.packageName, flags)
        }.getOrNull()

    /** 签名证书的 SHA-256（十六进制）：覆盖安装失败时先核对它和已装版本是否一致。 */
    @Suppress("DEPRECATION")
    private fun signingCertSha256(info: PackageInfo): String? =
        runCatching {
            val signatures =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    info.signingInfo?.apkContentsSigners
                } else {
                    info.signatures
                }
            val certificate = signatures?.firstOrNull()?.toByteArray() ?: return null
            MessageDigest
                .getInstance("SHA-256")
                .digest(certificate)
                .joinToString("") { byte -> String.format(Locale.US, "%02x", byte) }
        }.getOrNull()

    private fun ApplicationInfo.minSdkText(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) minSdkVersion.toString() else "n/a"

    /**
     * 安装时为这个包选的 ABI 目录：`lib/arm64` 还是 `lib/arm`，说明进程跑在 64 位还是 32 位；
     * 没有抽出的 so 时列不出内容。
     */
    private fun nativeLibraryDirs(): String {
        val dir = File(context.applicationInfo.nativeLibraryDir)
        val entries = runCatching { dir.list()?.toList() }.getOrNull()
        return if (entries.isNullOrEmpty()) "${dir.name} (no extracted libs)" else "${dir.name} (${entries.size} libs)"
    }

    private fun deviceReport(): String =
        buildString {
            appendLine("======== Device ========")
            appendLine("Manufacturer  : ${Build.MANUFACTURER}")
            appendLine("Brand         : ${Build.BRAND}")
            appendLine("Model         : ${Build.MODEL}")
            appendLine("Device        : ${Build.DEVICE}")
            appendLine("Product       : ${Build.PRODUCT}")
            appendLine("Board         : ${Build.BOARD}")
            appendLine("Hardware      : ${Build.HARDWARE}")
            appendLine("Build type    : ${Build.TYPE} (${Build.TAGS})")
            appendLine("Fingerprint   : ${Build.FINGERPRINT}")
            appendLine("Android       : ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                appendLine("Security patch: ${Build.VERSION.SECURITY_PATCH}")
            }
            appendLine("ABIs          : ${Build.SUPPORTED_ABIS.joinToString()}")
            appendLine("Locale        : ${Locale.getDefault()}")
            memoryInfo()?.let { memory ->
                appendLine(
                    "Memory        : ${DiagnosticsBundle.formatSize(memory.totalMem)} total, " +
                        "${DiagnosticsBundle.formatSize(memory.availMem)} available" +
                        if (memory.lowMemory) ", low" else "",
                )
            }
            appendProcessMemory()
            statFs()?.let { stat ->
                appendLine(
                    "Storage (data): ${DiagnosticsBundle.formatSize(stat.totalBytes)} total, " +
                        "${DiagnosticsBundle.formatSize(stat.availableBytes)} available",
                )
            }
            appendDisplayInfo()
        }

    /** 本进程的内存占用（`Debug.getMemoryInfo`，不需要 DUMP 权限），相当于 `dumpsys meminfo <pkg>` 的汇总行。 */
    private fun StringBuilder.appendProcessMemory() {
        val memory =
            runCatching { Debug.MemoryInfo().also { Debug.getMemoryInfo(it) } }.getOrNull() ?: return
        appendLine(
            "Process memory: pss ${memory.totalPss} KB " +
                "(native ${memory.nativePss}, dalvik ${memory.dalvikPss}, other ${memory.otherPss}), " +
                "private dirty ${memory.totalPrivateDirty} KB, shared dirty ${memory.totalSharedDirty} KB",
        )
    }

    private fun memoryInfo(): ActivityManager.MemoryInfo? =
        runCatching {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return null
            ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
        }.getOrNull()

    private fun statFs(): StatFs? = runCatching { StatFs(context.filesDir.absolutePath) }.getOrNull()

    @Suppress("DEPRECATION")
    private fun StringBuilder.appendDisplayInfo() {
        val display =
            runCatching { (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay }
                .getOrNull()
        if (display == null) {
            appendLine("Display       : unavailable")
            return
        }
        val metrics = android.util.DisplayMetrics().also { display.getMetrics(it) }
        appendLine(
            "Display       : ${metrics.widthPixels}x${metrics.heightPixels} @ ${formatRate(
                display.refreshRate,
            )}Hz, ${metrics.densityDpi} dpi",
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val modes = runCatching { display.supportedModes }.getOrDefault(emptyArray())
            appendLine(
                "Modes         : ${modes.joinToString {
                    "${it.physicalWidth}x${it.physicalHeight}@${formatRate(
                        it.refreshRate,
                    )}"
                }}",
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val hdr = runCatching { display.getHdrCapabilities().supportedHdrTypes }.getOrDefault(IntArray(0))
            appendLine("HDR types     : ${hdr.joinToString { hdrTypeName(it) }.ifEmpty { "none" }}")
        }
    }

    /** 刷新率保留三位小数再去掉尾零：60.000004 → 60，23.976025 → 23.976。 */
    private fun formatRate(rate: Float): String = String.format(Locale.US, "%.3f", rate).trimEnd('0').trimEnd('.')

    private fun hdrTypeName(type: Int): String =
        when (type) {
            Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> "DolbyVision"
            Display.HdrCapabilities.HDR_TYPE_HDR10 -> "HDR10"
            Display.HdrCapabilities.HDR_TYPE_HLG -> "HLG"
            else -> "type$type"
        }

    private fun appReport(): String =
        buildString {
            appendLine("======== App ========")
            appendLine("Package       : ${context.packageName}")
            packageInfo()?.let { info ->
                appendLine("Version       : ${info.versionName} (${info.versionCodeText()})")
                appendLine("First install : ${formatTime(info.firstInstallTime)}")
                appendLine("Last update   : ${formatTime(info.lastUpdateTime)}")
                appendLine("Signing cert  : sha256 ${signingCertSha256(info) ?: "unknown"}")
            }
            val applicationInfo = context.applicationInfo
            val debuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            appendLine("Build type    : ${BuildConfig.BUILD_TYPE}, debuggable=$debuggable")
            // 装不上的问题（#360）多半卡在这几项：SDK 范围、签名、ABI
            appendLine(
                "SDK range     : min ${applicationInfo.minSdkText()}, target ${applicationInfo.targetSdkVersion}",
            )
            appendLine("Native libs   : ${nativeLibraryDirs()}")
            val installer =
                runCatching {
                    context.packageManager.getInstallerPackageName(
                        context.packageName,
                    )
                }.getOrNull()
            appendLine("Installer     : ${installer ?: "none"}")
            // 只列与播放 / 网络有关的设置；凭证与账号标识一律不进包
            appendLine("Logged in     : ${Prefs.isLogin}")
            appendLine("API type      : ${Prefs.apiType}")
            appendLine("Address family: ${Prefs.ipFamilyPreference} (runtime ${BiliNetworkConfig.addressFamily})")
            appendLine("Auto CDN      : ${Prefs.autoSelectCdn}")
            appendLine("Quality       : video ${Prefs.defaultQuality}, live ${Prefs.liveQuality}")
            appendLine(
                "Codec         : ${Prefs.defaultVideoCodec}, software decoder=${Prefs.enableSoftwareVideoDecoder}",
            )
            appendLine("Remaster      : ${Prefs.preferRemaster}, HDR enabled=${Prefs.hdrQualityEnabled}")
            appendLine("Video enhance : ${Prefs.videoEnhanceMode}")
            appendLine("Audio         : ${Prefs.defaultAudio}")
            appendLine("Density       : ${Prefs.density}, theme ${Prefs.themeMode}")
        }

    private fun formatSupportReport(): String =
        FormatSupportReport.format(
            hardwareSupport = { spec -> probeSupport(spec, MediaCodecSelector.DEFAULT) },
            softwareSupport = { spec -> probeSupport(spec, softwareDecoderSelector()) },
        )

    private fun probeSupport(
        spec: VideoFormatSpec,
        selector: MediaCodecSelector,
    ): Int =
        runCatching {
            MediaCodecVideoRenderer.supportsFormat(
                context,
                selector,
                Format
                    .Builder()
                    .setSampleMimeType(spec.mime)
                    .setWidth(spec.width)
                    .setHeight(spec.height)
                    .setFrameRate(spec.frameRate)
                    .setCodecs(spec.codecs)
                    .build(),
            )
        }.getOrDefault(SUPPORT_QUERY_FAILED)

    // ── 网络 ──────────────────────────────────────────────────────────

    private fun networkReport(): String {
        val results = probeAll(probeTargets())
        return NetworkReport.format(linkSummary(), results) + pingReport(results)
    }

    private fun probeTargets(): List<Pair<OkHttpClient, ProbeTarget>> {
        val api = BiliOkHttpClient.instance
        return listOf(
            api to ProbeTarget("主接口", "https://app.bilibili.com/"),
            api to ProbeTarget("Web 接口", "https://api.bilibili.com/x/web-interface/zone"),
            api to ProbeTarget("直播接口", "https://api.live.bilibili.com/"),
            api to ProbeTarget("搜索建议", "https://s.search.bilibili.com/"),
            api to ProbeTarget("图片 CDN", "https://i0.hdslb.com/"),
            playerHttpClient to ProbeTarget("视频 CDN（播放器 CA）", "https://upos-sz-mirrorali.bilivideo.com/"),
            playerHttpClient to ProbeTarget("视频 CDN 备用（播放器 CA）", "https://upos-sz-mirrorcos.bilivideo.com/"),
        )
    }

    /** 并发探测：DNS 不可中断，用 [invokeAll] 的总预算兜底，超时的条目不出现。 */
    private fun probeAll(targets: List<Pair<OkHttpClient, ProbeTarget>>): List<HttpProbeResult> {
        val prober = NetworkProber(PROBE_TIMEOUT_MS)
        val executor = Executors.newFixedThreadPool(targets.size, daemonThreads)
        try {
            val tasks = targets.map { (client, target) -> Callable { prober.probe(client, target) } }
            return executor
                .invokeAll(tasks, PROBE_BUDGET_MS, TimeUnit.MILLISECONDS)
                .mapNotNull { future -> runCatching { future.get() }.getOrNull() }
        } finally {
            executor.shutdownNow()
        }
    }

    /** 对主接口解析出的第一个地址 ping 三次：看丢包与往返时延。 */
    private fun pingReport(results: List<HttpProbeResult>): String {
        val target =
            results.firstOrNull { it.addresses.isNotEmpty() }?.addresses?.firstOrNull()
                ?: return "\n(ping skipped: no address resolved)\n"
        val output =
            runCommand(arrayOf("ping", "-c", "3", "-W", "2", target), COMMAND_TIMEOUT_MS)
                ?: return "\n(ping unavailable)\n"
        return "\n======== Ping $target ========\n$output"
    }

    @Suppress("DEPRECATION")
    private fun linkSummary(): String =
        buildString {
            appendLine("Active network: ${activeNetworkDescription()}")
            appendLine("Metered       : ${runCatching { connectivityManager()?.isActiveNetworkMetered }.getOrNull()}")
            linkProperties()?.let { appendLinkProperties(it) }
            appendLine("Interfaces    :")
            networkInterfacesText().lines().forEach { appendLine("  $it") }
            appendLine("Proxy         : ${proxyDescription()}")
            appendLine("Private DNS   : ${privateDnsDescription()}")
            appendLine("Address family: ${BiliNetworkConfig.addressFamily} (pref ${Prefs.ipFamilyPreference})")
        }

    private fun connectivityManager(): ConnectivityManager? =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    @Suppress("DEPRECATION")
    private fun activeNetworkDescription(): String {
        val manager = connectivityManager() ?: return "no ConnectivityManager"
        val info = runCatching { manager.activeNetworkInfo }.getOrNull() ?: return "none"
        val type =
            when (info.type) {
                ConnectivityManager.TYPE_WIFI -> "wifi"
                ConnectivityManager.TYPE_ETHERNET -> "ethernet"
                ConnectivityManager.TYPE_MOBILE -> "mobile"
                else -> "type${info.type}"
            }
        val subtype =
            if (info.type == ConnectivityManager.TYPE_MOBILE &&
                info.subtypeName.isNotBlank()
            ) {
                " (${info.subtypeName})"
            } else {
                ""
            }
        return "$type$subtype, connected=${info.isConnected}, available=${info.isAvailable}"
    }

    @Suppress("DEPRECATION")
    private fun linkProperties(): LinkProperties? {
        val manager = connectivityManager() ?: return null
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                manager.activeNetwork?.let { manager.getLinkProperties(it) }
            } else {
                // API 21/22 没有 activeNetwork：挑第一个 Wi-Fi / 以太网 transport 的网络
                manager
                    .allNetworks
                    .firstOrNull { network -> isLanTransport(manager.getNetworkCapabilities(network)) }
                    ?.let { manager.getLinkProperties(it) }
            }
        }.getOrNull()
    }

    private fun isLanTransport(capabilities: NetworkCapabilities?): Boolean =
        capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
            capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true

    private fun StringBuilder.appendLinkProperties(props: LinkProperties) {
        appendLine("Link          : interface ${props.interfaceName}")
        appendLine("Addresses     : ${props.linkAddresses.joinToString { it.address.hostAddress ?: "?" }}")
        appendLine("DNS servers   : ${props.dnsServers.joinToString { it.hostAddress ?: "?" }}")
        props.routes.mapNotNull { it.gateway }.firstOrNull { gateway -> !gateway.isAnyLocalAddress }?.let {
            appendLine("Gateway       : ${it.hostAddress}")
        }
        val hasIpv6 = props.linkAddresses.any { it.address is Inet6Address && !it.address.isLinkLocalAddress }
        appendLine("IPv6          : ${if (hasIpv6) "present" else "none"}")
    }

    private fun networkInterfacesText(): String =
        runCatching {
            NetworkInterface
                .getNetworkInterfaces()
                .asSequence()
                .filter { it.isUp }
                .joinToString("\n") { nic ->
                    val addresses =
                        nic.inetAddresses
                            .asSequence()
                            .map { it.hostAddress ?: "?" }
                            .joinToString(", ")
                    "${nic.name}: $addresses"
                }
        }.getOrDefault("unavailable")

    private fun proxyDescription(): String =
        listOf(
            "http ${System.getProperty("http.proxyHost")}:${System.getProperty("http.proxyPort")}",
            "https ${System.getProperty("https.proxyHost")}:${System.getProperty("https.proxyPort")}",
            "global ${globalProxy()}",
        ).joinToString("; ")

    private fun globalProxy(): String? =
        runCatching { Settings.Global.getString(context.contentResolver, "http_proxy") }.getOrNull()

    private fun privateDnsDescription(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val mode =
                runCatching {
                    Settings.Global.getString(
                        context.contentResolver,
                        "private_dns_mode",
                    )
                }.getOrNull()
            val host =
                runCatching {
                    Settings.Global.getString(
                        context.contentResolver,
                        "private_dns_specifier",
                    )
                }.getOrNull()
            "mode=${mode ?: "unknown"}, host=${host ?: ""}"
        } else {
            "not supported before Android 9"
        }

    // ── 辅助 ──────────────────────────────────────────────────────────

    private fun logAttachments(): List<DiagnosticsAttachment> =
        (crashHandler.listManualLogs().take(MAX_LOGS_PER_KIND) + crashHandler.listCrashLogs().take(MAX_LOGS_PER_KIND))
            .filter { it.isFile }
            .map { DiagnosticsAttachment("logs", it) }

    /** 单个条目失败不影响整包：失败原因写进该条目。 */
    private fun section(
        name: String,
        build: () -> String,
    ): DiagnosticsSection = DiagnosticsSection(name, runCatching(build).getOrElse { "failed: $it\n" })

    private fun formatTime(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(millis))
}

/** 读取应用版本号，API 28 以下没有 [PackageInfo.longVersionCode]。 */
@Suppress("DEPRECATION")
private fun PackageInfo.versionCodeText(): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) longVersionCode.toString() else versionCode.toString()

/** 同一秒内再生成一份时不覆盖上一份：在 `.zip` 前加 `_2`、`_3`…（仍在命名白名单内）。 */
private fun uniqueBundleName(
    outputDir: File,
    baseName: String,
): String {
    var candidate = baseName
    var index = 2
    while (File(outputDir, candidate).exists()) {
        candidate =
            baseName.removeSuffix(DiagnosticsBundleStore.FILE_SUFFIX) + "_$index" + DiagnosticsBundleStore.FILE_SUFFIX
        index++
    }
    return candidate
}
