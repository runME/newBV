package dev.frost819.newbv.app.diagnostics

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile

/**
 * [DiagnosticsBundle] 的单元测试。
 *
 * 验证 zip 的条目（清单、文本、附件）、条目名清洗、附件上限与清理；全部在临时目录里进行。
 */
class DiagnosticsBundleTest {
    private lateinit var tempDir: File
    private lateinit var outputDir: File

    @BeforeEach
    fun setUp() {
        tempDir = Files.createTempDirectory("diagnostics_bundle_test").toFile()
        outputDir = File(tempDir, "out")
    }

    @AfterEach
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun write(
        sections: List<DiagnosticsSection>,
        attachments: List<DiagnosticsAttachment> = emptyList(),
        fileName: String = "newbv_diagnostics_20260101-000000.zip",
    ): File =
        DiagnosticsBundle.write(
            outputDir = outputDir,
            fileName = fileName,
            header = "header line",
            sections = sections,
            attachments = attachments,
        )

    private fun entries(file: File): Map<String, String> =
        ZipFile(file).use { zip ->
            java.util.Collections.list(zip.entries()).associate { entry ->
                entry.name to zip.getInputStream(entry).bufferedReader().readText()
            }
        }

    @Test
    fun `write creates the manifest and one entry per section`() {
        val file = write(listOf(DiagnosticsSection("device", "d1"), DiagnosticsSection("app", "a1")))

        assertThat(file.exists()).isTrue()
        assertThat(file.name).isEqualTo("newbv_diagnostics_20260101-000000.zip")
        val entries = entries(file)
        assertThat(entries.keys).containsExactly("manifest.txt", "device.txt", "app.txt")
        assertThat(entries["device.txt"]).isEqualTo("d1")
        assertThat(entries["app.txt"]).isEqualTo("a1")
    }

    @Test
    fun `manifest lists the header, every entry with its size and the credential note`() {
        val file = write(listOf(DiagnosticsSection("device", "d1")))

        val manifest = entries(file).getValue("manifest.txt")
        assertThat(manifest).contains("header line")
        assertThat(manifest).contains("device.txt")
        assertThat(manifest).contains("2 B")
        assertThat(manifest).contains("SESSDATA")
    }

    @Test
    fun `write leaves no partial file behind and removes a previous bundle with the same name`() {
        val first = write(listOf(DiagnosticsSection("device", "first")))
        val second = write(listOf(DiagnosticsSection("device", "second")))

        assertThat(second).isEqualTo(first)
        assertThat(outputDir.listFiles { it.name.endsWith(".part") }).isEmpty()
        assertThat(entries(second).getValue("device.txt")).isEqualTo("second")
    }

    @Test
    fun `section names are sanitised and duplicates get a suffix`() {
        val file =
            write(
                listOf(
                    DiagnosticsSection("../../etc/passwd", "evil"),
                    DiagnosticsSection("dumps/display", "display text"),
                    DiagnosticsSection("device", "one"),
                    DiagnosticsSection("device", "two"),
                ),
            )

        val names = entries(file).keys
        // 路径穿越的段被丢掉，条目落在 zip 根目录，不可能指向包外的路径
        assertThat(names).contains("etc/passwd.txt")
        assertThat(names.none { it.startsWith("/") || it.split('/').any { segment -> segment == ".." } }).isTrue()
        assertThat(names).contains("dumps/display.txt")
        assertThat(names).containsAtLeast("device.txt", "device_2.txt")
    }

    @Test
    fun `attachments land under their directory and are redacted`() {
        val log = File(tempDir, "logs_manual_2026-01-01_10:00:00.log")
        log.writeText("Cookie: SESSDATA=secret123; bili_jct=tok\nline2\n")

        val file = write(emptyList(), listOf(DiagnosticsAttachment("logs", log), DiagnosticsAttachment("../x", log)))

        val entries = entries(file)
        // 文件名里的冒号在 zip 里不安全，换成下划线
        assertThat(entries.keys).contains("logs/logs_manual_2026-01-01_10_00_00.log")
        assertThat(
            entries.getValue("logs/logs_manual_2026-01-01_10_00_00.log"),
        ).isEqualTo("Cookie: SESSDATA=***; bili_jct=***\nline2\n")
        // 目录名里的路径穿越被压平，同一文件放两次得到两个条目
        assertThat(entries.keys).contains("x/logs_manual_2026-01-01_10_00_00.log")
    }

    @Test
    fun `section content is redacted and oversized sections are truncated with a note`() {
        val big = "x".repeat(DiagnosticsBundle.MAX_SECTION_CHARS + 100)
        val file = write(listOf(DiagnosticsSection("logcat", "Authorization: Bearer abc.def\n$big")))

        val text = entries(file).getValue("logcat.txt")
        assertThat(text).startsWith("Authorization: Bearer ***\n")
        assertThat(text.length).isLessThan(DiagnosticsBundle.MAX_SECTION_CHARS + 100)
        assertThat(text).contains("[truncated at ${DiagnosticsBundle.MAX_SECTION_CHARS} chars]")
        assertThat(entries(file).getValue("manifest.txt")).contains("truncated")
    }

    @Test
    fun `attachments above the size limit are skipped with a note`() {
        val log = File(tempDir, "logs_crash_2026-01-01_10-00-00.log")
        log.writeText("0123456789")

        val file =
            DiagnosticsBundle.write(
                outputDir = outputDir,
                fileName = "newbv_diagnostics_20260101-000000.zip",
                header = "",
                sections = emptyList(),
                attachments = listOf(DiagnosticsAttachment("logs", log)),
                maxAttachmentBytes = 5,
            )

        val entries = entries(file)
        assertThat(entries.getValue("logs/logs_crash_2026-01-01_10-00-00.log")).contains("skipped")
        assertThat(entries.getValue("manifest.txt")).contains("skipped: file larger than")
    }

    @Test
    fun `prune keeps the newest bundles and deletes the rest`() {
        val names = (1..5).map { "newbv_diagnostics_2026010$it-000000.zip" }
        names.forEachIndexed { index, name ->
            val file = write(emptyList(), fileName = name)
            file.setLastModified(1_000L * (index + 1))
        }
        val other = File(outputDir, "something-else.zip").apply { writeText("keep") }

        val deleted = DiagnosticsBundle.prune(outputDir, keep = 3)

        assertThat(deleted).isEqualTo(2)
        val remaining = outputDir.listFiles()?.map { it.name }?.sorted()
        assertThat(
            remaining,
        ).containsExactly(
            "newbv_diagnostics_20260103-000000.zip",
            "newbv_diagnostics_20260104-000000.zip",
            "newbv_diagnostics_20260105-000000.zip",
            "something-else.zip",
        )
    }

    @Test
    fun `safeEntryName replaces unsafe characters and never returns an empty name`() {
        assertThat(DiagnosticsBundle.safeEntryName("dumps/display.txt")).isEqualTo("dumps/display.txt")
        assertThat(DiagnosticsBundle.safeEntryName("..")).isEqualTo("_")
        assertThat(DiagnosticsBundle.safeEntryName("a b:c")).isEqualTo("a_b_c")
        assertThat(DiagnosticsBundle.safeEntryName("")).isEqualTo("_")
        assertThat(DiagnosticsBundle.safeEntryName("/leading/")).isEqualTo("leading")
    }

    @Test
    fun `formatSize uses B, KB and MB`() {
        assertThat(DiagnosticsBundle.formatSize(512)).isEqualTo("512 B")
        assertThat(DiagnosticsBundle.formatSize(2048)).isEqualTo("2.0 KB")
        assertThat(DiagnosticsBundle.formatSize(3L * 1024 * 1024)).isEqualTo("3.0 MB")
    }
}
