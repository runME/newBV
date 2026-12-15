package dev.frost819.newbv.app.diagnostics

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.network.DiagnosticsBundleStore
import dev.frost819.newbv.core.log.CrashHandler
import okhttp3.OkHttpClient
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipFile

/**
 * [DiagnosticsCollector] 在真机上的端到端用例：生成一份诊断包，核对条目齐全、关键内容在、凭证与序列号不在。
 *
 * 网络探测依赖设备当时的网络，只断言条目存在，不断言具体结果。
 */
@RunWith(AndroidJUnit4::class)
class DiagnosticsCollectorTest {
    private lateinit var context: Context
    private lateinit var outputDir: File
    private lateinit var collector: DiagnosticsCollector

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        outputDir = File(context.cacheDir, "diagnostics-test")
        outputDir.deleteRecursively()
        collector =
            DiagnosticsCollector(
                context = context,
                crashHandler = CrashHandler(context),
                outputDir = outputDir,
                playerHttpClient = OkHttpClient(),
            )
    }

    @Test
    fun createWritesEverySectionAndTheManifest() {
        val bundle = collector.create()

        assertThat(bundle).isNotNull()
        assertThat(DiagnosticsBundleStore.isBundleFileName(bundle!!.name)).isTrue()
        val entries = readEntries(bundle)
        assertThat(entries.keys).containsAtLeast(
            "manifest.txt",
            "device.txt",
            "app.txt",
            "codecs.txt",
            "format_support.txt",
            "network.txt",
            "logcat.txt",
            "getprop.txt",
        )
        assertThat(entries.getValue("manifest.txt")).contains("new BV 诊断包")
        assertThat(entries.getValue("device.txt")).contains("Model")
        assertThat(entries.getValue("device.txt")).contains("Process memory: pss")
        assertThat(entries.getValue("app.txt")).contains("Package")
        assertThat(entries.getValue("app.txt")).contains("SDK range")
        assertThat(entries.getValue("app.txt")).contains("Signing cert")
        assertThat(entries.getValue("network.txt")).contains("Probes")
        assertThat(entries.getValue("format_support.txt")).contains("HEVC 4K30")
    }

    @Test
    fun sectionsNeverFailHard() {
        val entries = readEntries(collector.create()!!)

        entries.filterKeys { it.endsWith(".txt") && it != "manifest.txt" }.values.forEach { text ->
            assertThat(text).doesNotContain("failed: ")
        }
        val props = entries.getValue("getprop.txt")
        assertThat(props).contains("ro.product.model")
        // 序列号与 MAC 不离开设备：凡键名带 serial / mac 的行，值都被遮掉
        props
            .lines()
            .filter { it.contains("serial", ignoreCase = true) || it.contains("mac", ignoreCase = true) }
            .forEach { assertThat(it).endsWith(": [***]") }
    }

    @Test
    fun listAndPruneKeepOnlyTheNewestBundles() {
        repeat(4) { assertThat(collector.create()).isNotNull() }

        val remaining = collector.list()
        assertThat(remaining).hasSize(3)
        assertThat(remaining.map { it.name }.toSet()).hasSize(3)
        // list() 按修改时间降序：File 的自然顺序是按路径字典序，不能拿它比
        val modified = remaining.map { it.lastModified() }
        assertThat(modified).isEqualTo(modified.sortedDescending())
        outputDir.deleteRecursively()
    }

    private fun readEntries(file: File): Map<String, String> =
        ZipFile(file).use { zip ->
            zip
                .entries()
                .asSequence()
                .associate { entry -> entry.name to zip.getInputStream(entry).bufferedReader().readText() }
        }
}
