package dev.frost819.newbv.app.diagnostics

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.network.DiagnosticsBundleStore
import org.junit.jupiter.api.Test
import java.io.File
import java.util.Calendar
import java.util.TimeZone

/** [DiagnosticsCommands] 与 [DiagnosticsBundleStore] 命名规则的单元测试。 */
class DiagnosticsCommandsTest {
    @Test
    fun `run reads stdout and stderr of a short command`() {
        val output = DiagnosticsCommands.run(arrayOf("sh", "-c", "echo out; echo err 1>&2"), timeoutMillis = 5_000)

        assertThat(output).isEqualTo("out\nerr\n")
    }

    @Test
    fun `run returns null when the command does not exist`() {
        assertThat(DiagnosticsCommands.run(arrayOf("newbv-definitely-not-a-command"), timeoutMillis = 5_000)).isNull()
    }

    @Test
    fun `run kills a hanging command after the timeout and keeps what was printed`() {
        val started = System.currentTimeMillis()
        val output = DiagnosticsCommands.run(arrayOf("sh", "-c", "echo partial; sleep 30"), timeoutMillis = 500)

        assertThat(output).isEqualTo("partial\n")
        assertThat(System.currentTimeMillis() - started).isLessThan(10_000)
    }

    @Test
    fun `run truncates output at maxChars`() {
        val output =
            DiagnosticsCommands.run(
                arrayOf("sh", "-c", "head -c 100000 /dev/zero | tr '\\0' a"),
                timeoutMillis = 5_000,
                maxChars = 1_000,
            )

        assertThat(output).isNotNull()
        assertThat(output!!.length).isLessThan(1_100)
        assertThat(output).contains("[truncated at 1000 chars]")
    }

    @Test
    fun `sanitizeGetProp masks serial numbers and mac addresses but keeps other keys`() {
        val props =
            """
            [ro.product.model]: [MIBOX4]
            [ro.serialno]: [abc123]
            [ro.boot.serialno]: [xyz]
            [ro.boot.wifimacaddr]: [aa:bb:cc:dd:ee:ff]
            [persist.sys.timezone]: [Asia/Shanghai]
            [ro.build.version.sdk]: [28]
            not a prop line
            """.trimIndent()

        val sanitized = DiagnosticsCommands.sanitizeGetProp(props)

        assertThat(sanitized).contains("[ro.product.model]: [MIBOX4]")
        assertThat(sanitized).contains("[ro.serialno]: [***]")
        assertThat(sanitized).contains("[ro.boot.serialno]: [***]")
        assertThat(sanitized).contains("[ro.boot.wifimacaddr]: [***]")
        assertThat(sanitized).contains("[persist.sys.timezone]: [Asia/Shanghai]")
        assertThat(sanitized).contains("[ro.build.version.sdk]: [28]")
        assertThat(sanitized).contains("not a prop line")
        assertThat(sanitized).doesNotContain("abc123")
    }

    @Test
    fun `bundle file names follow the pattern and reject anything else`() {
        assertThat(DiagnosticsBundleStore.isBundleFileName("newbv_diagnostics_20260101-010203.zip")).isTrue()
        // 同一秒内再生成一份时的序号后缀
        assertThat(DiagnosticsBundleStore.isBundleFileName("newbv_diagnostics_20260101-010203_2.zip")).isTrue()

        val rejected =
            listOf(
                "newbv_diagnostics_20260101-010203.zip.part",
                "logs_manual_2026-01-01_10:00:00.log",
                "newbv_diagnostics_20260101-010203.zip/../x",
                "../newbv_diagnostics_20260101-010203.zip",
                "newbv_diagnostics_abc.zip",
                "newbv_diagnostics_20260101_010203.zip",
                "newbv_diagnostics_20260101-010203.zip/",
            )
        rejected.forEach { assertThat(DiagnosticsBundleStore.isBundleFileName(it)).isFalse() }
    }

    @Test
    fun `fileNameFor formats the local time as yyyyMMdd-HHmmss`() {
        val calendar = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"))
        calendar.set(2026, Calendar.JANUARY, 2, 3, 4, 5)

        val name = DiagnosticsBundleStore.fileNameFor(calendar.time)

        assertThat(DiagnosticsBundleStore.isBundleFileName(name)).isTrue()
        assertThat(name).startsWith(DiagnosticsBundleStore.FILE_PREFIX)
        assertThat(name).endsWith(".zip")
        assertThat(
            name.removePrefix(DiagnosticsBundleStore.FILE_PREFIX).removeSuffix(".zip"),
        ).matches("[0-9]{8}-[0-9]{6}")
    }

    @Test
    fun `bundle name has no path separators so the download route can map it to a file`() {
        val name = DiagnosticsBundleStore.fileNameFor(java.util.Date())

        assertThat(File(name).parent).isNull()
    }
}
