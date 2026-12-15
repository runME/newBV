package dev.frost819.newbv.app.diagnostics

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.RendererCapabilities

/**
 * 一条待查询的视频规格：B 站信息流里常见的编码 × 分辨率 × 帧率组合。
 *
 * @property label 行名，如 `AVC 1080p60`
 * @property mime MIME 类型
 * @property codecs RFC 6381 编码串（接口里实际出现过的）
 * @property width 宽（像素）
 * @property height 高（像素）
 * @property frameRate 帧率
 */
internal data class VideoFormatSpec(
    val label: String,
    val mime: String,
    val codecs: String,
    val width: Int,
    val height: Int,
    val frameRate: Float,
)

/**
 * 解码能力矩阵：逐条规格查询本机解码能力，直接回答「这台电视能不能解 4K HEVC」。
 *
 * 查询用的是 Media3 的 `MediaCodecVideoRenderer.supportsFormat`，与播放选流时的判定
 * （`MediaCodecVideoCapabilityProvider`）同一套逻辑，所以报告里的结论与实际选流一致。
 * 纯格式化逻辑，探针由调用方注入；Android 实现在 [DiagnosticsCollector]。
 */
internal object FormatSupportReport {
    /**
     * 矩阵行：编码串取自接口响应里出现过的值。
     *
     * AVC：High 3.1 / 4.0 / 5.0 / 5.1 / 5.2；HEVC：Main L4.0 / L5.0 / L5.1 与 Main10 L5.1（HDR）；
     * AV1：Main 4.0 / 5.0；杜比视界 profile 5（B 站的杜比视界档位）。
     */
    val SPECS: List<VideoFormatSpec> =
        listOf(
            VideoFormatSpec("AVC 720p60", "video/avc", "avc1.64001F", 1280, 720, 60f),
            VideoFormatSpec("AVC 1080p30", "video/avc", "avc1.640028", 1920, 1080, 30f),
            VideoFormatSpec("AVC 1080p60", "video/avc", "avc1.640032", 1920, 1080, 60f),
            VideoFormatSpec("AVC 4K30", "video/avc", "avc1.640033", 3840, 2160, 30f),
            VideoFormatSpec("AVC 4K60", "video/avc", "avc1.640034", 3840, 2160, 60f),
            VideoFormatSpec("HEVC 1080p30", "video/hevc", "hev1.1.6.L120.90", 1920, 1080, 30f),
            VideoFormatSpec("HEVC 1080p60", "video/hevc", "hev1.1.6.L150.90", 1920, 1080, 60f),
            VideoFormatSpec("HEVC 4K30", "video/hevc", "hev1.1.6.L153.90", 3840, 2160, 30f),
            VideoFormatSpec("HEVC 4K30 HDR (Main10)", "video/hevc", "hev1.2.4.L153.B0", 3840, 2160, 30f),
            VideoFormatSpec("AV1 1080p30", "video/av01", "av01.0.08M.08", 1920, 1080, 30f),
            VideoFormatSpec("AV1 1080p60", "video/av01", "av01.0.12M.08", 1920, 1080, 60f),
            VideoFormatSpec("Dolby Vision 4K30 (profile 5)", "video/dolby-vision", "dvhe.05.01", 3840, 2160, 30f),
        )

    /**
     * 把 [SPECS] 逐行查询并排版。
     *
     * @param hardwareSupport 用默认（优先硬解）选择器查询，返回 `supportsFormat` 的能力位掩码
     * @param softwareSupport 只选软件解码器查询，返回能力位掩码
     * @return 文本报告
     */
    fun format(
        hardwareSupport: (VideoFormatSpec) -> Int,
        softwareSupport: (VideoFormatSpec) -> Int,
    ): String {
        val builder = StringBuilder()
        builder.append("Legend: handled = 可解码; exceeds = 有解码器但能力上报超限（播放器会乐观尝试）; ")
        builder.append("unsupported-subtype = 有该 MIME 的解码器但不认这个 profile; unsupported-type = 没有该 MIME 的解码器\n")
        builder.append("(hw = 优先硬解的选择器，sw = 只选 OMX.google.* / c2.android.* 的选择器)\n\n")
        SPECS.forEach { spec ->
            val hw = hardwareSupport(spec)
            val sw = softwareSupport(spec)
            builder.append(
                String.format(
                    java.util.Locale.US,
                    "%-30s %-20s %-36s %dx%d@%.0f  hw: %-20s sw: %s%n",
                    spec.label,
                    spec.mime,
                    spec.codecs,
                    spec.width,
                    spec.height,
                    spec.frameRate,
                    "${supportLabel(hw)} ($hw)",
                    "${supportLabel(sw)} ($sw)",
                ),
            )
        }
        return builder.toString()
    }

    /**
     * 能力位掩码的格式支持部分转为可读标签。
     *
     * @param support `MediaCodecVideoRenderer.supportsFormat` 的返回值
     * @return `handled` / `exceeds` / `unsupported-subtype` / `unsupported-type` / `unknown`
     */
    @OptIn(UnstableApi::class)
    fun supportLabel(support: Int): String =
        when (support and RendererCapabilities.FORMAT_SUPPORT_MASK) {
            C.FORMAT_HANDLED -> "handled"
            C.FORMAT_EXCEEDS_CAPABILITIES -> "exceeds"
            C.FORMAT_UNSUPPORTED_SUBTYPE -> "unsupported-subtype"
            C.FORMAT_UNSUPPORTED_TYPE -> "unsupported-type"
            else -> "unknown"
        }
}
