package dev.frost819.newbv.core.log

import android.util.Log

/**
 * 单段日志的 UTF-8 字节上限。
 *
 * Logcat 单条消息（tag + 正文）约 4KB，超出部分被直接丢弃；这里给 tag 和条目头留出余量。
 */
private const val MAX_CHUNK_BYTES = 3_800

/**
 * 应用诊断日志接口。
 *
 * 消息使用惰性 lambda 构造，未启用对应日志级别时不会执行字符串插值。
 */
interface Logger {
    /** 记录 Debug 级别日志。 */
    fun debug(message: () -> String)

    /** 记录 Info 级别日志。 */
    fun info(message: () -> String)

    /** 记录 Warn 级别日志。 */
    fun warn(message: () -> String)

    /** 记录带异常的 Warn 级别日志。 */
    fun warn(
        throwable: Throwable,
        message: () -> String,
    )

    /** 记录 Error 级别日志。 */
    fun error(message: () -> String)

    /** 记录带异常的 Error 级别日志。 */
    fun error(
        throwable: Throwable,
        message: () -> String,
    )
}

/**
 * Android Logcat Logger 实现。
 *
 * Android 单条 Log 消息存在长度限制（约 4KB，按 UTF-8 字节计），超出部分会被截掉。
 * 过长消息会按上限拆成多段输出，并尽量在换行处断开，长堆栈的尾部因此不会丢。
 *
 * @param tag Logcat 标签。
 */
private class AndroidLogger(
    private val tag: String,
) : Logger {
    override fun debug(message: () -> String) {
        write(Log.DEBUG, message)
    }

    override fun info(message: () -> String) {
        write(Log.INFO, message)
    }

    override fun warn(message: () -> String) {
        write(Log.WARN, message)
    }

    override fun warn(
        throwable: Throwable,
        message: () -> String,
    ) {
        write(Log.WARN, message, throwable)
    }

    override fun error(message: () -> String) {
        write(Log.ERROR, message)
    }

    override fun error(
        throwable: Throwable,
        message: () -> String,
    ) {
        write(Log.ERROR, message, throwable)
    }

    private fun write(
        priority: Int,
        message: () -> String,
        throwable: Throwable? = null,
    ) {
        runCatching {
            val text = message()
            val detail = throwable?.let { "\n${Log.getStackTraceString(it)}" }.orEmpty()
            Loggers.println(priority, tag, text + detail)
        }
    }
}

/**
 * 下一段的结束位置（不含）。
 *
 * @param text 完整日志。
 * @param start 这一段的起点。
 * @return 这一段的结束位置，保证大于 [start] 且不超过 [text] 的长度。
 */
private fun chunkEnd(
    text: String,
    start: Int,
): Int {
    var index = start
    var bytes = 0
    var lastLineBreak = -1
    while (index < text.length) {
        val charBytes = utf8Bytes(text[index])
        if (bytes + charBytes > MAX_CHUNK_BYTES) break
        bytes += charBytes
        index++
        if (text[index - 1] == '\n') lastLineBreak = index
    }
    if (index >= text.length) return text.length

    // 整段放不下：在最后一处换行后断开，堆栈保持一行一条；没有换行就按字节上限硬切
    return if (lastLineBreak > start) lastLineBreak else index
}

/**
 * 单个字符按 UTF-8 编码占用的字节数。
 *
 * 代理对（emoji 等增补字符）合计 4 字节，记在高代理项上，低代理项记 0，避免重复计数。
 */
private fun utf8Bytes(char: Char): Int =
    when {
        char < '\u0080' -> 1
        char < '\u0800' -> 2
        char.isHighSurrogate() -> 4
        char.isLowSurrogate() -> 0
        else -> 3
    }

/**
 * Logger 创建入口。
 *
 * 这是日志基础设施的轻量工厂，不承载业务状态，也不替代 Hilt 业务依赖注入。
 */
object Loggers {
    /**
     * 获取指定标签的 Logger。
     *
     * @param tag Logcat 标签。
     * @return Android Logcat Logger。
     */
    fun get(tag: String): Logger = AndroidLogger(tag)

    /**
     * 直接向 Logcat 输出一条已经格式化好的日志，供没有 [Logger] 实例的外部日志桥接使用。
     *
     * 与 [Logger] 一样按 Logcat 单条上限分段输出，空消息不输出；Logcat 调用失败时静默忽略。
     *
     * @param priority Logcat 优先级，取 [Log] 的 `DEBUG`～`ERROR` 常量。
     * @param tag Logcat 标签。
     * @param message 日志正文。
     */
    fun println(
        priority: Int,
        tag: String,
        message: String,
    ) {
        runCatching {
            var start = 0
            while (start < message.length) {
                val end = chunkEnd(message, start)
                Log.println(priority, tag, message.substring(start, end))
                start = end
            }
        }
    }
}
