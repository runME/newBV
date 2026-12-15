package dev.frost819.newbv.app.diagnostics

import androidx.media3.common.C
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** [FormatSupportReport] 的单元测试：能力位到标签的映射与矩阵排版。 */
class FormatSupportReportTest {
    @Test
    fun `supportLabel maps the format support bits`() {
        assertThat(FormatSupportReport.supportLabel(C.FORMAT_HANDLED)).isEqualTo("handled")
        assertThat(FormatSupportReport.supportLabel(C.FORMAT_EXCEEDS_CAPABILITIES)).isEqualTo("exceeds")
        assertThat(FormatSupportReport.supportLabel(C.FORMAT_UNSUPPORTED_SUBTYPE)).isEqualTo("unsupported-subtype")
        assertThat(FormatSupportReport.supportLabel(C.FORMAT_UNSUPPORTED_TYPE)).isEqualTo("unsupported-type")
        assertThat(FormatSupportReport.supportLabel(-1)).isEqualTo("unknown")
    }

    @Test
    fun `supportLabel ignores the adaptive and secure bits`() {
        val handledWithFlags = C.FORMAT_HANDLED or (1 shl 4) or (1 shl 5)

        assertThat(FormatSupportReport.supportLabel(handledWithFlags)).isEqualTo("handled")
    }

    @Test
    fun `specs cover the codecs bilibili serves`() {
        val mimes = FormatSupportReport.SPECS.map { it.mime }.toSet()

        assertThat(mimes).containsExactly("video/avc", "video/hevc", "video/av01", "video/dolby-vision")
        assertThat(FormatSupportReport.SPECS.map { it.label }).contains("HEVC 4K30")
        assertThat(FormatSupportReport.SPECS.any { it.width == 3840 && it.height == 2160 }).isTrue()
    }

    @Test
    fun `format prints one line per spec with hw and sw results`() {
        val report =
            FormatSupportReport.format(
                hardwareSupport = { spec ->
                    if (spec.mime ==
                        "video/hevc"
                    ) {
                        C.FORMAT_HANDLED
                    } else {
                        C.FORMAT_UNSUPPORTED_TYPE
                    }
                },
                softwareSupport = { C.FORMAT_EXCEEDS_CAPABILITIES },
            )

        val lines =
            report.lines().filter {
                it.startsWith("AVC") ||
                    it.startsWith("HEVC") ||
                    it.startsWith("AV1") ||
                    it.startsWith("Dolby")
            }
        assertThat(lines).hasSize(FormatSupportReport.SPECS.size)
        val hevcLine = lines.first { it.startsWith("HEVC 4K30 ") }
        assertThat(hevcLine).contains("hev1.1.6.L153.90")
        assertThat(hevcLine).contains("3840x2160@30")
        assertThat(hevcLine).contains("hw: handled")
        assertThat(hevcLine).contains("sw: exceeds")
        assertThat(lines.first { it.startsWith("AVC 1080p60") }).contains("hw: unsupported-type")
        assertThat(report).contains("Legend:")
    }
}
