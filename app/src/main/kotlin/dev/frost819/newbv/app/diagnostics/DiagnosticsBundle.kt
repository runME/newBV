package dev.frost819.newbv.app.diagnostics

import dev.frost819.newbv.app.network.DiagnosticsBundleStore
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 诊断包里的一份文本报告，写成 zip 里的 `<name>.txt`。 */
internal data class DiagnosticsSection(
    val name: String,
    val content: String,
)

/**
 * 诊断包里原样收录的文件（已有的手动 / 崩溃日志）。
 *
 * @property directory zip 里的子目录名，如 `logs`；真正的条目名由 [DiagnosticsBundle] 拼出，不信任外部路径
 * @property file 要收录的文件
 */
internal data class DiagnosticsAttachment(
    val directory: String,
    val file: File,
)

/**
 * 诊断包（zip）写入器。纯 JVM，不依赖 Android，便于单测。
 *
 * 所有文本在写入前都经过 [DiagnosticsRedactor.redact]：logcat、getprop 里不该有凭证，
 * 但这里是最后一道闸。条目名只允许 `[A-Za-z0-9_.-]`，其它字符一律替换，防止把路径穿越写进包里。
 */
internal object DiagnosticsBundle {
    /** 清单文件名：生成时刻、应用与设备概要、各条目大小。 */
    const val MANIFEST_NAME = "manifest.txt"

    /** 单个文本条目允许的最大字符数：输出再大也不该把包撑爆。 */
    internal const val MAX_SECTION_CHARS = 512 * 1024

    /** 单个附件允许的最大字节数：超出的跳过并在清单里注明（用户仍可在日志页单独下载）。 */
    internal const val MAX_ATTACHMENT_BYTES = 8L * 1024 * 1024

    /** 条目名里允许的字符：字母、数字、`_ . -` 和一级 `/`；其余一律替换。 */
    private val UNSAFE_CHARS = Regex("[^A-Za-z0-9_./-]")

    /**
     * 写出诊断包。
     *
     * 先写到同目录的临时文件，写完再改名：被 [dev.frost819.newbv.app.network.HttpServer]
     * 列出来、下载走的一定是写完整的包。
     *
     * @param outputDir 输出目录（不存在会创建）
     * @param fileName 目标文件名，如 [DiagnosticsBundleStore.fileNameFor] 的结果
     * @param header 清单开头的一段说明（生成时刻、应用与设备概要）
     * @param sections 文本报告，条目名为 `<name>.txt`
     * @param attachments 原样收录的文件，条目名为 `<directory>/<文件名>`
     * @param maxAttachmentBytes 单个附件的字节上限，超出的跳过并在清单里注明；测试可调小
     * @return 写好的 zip
     * @throws IOException 目录建不出来、目标文件替换不了或写盘失败
     */
    fun write(
        outputDir: File,
        fileName: String,
        header: String,
        sections: List<DiagnosticsSection>,
        attachments: List<DiagnosticsAttachment>,
        maxAttachmentBytes: Long = MAX_ATTACHMENT_BYTES,
    ): File {
        if (!outputDir.exists() && !outputDir.mkdirs() && !outputDir.isDirectory) {
            throw IOException("cannot create ${outputDir.absolutePath}")
        }
        val target = File(outputDir, fileName)
        val temp = File(outputDir, "$fileName.part")
        val usedNames = mutableSetOf<String>()
        val entries = mutableListOf<Entry>()

        sections.forEach { section ->
            val entryName = uniqueName(usedNames, safeEntryName(section.name) + ".txt")
            val text = DiagnosticsRedactor.redact(section.content)
            val truncated = text.take(MAX_SECTION_CHARS)
            var content = truncated
            val note =
                if (truncated.length < text.length) {
                    content += "\n[truncated at $MAX_SECTION_CHARS chars]\n"
                    "truncated: content longer than $MAX_SECTION_CHARS chars"
                } else {
                    null
                }
            entries += Entry(entryName, content, note)
        }
        attachments.forEach { attachment ->
            val file = attachment.file
            val entryName = uniqueName(usedNames, "${safeEntryName(attachment.directory)}/${safeEntryName(file.name)}")
            if (file.length() > maxAttachmentBytes) {
                val reason = "skipped: file larger than ${formatSize(maxAttachmentBytes)}"
                entries += Entry(entryName, "$reason\n", reason)
            } else {
                // 日志文件本来就是给用户下载的，这里只过一遍脱敏，不改内容
                entries += Entry(entryName, DiagnosticsRedactor.redact(file.readText()), null)
            }
        }

        try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(temp))).use { zip ->
                putText(zip, MANIFEST_NAME, buildManifest(header, entries))
                entries.forEach { entry -> putText(zip, entry.name, entry.text) }
            }
            if (target.exists() && !target.delete()) {
                throw IOException("cannot replace $fileName")
            }
            if (!temp.renameTo(target)) {
                throw IOException("cannot rename $fileName.part to $fileName")
            }
            return target
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    /**
     * 只保留最新的 [keep] 份诊断包，其余删除。
     *
     * @param outputDir 输出目录
     * @param keep 保留的份数
     * @return 删除的文件数
     */
    fun prune(
        outputDir: File,
        keep: Int,
    ): Int {
        val files =
            outputDir.listFiles { file -> DiagnosticsBundleStore.isBundleFileName(file.name) }
                ?: return 0
        return files
            .sortedByDescending { it.lastModified() }
            .drop(keep)
            .count { it.delete() }
    }

    /**
     * 把任意名字压成安全的 zip 条目名：非法字符替换为 `_`，`/` 只在中间保留，
     * 每一段去掉首尾的点、下划线和空白，空的与 `..` 的段直接丢掉。
     *
     * @return 安全的名字，如 `dumps/display.txt`；压完为空时返回 `_`
     */
    internal fun safeEntryName(name: String): String =
        UNSAFE_CHARS
            .replace(name, "_")
            .split('/')
            .map { segment -> segment.trim('.', '_', ' ') }
            .filter { it.isNotEmpty() && it != ".." }
            .joinToString("/")
            .ifEmpty { "_" }

    private fun uniqueName(
        used: MutableSet<String>,
        name: String,
    ): String {
        var candidate = name
        var index = 2
        while (!used.add(candidate)) {
            val dot = name.lastIndexOf('.')
            candidate = if (dot > 0) "${name.substring(0, dot)}_$index${name.substring(dot)}" else "${name}_$index"
            index++
        }
        return candidate
    }

    private fun buildManifest(
        header: String,
        entries: List<Entry>,
    ): String {
        val writer = StringBuilder()
        writer.append(DiagnosticsRedactor.redact(header).trimEnd()).append('\n')
        if (header.isNotBlank()) writer.append('\n')
        writer.append("Entries:").append('\n')
        entries.forEach { entry ->
            val size = "${entry.text.toByteArray(Charsets.UTF_8).size.toLong().let(::formatSize)}"
            writer
                .append("  ")
                .append(entry.name.padEnd(48))
                .append(size)
                .append('\n')
            entry.note?.let { writer.append("    ").append(it).append('\n') }
        }
        writer.append('\n')
        writer.append("Notes: 登录凭证（SESSDATA、bili_jct、access_token 等）不包含在内；日志里可能有账号标识与观看记录。\n")
        return writer.toString()
    }

    private fun putText(
        zip: ZipOutputStream,
        name: String,
        text: String,
    ) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(text.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    /** 文件大小按 B / KB / MB 格式化，清单与界面共用。 */
    internal fun formatSize(bytes: Long): String =
        when {
            bytes >= 1024L * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
            bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            else -> "$bytes B"
        }

    private class Entry(
        val name: String,
        val text: String,
        val note: String?,
    )
}
