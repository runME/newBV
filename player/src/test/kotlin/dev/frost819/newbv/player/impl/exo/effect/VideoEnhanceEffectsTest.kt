package dev.frost819.newbv.player.impl.exo.effect

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.player.EnhanceLevel
import dev.frost819.newbv.player.VideoEnhanceOptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * [VideoEnhanceEffects] 的单元测试。
 *
 * 只验证「接哪些效果、各自接多大尺寸」；着色器本身要 OpenGL 环境，由插桩测试覆盖。
 */
class VideoEnhanceEffectsTest {
    private val options = VideoEnhanceOptions(sharpness = 0.5f)

    @Test
    fun `level None produces no effects`() {
        assertThat(VideoEnhanceEffects.build(EnhanceLevel.None, options, 854, 480, 1920, 1080)).isEmpty()
    }

    @Test
    fun `level SharpenOnly produces a single sharpening pass`() {
        val effects = VideoEnhanceEffects.build(EnhanceLevel.SharpenOnly, options, 854, 480, 1920, 1080)

        assertThat(effects).containsExactly(SharpenEffect(0.5f))
    }

    @Test
    fun `upscaling chains sharpening with a separable bicubic in two passes`() {
        val effects = VideoEnhanceEffects.build(EnhanceLevel.SharpenAndUpscale, options, 854, 480, 1920, 1080)

        assertThat(effects)
            .containsExactly(
                SharpenEffect(0.5f),
                BicubicUpscaleEffect(854, 480, 1920, 480, horizontal = true),
                BicubicUpscaleEffect(1920, 480, 1920, 1080, horizontal = false),
            ).inOrder()
    }

    @Test
    fun `upscaling degrades to sharpening when the video does not need upscaling`() {
        // 1080P 视频在 1080P 屏上：放大那一段交给显示通路
        val effects = VideoEnhanceEffects.build(EnhanceLevel.SharpenAndUpscale, options, 1920, 1080, 1920, 1080)

        assertThat(effects).containsExactly(SharpenEffect(0.5f))
    }

    @Test
    fun `effects with the same parameters are equal so unchanged lists are not re-applied`() {
        val first = VideoEnhanceEffects.build(EnhanceLevel.SharpenAndUpscale, options, 854, 480, 1920, 1080)
        val second = VideoEnhanceEffects.build(EnhanceLevel.SharpenAndUpscale, options, 854, 480, 1920, 1080)

        assertThat(first).isEqualTo(second)
    }

    @Test
    fun `bicubic effects reject non-positive sizes`() {
        assertThrows<IllegalArgumentException> {
            BicubicUpscaleEffect(0, 480, 1920, 480, horizontal = true)
        }
        assertThrows<IllegalArgumentException> {
            BicubicUpscaleEffect(854, 480, 1920, 0, horizontal = false)
        }
    }
}
