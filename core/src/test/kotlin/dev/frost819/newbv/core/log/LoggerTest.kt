package dev.frost819.newbv.core.log

import android.util.Log
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * [AndroidLogger] 与 [Loggers] 的单元测试。
 *
 * 通过 mockkStatic 拦截 [android.util.Log] 的静态方法，
 * 验证各日志级别调用时传入了正确的 priority、tag 和消息内容。
 */
class LoggerTest {
    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.println(any(), any(), any()) } returns 0
        every { Log.getStackTraceString(any()) } returns "stack-trace"
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    @Test
    fun `debug calls Log println with DEBUG priority`() {
        val logger = Loggers.get("TestTag")

        logger.debug { "debug msg" }

        verify { Log.println(Log.DEBUG, "TestTag", "debug msg") }
    }

    @Test
    fun `info calls Log println with INFO priority`() {
        val logger = Loggers.get("TestTag")

        logger.info { "info msg" }

        verify { Log.println(Log.INFO, "TestTag", "info msg") }
    }

    @Test
    fun `warn calls Log println with WARN priority`() {
        val logger = Loggers.get("TestTag")

        logger.warn { "warn msg" }

        verify { Log.println(Log.WARN, "TestTag", "warn msg") }
    }

    @Test
    fun `warn with throwable appends stack trace`() {
        val logger = Loggers.get("TestTag")
        val exception = IllegalStateException("boom")

        logger.warn(exception) { "warn msg" }

        verify { Log.println(Log.WARN, "TestTag", "warn msg\nstack-trace") }
    }

    @Test
    fun `error calls Log println with ERROR priority`() {
        val logger = Loggers.get("TestTag")

        logger.error { "error msg" }

        verify { Log.println(Log.ERROR, "TestTag", "error msg") }
    }

    @Test
    fun `error with throwable appends stack trace`() {
        val logger = Loggers.get("TestTag")
        val exception = RuntimeException("fail")

        logger.error(exception) { "error msg" }

        verify { Log.println(Log.ERROR, "TestTag", "error msg\nstack-trace") }
    }

    @Test
    fun `Loggers returns same tag on multiple calls`() {
        val logger1 = Loggers.get("TagA")
        val logger2 = Loggers.get("TagA")

        logger1.info { "first" }
        logger2.info { "second" }

        verify(exactly = 1) { Log.println(Log.INFO, "TagA", "first") }
        verify(exactly = 1) { Log.println(Log.INFO, "TagA", "second") }
    }

    @Test
    fun `message lambda is evaluated only when the log is written`() {
        val logger = Loggers.get("TestTag")
        var evaluated = false

        every { Log.println(any(), any(), any()) } throws RuntimeException("mock failure")

        logger.info {
            evaluated = true
            "should not be used"
        }

        assertThat(evaluated).isTrue()
    }

    @Test
    fun `logger does not throw when Log throws`() {
        val logger = Loggers.get("TestTag")
        every { Log.println(any(), any(), any()) } throws RuntimeException("mock failure")

        logger.info { "safe" }
        logger.error(RuntimeException("err")) { "safe error" }
    }

    @Test
    fun `long message is split into chunks under the logcat limit`() {
        val logger = Loggers.get("TestTag")
        val message = "x".repeat(9_000)
        val chunks = mutableListOf<String>()
        every { Log.println(any(), any(), capture(chunks)) } returns 0

        logger.info { message }

        assertThat(chunks.size).isAtLeast(3)
        assertThat(chunks.all { it.toByteArray(Charsets.UTF_8).size <= MAX_CHUNK_BYTES }).isTrue()
        assertThat(chunks.joinToString("")).isEqualTo(message)
        assertThat(chunks.none { it.isEmpty() }).isTrue()
    }

    @Test
    fun `long message is split at line breaks so the stack trace tail survives`() {
        val logger = Loggers.get("TestTag")
        val message = List(200) { "at com.example.Frame.method(Frame.kt:1)" }.joinToString("\n")
        val chunks = mutableListOf<String>()
        every { Log.println(any(), any(), capture(chunks)) } returns 0

        logger.error(IllegalStateException("boom")) { "failed\n$message" }

        assertThat(chunks.size).isAtLeast(2)
        // 除最后一段外都在换行处断开，堆栈的每一行都保持完整
        assertThat(chunks.dropLast(1).all { it.endsWith("\n") }).isTrue()
        assertThat(chunks.joinToString("")).isEqualTo("failed\n$message\nstack-trace")
    }

    @Test
    fun `multibyte message chunks stay under the logcat byte limit`() {
        val logger = Loggers.get("TestTag")
        // 每个汉字 3 字节：按字符数切片会超出 Logcat 的字节上限
        val message = "中".repeat(4_000)
        val chunks = mutableListOf<String>()
        every { Log.println(any(), any(), capture(chunks)) } returns 0

        logger.warn { message }

        assertThat(chunks.size).isAtLeast(4)
        assertThat(chunks.all { it.toByteArray(Charsets.UTF_8).size <= MAX_CHUNK_BYTES }).isTrue()
        assertThat(chunks.joinToString("")).isEqualTo(message)
    }

    @Test
    fun `empty message prints nothing`() {
        val logger = Loggers.get("TestTag")

        logger.info { "" }

        verify(exactly = 0) { Log.println(any(), any(), any()) }
    }

    companion object {
        private const val MAX_CHUNK_BYTES = 3_800
    }
}
