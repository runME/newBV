package dev.frost819.newbv.app.util

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.data.datastore.VideoEnhanceMode
import dev.frost819.newbv.player.VideoEnhanceState
import org.junit.jupiter.api.Test

/**
 * [resolveVideoEnhanceOptions] 与 [videoEnhanceToast] 的单元测试。
 */
class VideoEnhanceSelectionTest {
    @Test
    fun `off mode never enhances`() {
        val options = resolveVideoEnhanceOptions(VideoEnhanceMode.Off, 854, 480, "avc1.64001D")

        assertThat(options).isNull()
    }

    @Test
    fun `auto mode only intervenes when the video will be upscaled`() {
        val options = resolveVideoEnhanceOptions(VideoEnhanceMode.Auto, 854, 480, "avc1.64001D")

        assertThat(options).isNotNull()
        assertThat(options!!.requireUpscale).isTrue()
    }

    @Test
    fun `always-on mode does not require upscaling`() {
        val options = resolveVideoEnhanceOptions(VideoEnhanceMode.On, 1920, 1080, "avc1.640028")

        assertThat(options).isNotNull()
        assertThat(options!!.requireUpscale).isFalse()
    }

    @Test
    fun `HDR, deep color and oversized video are declined in every mode`() {
        VideoEnhanceMode.entries.filter { it != VideoEnhanceMode.Off }.forEach { mode ->
            assertThat(resolveVideoEnhanceOptions(mode, 1280, 720, "hev1.2.4.L153.B0")).isNull()
            assertThat(resolveVideoEnhanceOptions(mode, 1920, 1080, "dvh1.05.01")).isNull()
            assertThat(resolveVideoEnhanceOptions(mode, 3840, 2160, "avc1.640033")).isNull()
        }
    }

    @Test
    fun `tracks without a codec string are still eligible`() {
        // App 接口的流没有 codec 串，不能因此一律放弃
        assertThat(resolveVideoEnhanceOptions(VideoEnhanceMode.On, 1280, 720, null)).isNotNull()
    }

    @Test
    fun `only failures and downgrades are worth a toast`() {
        assertThat(videoEnhanceToast(VideoEnhanceState.Failed)).contains("恢复")
        assertThat(videoEnhanceToast(VideoEnhanceState.Overloaded)).contains("已自动关闭")
        assertThat(videoEnhanceToast(VideoEnhanceState.Reduced)).contains("已降低强度")

        assertThat(videoEnhanceToast(VideoEnhanceState.Off)).isNull()
        assertThat(videoEnhanceToast(VideoEnhanceState.Active)).isNull()
        assertThat(videoEnhanceToast(VideoEnhanceState.Unsupported)).isNull()
    }
}
