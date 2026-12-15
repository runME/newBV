package dev.frost819.newbv.core.log

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageInfo
import android.os.Build
import android.os.Process
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 全局崩溃处理器。
 *
 * 通过 [Thread.setDefaultUncaughtExceptionHandler] 捕获未处理异常，
 * 将崩溃日志（含设备信息、应用日志和 logcat 输出）写入文件，
 * 然后转发给原始 handler 执行默认行为（如退出）。
 *
 * 文件命名：`logs_crash_YYYY-MM-dd_HH:mm:ss.log`
 * 日志目录：`filesDir/crash_logs`
 *
 * 不自动清理日志文件；用户可在设置的存储管理中手动清理。
 *
 * @param context 应用 Context（用于获取文件目录和包信息）。
 */
class CrashHandler(
    private val context: Context,
) {
    private val logger = Loggers.get("CrashHandler")

    companion object {
        const val LOG_DIR = "crash_logs"
        const val CRASH_LOG_PREFIX = "logs_crash"
        const val MANUAL_LOG_PREFIX = "logs_manual"

        /** 每类日志（崩溃、手动）最多保留的份数，更旧的在写完新的一份后删掉。 */
        const val MAX_LOGS_PER_KIND = 10
    }

    /**
     * logcat 命令行：最近 [LOGCAT_LINES] 行。
     *
     * 能按进程过滤时只取本进程的日志（`--pid` 自 API 24 起可用）。不过滤的话，盒子上其它应用
     * 刷出来的几行就能把这一万行的名额占满，轮不到我们自己的日志。
     */
    private val logcatCommand =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            arrayOf("logcat", "-t", LOGCAT_LINES, "-v", "threadtime", "--pid=${Process.myPid()}")
        } else {
            arrayOf("logcat", "-t", LOGCAT_LINES, "-v", "threadtime")
        }

    /** 不过滤进程的命令行：个别系统不认 `--pid`，输出为空时退回它。 */
    private val unfilteredLogcatCommand = arrayOf("logcat", "-t", LOGCAT_LINES, "-v", "threadtime")

    private var originalHandler: Thread.UncaughtExceptionHandler? = null

    /**
     * 崩溃上传器。
     *
     * 由 app 层通过 Hilt DI 注入后设置。
     * 为 null 表示上传功能不可用（token 未配置或未启用）。
     */
    var crashUploader: CrashUploader? = null

    /**
     * 安装崩溃处理器。
     *
     * 清空 logcat 缓冲，设置全局异常处理器。
     * 仅应调用一次。
     */
    fun install() {
        // 清缓冲要起一个子进程。install 在 Application.onCreate 的主线程上调用，放到后台线程去做
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            val startedAt = SystemClock.elapsedRealtime()
            runCatching { Runtime.getRuntime().exec("logcat -c").waitFor() }
                .onFailure { logger.warn(it) { "Failed to clear logcat buffer" } }
                .onSuccess { logger.info { "Cleared logcat buffer in ${SystemClock.elapsedRealtime() - startedAt}ms" } }
        }

        originalHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, exception ->
            logger.error(exception) { "======== UncaughtException on ${thread.name} ========" }
            handleCrash(thread, exception)
            originalHandler?.uncaughtException(thread, exception)
        }
    }

    /**
     * 卸载崩溃处理器，恢复原始 handler。
     */
    fun uninstall() {
        Thread.setDefaultUncaughtExceptionHandler(originalHandler)
    }

    /**
     * 手动生成日志文件（含 logcat 输出）。
     *
     * @return 生成的日志文件，失败返回 null。
     */
    fun createManualLog(): File? =
        runCatching {
            createRotatedLog(
                logDir = File(context.filesDir, LOG_DIR),
                fileName = createFilename(manual = true),
                prefix = MANUAL_LOG_PREFIX,
            ) { logFile ->
                logFile.writer().use { writer ->
                    writeDeviceInfo(writer)
                    writer.appendLine("======== Logs ========")
                    writer.append(collectLogcatText())
                }
            }
        }.onFailure {
            logger.error(it) { "Failed to create manual log" }
        }.getOrNull()

    /**
     * 列出所有崩溃日志文本文件。
     *
     * 只返回 `.log`，不包含 `.json` 上传队列文件。
     */
    fun listCrashLogs(): List<File> =
        File(context.filesDir, LOG_DIR)
            .listFiles { it.name.startsWith(CRASH_LOG_PREFIX) && it.name.endsWith(".log") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

    /**
     * 列出所有手动日志文件。
     */
    fun listManualLogs(): List<File> =
        File(context.filesDir, LOG_DIR)
            .listFiles { it.name.startsWith(MANUAL_LOG_PREFIX) }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

    private fun handleCrash(
        thread: Thread,
        exception: Throwable,
    ) {
        runCatching {
            createRotatedLog(
                logDir = File(context.filesDir, LOG_DIR),
                fileName = createFilename(manual = false),
                prefix = CRASH_LOG_PREFIX,
            ) { crashFile ->
                val deviceInfo = collectDeviceInfo()

                // 先写入设备信息和异常，再追加 Logcat，确保应用 Logger 输出也被保留。
                writeCrashContext(crashFile, deviceInfo, thread, exception)

                // 收集 logcat 文本（用于文本日志和 JSON 上传）
                val logcatText = collectLogcatText()

                // 追加 logcat 输出到文本日志
                appendLogcatText(crashFile, logcatText)

                // best-effort 同步上传崩溃日志
                crashUploader?.uploadCrash(deviceInfo, thread, exception, logcatText)
            }
        }.onFailure { error ->
            logger.error(error) { "Failed to write crash log" }
        }
    }

    /**
     * 收集 logcat 输出为文本。
     *
     * 读取最近 10000 行 logcat（threadtime 格式）；与手动 / 崩溃日志用同一条命令和同一套回退
     * （个别系统不认 `--pid`，输出为空时不过滤进程重跑）。诊断包也用它取当前 logcat。
     * 阻塞调用，须在后台线程执行。
     *
     * @return logcat 文本，失败返回空字符串
     */
    fun collectLogcatText(): String =
        runCatching {
            readProcessOutput(logcatCommand).ifBlank { readProcessOutput(unfilteredLogcatCommand) }
        }.onFailure {
            logger.error(it) { "Failed to collect logcat" }
        }.getOrDefault("")

    /** 运行 [command] 并读完它的标准输出。 */
    private fun readProcessOutput(command: Array<String>): String {
        val process = Runtime.getRuntime().exec(command)
        val reader = BufferedReader(InputStreamReader(process.inputStream))
        val sb = StringBuilder()
        var line: String?
        while (reader.readLine().also { line = it } != null) {
            sb.appendLine(line)
        }
        reader.close()
        return sb.toString()
    }

    /**
     * 将 logcat 文本追加到文件。
     */
    private fun appendLogcatText(
        file: File,
        logcatText: String,
    ) {
        OutputStreamWriter(FileOutputStream(file, true)).use { writer ->
            writer.appendLine("======== Logcat ========")
            writer.append(logcatText)
            writer.flush()
        }
    }

    private fun writeCrashContext(
        file: File,
        deviceInfo: DeviceInfo,
        thread: Thread,
        throwable: Throwable,
    ) {
        OutputStreamWriter(FileOutputStream(file, true)).use { writer ->
            writer.append(
                LogFormat.crashHeader(
                    appVersion = deviceInfo.appVersion,
                    appVersionCode = deviceInfo.appVersionCode,
                    androidVersion = deviceInfo.androidVersion,
                    androidSdk = deviceInfo.androidSdk,
                    device = deviceInfo.device,
                    model = deviceInfo.model,
                    manufacturer = deviceInfo.manufacturer,
                ),
            )
            writer.appendLine("======== Exception ========")
            writer.appendLine("Thread: ${thread.name}")
            writer.appendLine("Exception: ${throwable.javaClass.name}: ${throwable.message}")
            throwable.stackTrace.forEach { writer.appendLine("    at $it") }
            throwable.cause?.let { cause ->
                writer.appendLine("Caused by: ${cause.javaClass.name}: ${cause.message}")
                cause.stackTrace.forEach { writer.appendLine("    at $it") }
            }
            writer.appendLine("================================")
        }
    }

    private fun collectDeviceInfo(): DeviceInfo {
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        return DeviceInfo(
            appVersion = packageInfo.versionName ?: "unknown",
            appVersionCode = packageInfo.versionCodeCompat().toInt(),
            androidVersion = Build.VERSION.RELEASE ?: "unknown",
            androidSdk = Build.VERSION.SDK_INT,
            device = Build.DEVICE ?: "unknown",
            model = Build.MODEL ?: "unknown",
            manufacturer = Build.MANUFACTURER ?: "unknown",
        )
    }

    private fun writeDeviceInfo(writer: OutputStreamWriter) {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        writer.apply {
            appendLine("======== Device info ========")
            appendLine("App Version: ${info.versionName} (${info.versionCodeCompat()})")
            appendLine("Android Version: ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT})")
            appendLine("Device: ${Build.DEVICE}")
            appendLine("Model: ${Build.MODEL}")
            appendLine("Manufacturer: ${Build.MANUFACTURER}")
            appendLine("Brand: ${Build.BRAND}")
            appendLine("Product: ${Build.PRODUCT}")
        }
    }

    private fun createFilename(manual: Boolean): String {
        val prefix = if (manual) MANUAL_LOG_PREFIX else CRASH_LOG_PREFIX
        val date = SimpleDateFormat("yyyy-MM-dd_HH:mm:ss", Locale.getDefault()).format(Date())
        return "${prefix}_$date.log"
    }
}

/** logcat 的行数上限。 */
private const val LOGCAT_LINES = "10000"

/**
 * 在日志目录里新建一份日志，交给 [write] 写入，然后这一类只保留最新的几份（见 [pruneLogFiles]）。
 *
 * 写入途中抛异常也照常轮转：崩溃循环时最要紧的是不让文件堆下去，哪怕每份都只写了一半。
 *
 * @param logDir 日志目录
 * @param fileName 新日志的文件名
 * @param prefix 这一类日志的文件名前缀
 * @param write 写入新文件；抛出的异常原样传出
 * @return 新建的日志文件
 */
internal fun createRotatedLog(
    logDir: File,
    fileName: String,
    prefix: String,
    write: (File) -> Unit,
): File {
    if (!logDir.exists()) logDir.mkdirs()
    val file = File(logDir, fileName)
    file.createNewFile()
    try {
        write(file)
    } finally {
        pruneLogFiles(logDir, prefix, CrashHandler.MAX_LOGS_PER_KIND)
    }
    return file
}

/**
 * 只保留最新的 [keep] 份文件名以 [prefix] 开头的文件，其余删除。
 *
 * 崩溃日志每份都带着上万行 logcat，崩溃循环时会把内部存储写满；手动日志同理。
 * 崩溃日志的 `.log` 文本和 `.json` 上传队列用同一个前缀，两类文件合在一起计数。
 *
 * @param logDir 日志目录
 * @param prefix 文件名前缀
 * @param keep 保留的份数
 * @return 删除的文件数；目录不存在或读不了时为 0
 */
internal fun pruneLogFiles(
    logDir: File,
    prefix: String,
    keep: Int,
): Int {
    val files = logDir.listFiles { file -> file.name.startsWith(prefix) } ?: return 0
    return files
        // 修改时间只精确到毫秒，同一毫秒内的按文件名（带时间戳）再排一次
        .sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })
        .drop(keep)
        .count { it.delete() }
}

/**
 * 读取应用版本号，兼容 Android 9 以下设备。
 *
 * [PackageInfo.longVersionCode] 是 API 28 新增方法，Android 5.0 等旧系统上调用会抛
 * [NoSuchMethodError]，导致崩溃日志写入中断并留下 0 字节文件。这里按系统版本回退
 * 到已废弃的 [PackageInfo.versionCode]。
 *
 * @param sdkInt 系统 SDK 版本（默认取 [Build.VERSION.SDK_INT]，测试可显式传入）。
 * @return 应用版本号。
 */
@Suppress("DEPRECATION")
@SuppressLint("NewApi") // sdkInt 保证只在 API 28+ 才调用 longVersionCode
internal fun PackageInfo.versionCodeCompat(sdkInt: Int = Build.VERSION.SDK_INT): Long =
    if (sdkInt >= Build.VERSION_CODES.P) {
        longVersionCode
    } else {
        versionCode.toLong()
    }

/**
 * 崩溃日志中的设备与应用信息。
 *
 * @property appVersion 应用版本名。
 * @property appVersionCode 应用版本号。
 * @property androidVersion Android 版本。
 * @property androidSdk Android SDK 版本。
 * @property device 设备代号。
 * @property model 设备型号。
 * @property manufacturer 设备制造商。
 */
data class DeviceInfo(
    val appVersion: String,
    val appVersionCode: Int,
    val androidVersion: String,
    val androidSdk: Int,
    val device: String,
    val model: String,
    val manufacturer: String,
)
