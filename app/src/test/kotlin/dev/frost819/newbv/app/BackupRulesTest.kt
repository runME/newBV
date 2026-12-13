package dev.frost819.newbv.app

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 备份规则的单元测试。
 *
 * 偏好文件里有 SESSDATA、access_token 等登录凭证，账号表里有各账号的完整凭证：
 * 云备份、设备迁移都不能带上它们。规则分散在两份资源文件里（Android 11 及以下一份、12 及以上一份），
 * 这里核对两份文件里的每一类备份都把它们排除在外，并且清单确实引用了这两份文件。
 *
 * 用例直接读源码目录里的文件（工作目录是模块目录）。规则文件不是单测任务的输入：只改了规则文件时
 * Gradle 认为任务没变、不会重跑本用例，要加 `--rerun`（CI 上每次都是全新运行，不受影响）。
 */
class BackupRulesTest {
    @Test
    fun `preferences with credentials, the account table and crash logs stay out of every kind of backup`() {
        // Given: 每个备份类别里被排除的 (domain, path)
        val excluded = backupSections().mapValues { (_, elements) -> elements.map { it.domain to it.path }.toSet() }

        // Then
        assertThat(excluded.keys).containsExactly("full-backup-content", "cloud-backup", "device-transfer")
        val expected = setOf("file" to "datastore/Settings.preferences_pb", "database" to ".", "file" to "crash_logs")
        excluded.values.forEach { assertThat(it).isEqualTo(expected) }
    }

    @Test
    fun `backup rules do not include anything explicitly`() {
        // 只写 exclude、不写 include：一旦写了 include，没被点名的东西全部不备份
        assertThat(backupSections().values.flatten().filter { it.tagName == "include" }).isEmpty()
    }

    @Test
    fun `manifest points at both rule files`() {
        val manifest = read("src/main/AndroidManifest.xml")
        assertThat(manifest).contains("android:fullBackupContent=\"@xml/backup_rules\"")
        assertThat(manifest).contains("android:dataExtractionRules=\"@xml/data_extraction_rules\"")
    }

    /** 两份规则文件里的备份类别及其下的规则元素。 */
    private fun backupSections(): Map<String, List<Element>> {
        val sections = mutableMapOf<String, List<Element>>()
        // Android 11 及以下
        parse("src/main/res/xml/backup_rules.xml").documentElement.let { root ->
            sections[root.tagName] = root.childElements().toList()
        }
        // Android 12 及以上
        parse("src/main/res/xml/data_extraction_rules.xml").documentElement.let { root ->
            root.childElements().forEach { section -> sections[section.tagName] = section.childElements().toList() }
        }
        return sections
    }

    private fun parse(relativePath: String): org.w3c.dom.Document =
        DocumentBuilderFactory
            .newInstance()
            .newDocumentBuilder()
            .parse(resource(relativePath))

    private fun resource(relativePath: String): File {
        // 单元测试的工作目录是模块目录（app/）
        val file = File(relativePath)
        check(file.isFile) { "找不到 $relativePath（工作目录 ${System.getProperty("user.dir")}）" }
        return file
    }

    private fun read(relativePath: String): String = resource(relativePath).readText()

    private fun Element.childElements(): List<Element> =
        (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>()

    private val Element.domain: String get() = getAttribute("domain")

    private val Element.path: String get() = getAttribute("path")
}
