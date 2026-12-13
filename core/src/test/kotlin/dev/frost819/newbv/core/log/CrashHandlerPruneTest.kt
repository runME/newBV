package dev.frost819.newbv.core.log

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * [pruneLogFiles] 与 [createRotatedLog] 的单元测试。
 *
 * 崩溃日志每份都带着上万行 logcat，崩溃循环时会把内部存储写满：写完新的一份之后只留最新的几份。
 */
class CrashHandlerPruneTest {
    private lateinit var logDir: File

    @BeforeEach
    fun setUp() {
        logDir = createTempDirectory(prefix = "crash_logs_test").toFile()
    }

    @AfterEach
    fun tearDown() {
        logDir.deleteRecursively()
    }

    @Test
    fun `keeps the newest logs of the kind and deletes the older ones`() {
        // Given: 比上限多两份崩溃日志，外加一份手动日志（另一种，不该动）
        val kept = CrashHandler.MAX_LOGS_PER_KIND
        val logs = (1..kept + 2).map { index -> logFile(CrashHandler.CRASH_LOG_PREFIX, index) }
        val manual = logFile(CrashHandler.MANUAL_LOG_PREFIX, 1)

        // When
        val deleted = pruneLogFiles(logDir, CrashHandler.CRASH_LOG_PREFIX, kept)

        // Then: 最旧的两份被删
        assertThat(deleted).isEqualTo(2)
        assertThat(logs.filter { it.exists() }).containsExactlyElementsIn(logs.drop(2)).inOrder()
        assertThat(manual.exists()).isTrue()
    }

    @Test
    fun `does not delete anything when there are not more logs than the limit`() {
        val logs = (1..CrashHandler.MAX_LOGS_PER_KIND).map { index -> logFile(CrashHandler.CRASH_LOG_PREFIX, index) }

        val deleted = pruneLogFiles(logDir, CrashHandler.CRASH_LOG_PREFIX, CrashHandler.MAX_LOGS_PER_KIND)

        assertThat(deleted).isEqualTo(0)
        assertThat(logs.all { it.exists() }).isTrue()
    }

    @Test
    fun `missing log directory is not an error`() {
        assertThat(pruneLogFiles(File(logDir, "missing"), CrashHandler.CRASH_LOG_PREFIX, 10)).isEqualTo(0)
    }

    @Test
    fun `new log is written into and rotates its kind`() {
        // Given: 崩溃日志已经有上限那么多份，再写新的一份
        val logs = (1..CrashHandler.MAX_LOGS_PER_KIND).map { index -> logFile(CrashHandler.CRASH_LOG_PREFIX, index) }
        val written = mutableListOf<File>()

        // When
        val file =
            createRotatedLog(logDir, "logs_crash_new.log", CrashHandler.CRASH_LOG_PREFIX) { logFile ->
                written.add(logFile)
                logFile.appendText("log")
            }

        // Then: 写入的是新建的那一份；超出了上限，最旧的一份被删
        assertThat(written).containsExactly(file)
        assertThat(file.readText()).isEqualTo("log")
        assertThat(logs.first().exists()).isFalse()
        assertThat(logs.drop(1).all { it.exists() }).isTrue()
    }

    @Test
    fun `new log still rotates its kind when writing fails`() {
        val logs =
            (1..CrashHandler.MAX_LOGS_PER_KIND + 1).map { index ->
                logFile(CrashHandler.CRASH_LOG_PREFIX, index)
            }

        // When: 写入途中出错
        val error =
            runCatching {
                createRotatedLog(logDir, "logs_crash_new.log", CrashHandler.CRASH_LOG_PREFIX) {
                    throw IllegalStateException("disk full")
                }
            }.exceptionOrNull()

        // Then: 异常原样传出，轮转照做（已有上限加一份，加上新的共超两份）
        assertThat(error).isInstanceOf(IllegalStateException::class.java)
        assertThat(logs.take(2).none { it.exists() }).isTrue()
        assertThat(logs.drop(2).all { it.exists() }).isTrue()
    }

    /** 建一份日志文件，[index] 越大修改时间越新。 */
    private fun logFile(
        prefix: String,
        index: Int,
    ): File =
        File(logDir, "${prefix}_2026-01-01_00:00:${"%02d".format(index)}.log").apply {
            writeText("log")
            setLastModified(BASE_MILLIS + index * 60_000L)
        }

    private companion object {
        /** 修改时间的起点（毫秒）。 */
        const val BASE_MILLIS = 1_700_000_000_000L
    }
}
