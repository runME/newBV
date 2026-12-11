package dev.frost819.newbv.player

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/**
 * [VideoEnhancePolicy] 的单元测试。
 *
 * 覆盖：codec 串的 HDR / 10bit 判定、接管条件、GPU 输出尺寸的计算。
 */
class VideoEnhancePolicyTest {
    private val maxHeight = VideoEnhanceOptions.DEFAULT_MAX_OUTPUT_HEIGHT

    @Test
    fun `isHdrOrDeepColor accepts 8-bit SDR codecs`() {
        val codecs =
            listOf(
                // AVC：Baseline / Main / High
                "avc1.42E01E",
                "avc1.4D401E",
                "avc1.640028",
                "avc1.64001F",
                // HEVC Main：B 站的写法
                "hev1.1.6.L120.90",
                "hvc1.1.6.L150.B0",
                // HEVC Main：标准写法，带一个为 0 的 profile_space
                "hvc1.0.1.6.L120.B0",
                // AV1 8bit
                "av01.0.08M.08",
                "av01.0.08M.08.0.110.01.01.01.0",
            )

        codecs.forEach { assertThat(VideoEnhancePolicy.isHdrOrDeepColor(it)).isFalse() }
    }

    @Test
    fun `isHdrOrDeepColor accepts unknown codec strings as 8-bit`() {
        // App 接口的流没有 codec 串；B 站 SDR 流绝大多数是 8bit，按 8bit 处理而不是一律放弃
        assertThat(VideoEnhancePolicy.isHdrOrDeepColor(null)).isFalse()
        assertThat(VideoEnhancePolicy.isHdrOrDeepColor("")).isFalse()
        assertThat(VideoEnhancePolicy.isHdrOrDeepColor("   ")).isFalse()
        assertThat(VideoEnhancePolicy.isHdrOrDeepColor("unknown")).isFalse()
        assertThat(VideoEnhancePolicy.isHdrOrDeepColor("avc1.not-a-profile")).isFalse()
    }

    @Test
    fun `isHdrOrDeepColor rejects 10-bit and Dolby Vision`() {
        val codecs =
            listOf(
                // HEVC Main 10：动漫区的 10bit SDR 流就是它
                "hev1.2.4.L153.B0",
                // AVC High 10
                "avc1.6E0033",
                // AVC High 4:4:4 Predictive
                "avc1.F40029",
                // HEVC Main 10：标准写法
                "hvc1.0.2.4.L153.B0",
                // AV1 10bit
                "av01.0.09M.10.0.110.01.01.01.0",
                // 杜比视界
                "dvh1.05.01",
                "dvhe.05.07",
            )

        codecs.forEach { assertThat(VideoEnhancePolicy.isHdrOrDeepColor(it)).isTrue() }
    }

    @Test
    fun `isEligible requires a known size within the height limit and an 8-bit codec`() {
        assertThat(VideoEnhancePolicy.isEligible(1280, 720, "avc1.64001F", maxHeight)).isTrue()
        assertThat(VideoEnhancePolicy.isEligible(0, 720, "avc1.64001F", maxHeight)).isFalse()
        assertThat(VideoEnhancePolicy.isEligible(1280, 0, "avc1.64001F", maxHeight)).isFalse()
        // 4K 超出上限：交给显示通路
        assertThat(VideoEnhancePolicy.isEligible(3840, 2160, "avc1.640033", maxHeight)).isFalse()
        assertThat(VideoEnhancePolicy.isEligible(1280, 720, "hev1.2.4.L153.B0", maxHeight)).isFalse()
    }

    @Test
    fun `upscaleSize fits the video inside the surface up to the height limit`() {
        assertThat(VideoEnhancePolicy.upscaleSize(854, 480, 1920, 1080, maxHeight)).isEqualTo(1920 to 1080)
        assertThat(VideoEnhancePolicy.upscaleSize(960, 540, 1920, 1080, maxHeight)).isEqualTo(1920 to 1080)
        assertThat(VideoEnhancePolicy.upscaleSize(1280, 720, 1920, 1080, maxHeight)).isEqualTo(1920 to 1080)
        // 4:3 的视频受宽度约束，上下留黑边，不拉伸
        assertThat(VideoEnhancePolicy.upscaleSize(640, 480, 1920, 1080, maxHeight)).isEqualTo(1440 to 1080)
    }

    @Test
    fun `upscaleSize keeps the height limit on a 4K display`() {
        // GPU 只放大到 1080P，剩下的一段交给电视自己的缩放器
        assertThat(VideoEnhancePolicy.upscaleSize(854, 480, 3840, 2160, maxHeight)).isEqualTo(1920 to 1080)
    }

    @Test
    fun `upscaleSize falls back to the height limit when the surface size is unknown`() {
        assertThat(VideoEnhancePolicy.upscaleSize(854, 480, 0, 0, maxHeight)).isEqualTo(1920 to 1080)
        assertThat(VideoEnhancePolicy.upscaleSize(854, 480, 0, 0, 720)).isEqualTo(1280 to 720)
    }

    @Test
    fun `upscaleSize returns null when there is nothing worth upscaling`() {
        // 已经点对点
        assertThat(VideoEnhancePolicy.upscaleSize(1280, 720, 1280, 720, maxHeight)).isNull()
        // 1080P 视频在 4K 电视上：上限是 1080P，GPU 这一段没有放大可做
        assertThat(VideoEnhancePolicy.upscaleSize(1920, 1080, 3840, 2160, maxHeight)).isNull()
        // 显示区域比视频小：需要缩小，不是这里的事
        assertThat(VideoEnhancePolicy.upscaleSize(1920, 1080, 1280, 720, maxHeight)).isNull()
        // 放大不足 1.25 倍，收益看不出区别
        assertThat(VideoEnhancePolicy.upscaleSize(1600, 900, 1920, 1080, maxHeight)).isNull()
        assertThat(VideoEnhancePolicy.upscaleSize(0, 480, 1920, 1080, maxHeight)).isNull()
    }

    @Test
    fun `upscaleSize snaps to the display area when only a pixel or two apart`() {
        // 854x480 不是严格的 16:9，按比例算是 1920x1079：差 1 像素也直接对齐显示区域，
        // 免得 Media3 把 GPU 的输出再缩放一次
        assertThat(VideoEnhancePolicy.upscaleSize(854, 480, 1920, 1080, maxHeight)).isEqualTo(1920 to 1080)
        assertThat(VideoEnhancePolicy.upscaleSize(960, 540, 1918, 1080, maxHeight)).isEqualTo(1918 to 1080)
    }

    @Test
    fun `upscaleSize rounds to the nearest pixel without forcing even sizes`() {
        // 显示区域本身常常是奇数（854x480 的视频在 1080P 屏上就是 1920x1079），强制取偶反而对不上
        assertThat(VideoEnhancePolicy.upscaleSize(854, 480, 1920, 1079, maxHeight)).isEqualTo(1920 to 1079)
        // 超出对齐容差：按比例取最近的整像素，奇数就保留奇数
        assertThat(VideoEnhancePolicy.upscaleSize(1000, 700, 1920, 1080, maxHeight)).isEqualTo(1543 to 1080)
    }
}
