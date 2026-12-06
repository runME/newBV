package dev.frost819.newbv.biliapi.util

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream

/**
 * [BiliLogger] 的单元测试。
 *
 * 验证默认写标准输出并保留级别与异常上下文；接入其他输出目标后按级别分发；
 * 低于最低级别的日志被丢弃且不求值消息。
 */
class BiliLoggerTest {
    private lateinit var originalOut: PrintStream
    private lateinit var output: ByteArrayOutputStream

    /** 收到日志的测试目标：每条记成 "级别|标签|正文"。 */
    private class RecordingSink : BiliLogSink {
        val entries = mutableListOf<String>()

        override fun log(
            level: BiliLogLevel,
            tag: String,
            message: String,
        ) {
            entries += "${level.name}|$tag|$message"
        }
    }

    @BeforeEach
    fun setUp() {
        originalOut = System.out
        output = ByteArrayOutputStream()
        System.setOut(PrintStream(output))
        BiliLogger.resetSink()
        BiliLogger.minLevel = BiliLogLevel.Debug
    }

    @AfterEach
    fun tearDown() {
        System.setOut(originalOut)
        BiliLogger.resetSink()
        BiliLogger.minLevel = BiliLogLevel.Debug
    }

    @Test
    fun `console sink includes bili api tag and level`() {
        BiliLogger.info { "request started" }
        BiliLogger.warn { "fallback" }
        BiliLogger.debug { "signed url" }

        val text = output.toString()
        assertThat(text).contains("[bili-api][INFO] request started")
        assertThat(text).contains("[bili-api][WARN] fallback")
        assertThat(text).contains("[bili-api][DEBUG] signed url")
    }

    @Test
    fun `warn with throwable appends stack trace to the same line block`() {
        BiliLogger.warn(IllegalStateException("warn-broken")) { "warn with exception" }

        val text = output.toString()
        assertThat(text).contains("[bili-api][WARN] warn with exception")
        assertThat(text).contains("IllegalStateException: warn-broken")
    }

    @Test
    fun `error with throwable includes stack trace`() {
        BiliLogger.error(IllegalStateException("broken")) { "request failed" }

        val text = output.toString()
        assertThat(text).contains("[bili-api][ERROR] request failed")
        assertThat(text).contains("IllegalStateException: broken")
    }

    @Test
    fun `installed sink receives every level with the tag`() {
        val sink = RecordingSink()
        BiliLogger.installSink(sink)

        BiliLogger.debug { "d" }
        BiliLogger.info { "i" }
        BiliLogger.warn { "w" }
        BiliLogger.error { "e" }

        assertThat(sink.entries).containsExactly(
            "Debug|bili-api|d",
            "Info|bili-api|i",
            "Warn|bili-api|w",
            "Error|bili-api|e",
        )
        // 接入新目标后不再写标准输出
        assertThat(output.toString()).isEmpty()
    }

    @Test
    fun `logs below the minimum level are dropped without evaluating the message`() {
        val sink = RecordingSink()
        BiliLogger.installSink(sink)
        BiliLogger.minLevel = BiliLogLevel.Warn
        var evaluated = false

        BiliLogger.debug {
            evaluated = true
            "expensive detail"
        }
        BiliLogger.info { "info is dropped too" }
        BiliLogger.warn { "warn passes" }

        assertThat(evaluated).isFalse()
        assertThat(sink.entries).containsExactly("Warn|bili-api|warn passes")
    }

    @Test
    fun `logger does not throw when the sink throws`() {
        BiliLogger.installSink(BiliLogSink { _, _, _ -> error("sink broken") })

        BiliLogger.info { "safe" }
        BiliLogger.error(IllegalStateException("err")) { "safe error" }
    }

    @Test
    fun `installed sink receives the stack trace inside the message`() {
        val sink = RecordingSink()
        BiliLogger.installSink(sink)

        BiliLogger.error(IllegalStateException("broken")) { "request failed" }

        val message = sink.entries.single()
        assertThat(message).startsWith("Error|bili-api|request failed\n")
        assertThat(message).contains("IllegalStateException: broken")
    }
}
