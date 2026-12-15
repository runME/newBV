package dev.frost819.newbv.app.diagnostics

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.util.CodecInfoData
import dev.frost819.newbv.app.util.CodecMedia
import dev.frost819.newbv.app.util.CodecMode
import dev.frost819.newbv.app.util.CodecType
import org.junit.jupiter.api.Test

/** [CodecReport] 的单元测试。帧率区间依赖 android.util.Range，留给插桩测试覆盖。 */
class CodecReportTest {
    private fun codec(
        name: String,
        type: CodecType,
        media: CodecMedia,
        mode: CodecMode = CodecMode.Hardware,
        maxInstances: Int? = 4,
        videoBitrate: IntRange? = 64_000..20_000_000,
        audioBitrate: IntRange? = null,
        frameRate: IntRange? = 10..60,
    ): CodecInfoData =
        CodecInfoData(
            name = name,
            mimeType = if (media == CodecMedia.Video) "video/hevc" else "audio/mp4a-latm",
            type = type,
            mode = mode,
            media = media,
            maxSupportedInstances = maxInstances,
            colorFormats = if (media == CodecMedia.Video) listOf(19, 2130708361) else emptyList(),
            audioBitrateRange = audioBitrate,
            videoBitrateRange = videoBitrate,
            videoFrame = frameRate,
            supportedFrameRates = emptyList(),
            achievableFrameRates = emptyList(),
        )

    @Test
    fun `format orders decoders before encoders and video before audio`() {
        val report =
            CodecReport.format(
                listOf(
                    codec(
                        "c2.android.aac.encoder",
                        CodecType.Encoder,
                        CodecMedia.Audio,
                        CodecMode.Software,
                        audioBitrate =
                            8_000..512_000,
                    ),
                    codec("OMX.google.hevc.encoder", CodecType.Encoder, CodecMedia.Video, CodecMode.Software),
                    codec(
                        "OMX.MTK.AUDIO.DECODER.AAC",
                        CodecType.Decoder,
                        CodecMedia.Audio,
                        audioBitrate =
                            8_000..960_000,
                    ),
                    codec("OMX.MTK.VIDEO.DECODER.HEVC", CodecType.Decoder, CodecMedia.Video),
                ),
            )

        val lines = report.lines()
        val hevc = lines.indexOfFirst { it.startsWith("[Decoder/Video/Hardware] OMX.MTK.VIDEO.DECODER.HEVC") }
        val aac = lines.indexOfFirst { it.startsWith("[Decoder/Audio/Hardware] OMX.MTK.AUDIO.DECODER.AAC") }
        val hevcEncoder = lines.indexOfFirst { it.startsWith("[Encoder/Video/Software] OMX.google.hevc.encoder") }
        val aacEncoder = lines.indexOfFirst { it.startsWith("[Encoder/Audio/Software] c2.android.aac.encoder") }
        assertThat(hevc).isLessThan(aac)
        assertThat(aac).isLessThan(hevcEncoder)
        assertThat(hevcEncoder).isLessThan(aacEncoder)
        assertThat(report).contains("Total: 4 codecs")
    }

    @Test
    fun `format lists the fields shown on the codec screen`() {
        val report =
            CodecReport.format(
                listOf(codec("OMX.MTK.VIDEO.DECODER.HEVC", CodecType.Decoder, CodecMedia.Video)),
            )

        assertThat(report).contains("max instances : 4")
        assertThat(report).contains("color formats : 19, 2130708361")
        assertThat(report).contains("bitrate range : 64 Kbps - 20 Mbps")
        assertThat(report).contains("frame rate    : 10 - 60 fps")
        assertThat(report).contains("supported fps : unknown")
        assertThat(report).contains("achievable fps: unknown")
    }

    @Test
    fun `audio codecs report the audio bitrate range only`() {
        val report =
            CodecReport.format(
                listOf(
                    codec(
                        "OMX.MTK.AUDIO.DECODER.AAC",
                        CodecType.Decoder,
                        CodecMedia.Audio,
                        maxInstances = null,
                        audioBitrate =
                            12_000..1_500_000,
                    ),
                ),
            )

        assertThat(report).contains("bitrate range : 12 Kbps - 1 Mbps")
        assertThat(report).doesNotContain("color formats")
        assertThat(report).doesNotContain("frame rate")
        assertThat(report).doesNotContain("max instances")
    }

    @Test
    fun `format reports when no codec could be parsed`() {
        assertThat(CodecReport.format(emptyList())).contains("No codec parsed")
    }
}
