package dev.frost819.newbv.app.diagnostics

import dev.frost819.newbv.app.util.CodecInfoData
import dev.frost819.newbv.app.util.CodecMedia
import dev.frost819.newbv.app.util.CodecType
import dev.frost819.newbv.app.util.SupportedFrameRate
import java.util.Locale

/**
 * 编解码信息报告：把「编解码信息」页（`MediaCodecScreen`）的每个条目铺成纯文本。
 *
 * 排查 4K / HDR 播放问题时最常看的是解码器的可达帧率与码率上限，所以这两项放在最前面。
 */
internal object CodecReport {
    /**
     * 格式化编解码器列表。
     *
     * @param codecs [dev.frost819.newbv.app.util.CodecUtil.parseCodecs] 的结果
     * @return 文本报告；列表为空时说明没解析到任何 codec
     */
    fun format(codecs: List<CodecInfoData>): String {
        if (codecs.isEmpty()) return "No codec parsed (MediaCodecList failed or every codec threw on capabilities)\n"
        val builder = StringBuilder()
        builder.append("Total: ${codecs.size} codecs\n")
        builder.append("Order: decoders before encoders, video before audio\n\n")
        codecs
            .sortedWith(
                compareBy<CodecInfoData> { if (it.type == CodecType.Decoder) 0 else 1 }
                    .thenBy { if (it.media == CodecMedia.Video) 0 else 1 }
                    .thenBy { it.name },
            ).forEach { codec ->
                builder.append("[${codec.type}/${codec.media}/${codec.mode}] ${codec.name} (${codec.mimeType})\n")
                if (codec.maxSupportedInstances !=
                    null
                ) {
                    builder.append("  max instances : ${codec.maxSupportedInstances}\n")
                }
                if (codec.media == CodecMedia.Video) {
                    if (codec.colorFormats.isNotEmpty()) {
                        builder.append(
                            "  color formats : ${codec.colorFormats.joinToString()}\n",
                        )
                    }
                    builder.append("  bitrate range : ${formatBitrate(codec.videoBitrateRange)}\n")
                    builder.append("  frame rate    : ${formatRange(codec.videoFrame)}\n")
                    builder.append("  supported fps : ${formatFrameRates(codec.supportedFrameRates)}\n")
                    builder.append("  achievable fps: ${formatFrameRates(codec.achievableFrameRates)}\n")
                } else {
                    builder.append("  bitrate range : ${formatBitrate(codec.audioBitrateRange)}\n")
                }
                builder.append('\n')
            }
        return builder.toString()
    }

    private fun formatBitrate(range: IntRange?): String {
        if (range == null) return "unknown"
        return "${formatBitrate(range.first)} - ${formatBitrate(range.last)}"
    }

    private fun formatBitrate(bps: Int): String =
        when {
            bps >= 1_000_000 -> String.format(Locale.US, "%d Mbps", bps / 1_000_000)
            bps >= 1_000 -> String.format(Locale.US, "%d Kbps", bps / 1_000)
            else -> "$bps bps"
        }

    private fun formatRange(range: IntRange?): String =
        if (range ==
            null
        ) {
            "unknown"
        } else {
            "${range.first} - ${range.last} fps"
        }

    /** 各分辨率的帧率：一行一项，`360x640: 30.0 fps`；取不到的标 `unsupported`。 */
    private fun formatFrameRates(rates: List<SupportedFrameRate>): String {
        if (rates.isEmpty()) return "unknown"
        return rates.joinToString("\n                  ") { rate ->
            val size = "${rate.resolution.first}x${rate.resolution.second}"
            if (rate.unsupported || rate.frameRate.upper <= 0.0) {
                "$size: unsupported"
            } else {
                String.format(Locale.US, "%s: %.1f fps", size, rate.frameRate.upper)
            }
        }
    }
}
