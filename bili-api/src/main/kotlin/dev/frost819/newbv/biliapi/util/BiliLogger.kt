package dev.frost819.newbv.biliapi.util

import java.io.PrintWriter
import java.io.StringWriter

/** bili-api 的日志级别，由低到高。低于 [BiliLogger.minLevel] 的日志不会输出。 */
enum class BiliLogLevel {
    Debug,
    Info,
    Warn,
    Error,
}

/**
 * bili-api 日志的输出目标。
 *
 * bili-api 是纯 JVM 模块，用不了 Android Logcat；App 启动时通过 [BiliLogger.installSink]
 * 接入写 Logcat 的实现。JVM 测试以及尚未接入时，默认写标准输出。
 */
fun interface BiliLogSink {
    /**
     * 输出一条日志。
     *
     * @param level 日志级别。
     * @param tag 日志标签。
     * @param message 日志正文，异常堆栈（如果有）已拼接在正文末尾。
     */
    fun log(
        level: BiliLogLevel,
        tag: String,
        message: String,
    )
}

/**
 * bili-api 的日志出口。
 *
 * 模块内的日志统一经由此处输出。级别低于 [minLevel] 的日志直接丢弃，消息 lambda 不会被求值。
 *
 * logcat 会被崩溃日志与手动日志采集，并可能上传到用户配置的服务器，所以日志正文里
 * 不得出现登录凭证（access_token、refresh_token、SESSDATA、bili_jct 等）。
 */
object BiliLogger {
    private const val TAG = "bili-api"

    /** 写标准输出的默认目标。 */
    private val consoleSink =
        BiliLogSink { level, tag, message -> println("[$tag][${level.name.uppercase()}] $message") }

    /** 当前输出目标。 */
    @Volatile
    private var sink: BiliLogSink = consoleSink

    /** 最低输出级别，低于它的日志被丢弃。默认全量输出。 */
    @Volatile
    var minLevel: BiliLogLevel = BiliLogLevel.Debug

    /**
     * 接入日志输出目标，例如 App 启动时换成写 Logcat 的实现。
     *
     * @param newSink 新的输出目标。
     */
    fun installSink(newSink: BiliLogSink) {
        sink = newSink
    }

    /** 恢复成写标准输出的默认目标，供测试之间隔离。 */
    internal fun resetSink() {
        sink = consoleSink
    }

    /** 记录 Debug 级别日志。 */
    internal fun debug(message: () -> String) = log(BiliLogLevel.Debug, null, message)

    /** 记录带异常的 Debug 级别日志。 */
    internal fun debug(
        throwable: Throwable,
        message: () -> String,
    ) = log(BiliLogLevel.Debug, throwable, message)

    /** 记录 Info 级别日志。 */
    internal fun info(message: () -> String) = log(BiliLogLevel.Info, null, message)

    /** 记录 Warn 级别日志。 */
    internal fun warn(message: () -> String) = log(BiliLogLevel.Warn, null, message)

    /** 记录带异常的 Warn 级别日志。 */
    internal fun warn(
        throwable: Throwable,
        message: () -> String,
    ) = log(BiliLogLevel.Warn, throwable, message)

    /** 记录 Error 级别日志。 */
    internal fun error(message: () -> String) = log(BiliLogLevel.Error, null, message)

    /** 记录带异常的 Error 级别日志。 */
    internal fun error(
        throwable: Throwable,
        message: () -> String,
    ) = log(BiliLogLevel.Error, throwable, message)

    private fun log(
        level: BiliLogLevel,
        throwable: Throwable?,
        message: () -> String,
    ) {
        // 先判级别再求值消息：被丢弃的日志不付字符串拼接的成本
        if (level < minLevel) return

        val text = message() + throwable?.let { "\n${stackTraceOf(it)}" }.orEmpty()
        // 日志不能反过来弄崩业务：输出目标抛出的异常在这里消化掉
        runCatching { sink.log(level, TAG, text) }
    }

    private fun stackTraceOf(throwable: Throwable): String {
        val writer = StringWriter()
        throwable.printStackTrace(PrintWriter(writer))
        return writer.toString()
    }
}
