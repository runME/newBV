package dev.frost819.newbv.app.diagnostics

import java.util.Timer
import java.util.TimerTask

/**
 * 诊断包要跑的子进程工具（getprop / ping）。纯 JVM，不依赖 Android，便于单测。
 *
 * Android 上 `Process.destroy()` 就是 SIGKILL，不需要 API 26 才有的 `destroyForcibly()`。
 */
internal object DiagnosticsCommands {
    /** 单条命令输出的字符上限：getprop 在某些 ROM 上能吐出很长。 */
    internal const val DEFAULT_MAX_CHARS = 256 * 1024

    /** getprop 里不该离开设备的键：序列号、MAC 地址。值换成 `***`，键名保留。 */
    private val SENSITIVE_PROP_KEYS = listOf("serial", "mac")

    /**
     * 执行命令并读完标准输出与标准错误。
     *
     * 超过 [timeoutMillis] 还没结束就杀掉进程，返回已读到的部分；启动失败返回 null。
     * 阻塞调用，须在后台线程执行。
     *
     * @param command 命令与参数
     * @param timeoutMillis 超时（毫秒）
     * @param maxChars 最多读多少字符，超出的截掉并在结尾注明
     * @return 输出文本；命令跑不起来时为 null
     */
    fun run(
        command: Array<String>,
        timeoutMillis: Long,
        maxChars: Int = DEFAULT_MAX_CHARS,
    ): String? =
        runCatching {
            val process = ProcessBuilder(command.toList()).redirectErrorStream(true).start()
            val killer = Timer("newbv-diagnostics-killer", true)
            killer.schedule(
                object : TimerTask() {
                    override fun run() {
                        process.destroy()
                    }
                },
                timeoutMillis,
            )
            try {
                val builder = StringBuilder()
                process.inputStream.bufferedReader().use { reader ->
                    val buffer = CharArray(8192)
                    while (builder.length < maxChars) {
                        val read = reader.read(buffer)
                        if (read < 0) break
                        builder.append(buffer, 0, minOf(read, maxChars - builder.length))
                    }
                }
                if (builder.length >= maxChars) {
                    // 不再读之后进程可能卡在写管道上：直接结束它，别等
                    process.destroy()
                    builder.append("\n[truncated at ").append(maxChars).append(" chars]\n")
                }
                process.waitFor()
                builder.toString()
            } finally {
                killer.cancel()
                process.destroy()
            }
        }.getOrNull()

    /**
     * 把 `getprop` 输出里的序列号、MAC 地址换成 `***`。
     *
     * `getprop` 的格式是 `[key]: [value]`，按行处理；没有设备也可以直接用样例文本测试。
     *
     * @param text getprop 的原始输出
     * @return 脱敏后的文本
     */
    fun sanitizeGetProp(text: String): String =
        text
            .lineSequence()
            .map { line ->
                val match = PROP_LINE.matchEntire(line) ?: return@map line
                val key = match.groupValues[1]
                if (SENSITIVE_PROP_KEYS.any { key.contains(it, ignoreCase = true) }) {
                    "[$key]: [***]"
                } else {
                    line
                }
            }.joinToString("\n")

    private val PROP_LINE = Regex("""\[([^]]*)]: \[(.*)]""")
}
