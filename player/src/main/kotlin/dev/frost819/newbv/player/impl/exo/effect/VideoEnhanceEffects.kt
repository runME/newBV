package dev.frost819.newbv.player.impl.exo.effect

import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.util.UnstableApi
import dev.frost819.newbv.player.EnhanceLevel
import dev.frost819.newbv.player.VideoEnhanceOptions
import dev.frost819.newbv.player.VideoEnhancePolicy

/**
 * 按档位拼出下发给 Media3 的效果列表。
 *
 * 只负责决定「接哪些效果、各自接多大尺寸」，不碰 GL，便于单测。
 */
@OptIn(UnstableApi::class)
internal object VideoEnhanceEffects {
    /**
     * 构造效果列表。
     *
     * @param level 档位
     * @param options 增强配置
     * @param inputWidth 视频宽度（像素）
     * @param inputHeight 视频高度（像素）
     * @param surfaceWidth 显示区域宽度（像素）；未知传 0
     * @param surfaceHeight 显示区域高度（像素）；未知传 0
     * @return 效果列表；[EnhanceLevel.None] 或视频不需要放大时退化为只锐化（或空）
     */
    fun build(
        level: EnhanceLevel,
        options: VideoEnhanceOptions,
        inputWidth: Int,
        inputHeight: Int,
        surfaceWidth: Int,
        surfaceHeight: Int,
    ): List<Effect> {
        if (level == EnhanceLevel.None) return emptyList()
        val sharpen = SharpenEffect(options.sharpness)
        if (level != EnhanceLevel.SharpenAndUpscale) return listOf(sharpen)

        val output =
            VideoEnhancePolicy.upscaleSize(
                inputWidth,
                inputHeight,
                surfaceWidth,
                surfaceHeight,
                options.maxOutputHeight,
            )
                ?: return listOf(sharpen)
        val (outputWidth, outputHeight) = output
        // 可分离双三次：先横向（输出宽 × 输入高），再纵向（输出宽 × 输出高）
        return listOf(
            sharpen,
            BicubicUpscaleEffect(inputWidth, inputHeight, outputWidth, inputHeight, horizontal = true),
            BicubicUpscaleEffect(outputWidth, inputHeight, outputWidth, outputHeight, horizontal = false),
        )
    }
}
