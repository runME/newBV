package dev.frost819.newbv.player

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * [VideoEnhanceOptions] 参数校验的单元测试。
 */
class VideoEnhanceOptionsTest {
    @Test
    fun `default options sharpen at the default strength up to 1080P`() {
        val options = VideoEnhanceOptions()

        assertThat(options.sharpness).isEqualTo(VideoEnhanceOptions.DEFAULT_SHARPNESS)
        assertThat(options.maxOutputHeight).isEqualTo(1080)
        assertThat(options.requireUpscale).isFalse()
    }

    @Test
    fun `sharpness accepts both ends of the range`() {
        assertThat(VideoEnhanceOptions(sharpness = 0f).sharpness).isEqualTo(0f)
        assertThat(VideoEnhanceOptions(sharpness = 1f).sharpness).isEqualTo(1f)
    }

    @Test
    fun `sharpness outside the range is rejected`() {
        assertThrows<IllegalArgumentException> { VideoEnhanceOptions(sharpness = -0.1f) }
        assertThrows<IllegalArgumentException> { VideoEnhanceOptions(sharpness = 1.1f) }
        assertThrows<IllegalArgumentException> { VideoEnhanceOptions(sharpness = Float.NaN) }
    }

    @Test
    fun `a non-positive height limit is rejected`() {
        assertThrows<IllegalArgumentException> { VideoEnhanceOptions(maxOutputHeight = 0) }
        assertThrows<IllegalArgumentException> { VideoEnhanceOptions(maxOutputHeight = -720) }
    }
}
