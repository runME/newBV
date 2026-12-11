package dev.frost819.newbv.player

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 端侧画质增强的决策规则。
 *
 * 全部是纯函数，不依赖 Android / OpenGL，便于单测。三类判断：
 * - 哪些视频不该接管（HDR、10bit 以上色深、分辨率超过上限）；
 * - 给定视频尺寸、显示尺寸与上限，GPU 该输出多大的画面；
 * - 掉帧之后降级到哪一档（见 [EnhanceWatchdog]）。
 */
object VideoEnhancePolicy {
    /** 低于这个放大倍数时不值得让 GPU 接管视频帧。 */
    const val MIN_UPSCALE_RATIO = 1.25f

    /** AVC（`avc1.` / `avc3.`）的 8bit 档位：Baseline / Main / Extended / High。 */
    private val AVC_8BIT_PROFILES = setOf(66, 77, 88, 100)

    /** HEVC（`hev1.` / `hvc1.`）的 8bit 档位：Main / Main Still Picture。 */
    private val HEVC_8BIT_PROFILES = setOf(1, 3)

    /** AV1（`av01.`）codec 串里色深字段的下标。 */
    private const val AV1_BIT_DEPTH_INDEX = 3

    private const val AV1_8BIT_DEPTH = 8

    /** 显示区域未知时按这个宽高比估算：B 站内容与电视屏幕的绝对主流都是 16:9。 */
    private const val ASSUMED_DISPLAY_ASPECT_NUMERATOR = 16
    private const val ASSUMED_DISPLAY_ASPECT_DENOMINATOR = 9

    /** GPU 输出与显示区域每个维度相差不超过这么多像素时，直接对齐显示区域。 */
    private const val SNAP_TO_DISPLAY_TOLERANCE_PX = 2

    /**
     * 视频是否适合做端侧增强。
     *
     * @param width 视频宽度（像素）
     * @param height 视频高度（像素）
     * @param codecs 视频 codec 串（如 `hev1.1.6.L120.90`）；未知时传 null，按 8bit SDR 处理
     * @param maxOutputHeight 允许接管的视频高度上限
     */
    fun isEligible(
        width: Int,
        height: Int,
        codecs: String?,
        maxOutputHeight: Int,
    ): Boolean = width > 0 && height > 0 && height <= maxOutputHeight && !isHdrOrDeepColor(codecs)

    /**
     * 按 codec 串判断视频是否为杜比视界或 10bit 以上色深。
     *
     * 这类视频不该接管：Media3 的效果管线处理 HDR 需要 GLES 3 以上及额外的 EGL 扩展，
     * 而且它本身已是高画质内容，锐化只会添乱。除杜比视界外，判断不了的 codec 串按 8bit 处理。
     *
     * @param codecs 视频 codec 串
     */
    fun isHdrOrDeepColor(codecs: String?): Boolean {
        val value = codecs?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val lower = value.lowercase()
        // 杜比视界：dvh1 / dvhe / dav1
        if (lower.startsWith("dv")) return true
        val parts = lower.split('.')
        if (parts.size < 2) return false
        val is8Bit =
            when {
                lower.startsWith("avc") -> avcProfileOf(parts[1])?.let { it in AVC_8BIT_PROFILES } ?: true
                lower.startsWith("hev") || lower.startsWith("hvc") ->
                    hevcProfileOf(parts)?.let { it in HEVC_8BIT_PROFILES } ?: true

                lower.startsWith("av01") ->
                    parts.getOrNull(AV1_BIT_DEPTH_INDEX)?.toIntOrNull()?.let { it == AV1_8BIT_DEPTH } ?: true

                else -> true
            }
        return !is8Bit
    }

    /**
     * 计算 GPU 输出画面的尺寸；不需要在 GPU 里放大时返回 null。
     *
     * 目标是在不超过显示区域的前提下，把视频放大到高度上限以内——也就是视频最终在屏幕上的占位。
     * 输出尽量与显示区域逐像素对齐：Media3 会把最后一个效果的输出按宽高比缩放进显示区域，
     * 两者对不上就多一次重采样。放大不足 [MIN_UPSCALE_RATIO] 倍时返回 null：这点收益看不出区别，
     * 不值得为此多跑一遍 GPU。
     *
     * @param inputWidth 视频宽度（像素）
     * @param inputHeight 视频高度（像素）
     * @param surfaceWidth 显示区域宽度（像素）；未知时传 0，按 [surfaceHeight] 的 16:9 估算
     * @param surfaceHeight 显示区域高度（像素）；未知时传 0，视为高度等于 [maxOutputHeight]
     * @param maxOutputHeight 输出高度上限
     * @return 输出的宽高（不小于输入尺寸），或 null
     */
    fun upscaleSize(
        inputWidth: Int,
        inputHeight: Int,
        surfaceWidth: Int,
        surfaceHeight: Int,
        maxOutputHeight: Int,
    ): Pair<Int, Int>? {
        if (inputWidth <= 0 || inputHeight <= 0) return null

        val displayHeight = surfaceHeight.takeIf { it > 0 } ?: maxOutputHeight
        val displayWidth =
            surfaceWidth.takeIf { it > 0 }
                ?: displayHeight * ASSUMED_DISPLAY_ASPECT_NUMERATOR / ASSUMED_DISPLAY_ASPECT_DENOMINATOR
        // 显示区域比上限高（比如 4K 电视）时 GPU 只放大到上限：把显示区域等比缩到上限，输出对齐它
        val targetHeight = min(displayHeight, maxOutputHeight)
        val targetWidth = displayWidth * targetHeight / displayHeight
        val scale = min(targetHeight.toDouble() / inputHeight, targetWidth.toDouble() / inputWidth)
        if (scale < MIN_UPSCALE_RATIO) return null

        // 取最近的整像素，不强制取偶：显示区域本身常常是奇数（854x480 的视频在 1080P 屏上，
        // PlayerView 量出来是 1920x1079），GPU 输出对不上显示区域，Media3 就要多缩放一次，画面发软
        val outputWidth = (inputWidth * scale).roundToInt()
        val outputHeight = (inputHeight * scale).roundToInt()

        // 854x480 并不是严格的 16:9，按比例算出来会比显示区域差一两个像素。差得不多就直接对齐，
        // 免得为这一点点差异多一次重采样；带来的画幅变化不到 0.3%，看不出来
        val withinTolerance =
            abs(outputWidth - targetWidth) <= SNAP_TO_DISPLAY_TOLERANCE_PX &&
                abs(outputHeight - targetHeight) <= SNAP_TO_DISPLAY_TOLERANCE_PX
        return if (withinTolerance) targetWidth to targetHeight else outputWidth to outputHeight
    }

    /** 取出 AVC 的 profile_idc（`avc1.PPCCLL` 的 PP）；字段不是合法的十六进制时返回 null。 */
    private fun avcProfileOf(profileField: String): Int? = profileField.take(2).toIntOrNull(16)

    /**
     * 取出 HEVC 的 profile_idc。
     *
     * B 站的写法省掉了 profile_space（`hev1.1.6.L120.90` 的档位就是第一个字段）；标准写法带一个
     * 为 0 的 profile_space（`hvc1.0.1.6.L120.B0`），档位在第二个字段。
     */
    private fun hevcProfileOf(parts: List<String>): Int? {
        val fields = parts.drop(1)
        val profileField = if (fields.size > 2 && fields[0] == "0") fields[1] else fields[0]
        return profileField?.toIntOrNull()
    }
}
