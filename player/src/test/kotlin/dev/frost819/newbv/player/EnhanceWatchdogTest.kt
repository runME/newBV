package dev.frost819.newbv.player

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.player.EnhanceWatchdog.Tier
import org.junit.jupiter.api.Test

/**
 * 端侧画质增强「评估 → 决策」的单元测试。
 *
 * 覆盖 [EnhanceWatchdog] 的逐级降档，以及 [decideVideoEnhance] 对各种输入组合的结论。
 */
class EnhanceWatchdogTest {
    private val full = VideoEnhanceOptions()
    private val auto = VideoEnhanceOptions(requireUpscale = true)

    @Test
    fun `watchdog steps down one tier per dense drop report and stops at Off`() {
        val watchdog = EnhanceWatchdog()
        assertThat(watchdog.tier).isEqualTo(Tier.Full)

        // 25fps 的视频 GPU 只处理得了一半：2 秒丢满一批
        assertThat(watchdog.onDroppedFrames(droppedFrames = 50, elapsedMs = 2_000)).isTrue()
        assertThat(watchdog.tier).isEqualTo(Tier.SharpenOnly)

        assertThat(watchdog.onDroppedFrames(droppedFrames = 50, elapsedMs = 2_000)).isTrue()
        assertThat(watchdog.tier).isEqualTo(Tier.Off)

        // 已经关了：再报也没有可降的
        assertThat(watchdog.onDroppedFrames(droppedFrames = 50, elapsedMs = 2_000)).isFalse()
        assertThat(watchdog.tier).isEqualTo(Tier.Off)
    }

    @Test
    fun `sparse drops are not blamed on enhancement`() {
        val watchdog = EnhanceWatchdog()

        // 攒了 10 分钟才凑够一批：解码器零星丢的帧，降档救不了
        assertThat(watchdog.onDroppedFrames(droppedFrames = 50, elapsedMs = 600_000)).isFalse()
        assertThat(watchdog.tier).isEqualTo(Tier.Full)
        assertThat(watchdog.onDroppedFrames(droppedFrames = 0, elapsedMs = 600_000)).isFalse()
        assertThat(watchdog.tier).isEqualTo(Tier.Full)

        // 刚好卡在阈值上（每秒 1 帧）就算
        assertThat(watchdog.onDroppedFrames(droppedFrames = 50, elapsedMs = 50_000)).isTrue()
        assertThat(watchdog.tier).isEqualTo(Tier.SharpenOnly)
    }

    @Test
    fun `a burst of drops with no elapsed time counts as dense`() {
        val watchdog = EnhanceWatchdog()

        assertThat(watchdog.onDroppedFrames(droppedFrames = 50, elapsedMs = 0)).isTrue()
        assertThat(watchdog.tier).isEqualTo(Tier.SharpenOnly)
    }

    @Test
    fun `watchdog reset restores the top tier`() {
        val watchdog = EnhanceWatchdog()
        watchdog.onDroppedFrames(droppedFrames = 50, elapsedMs = 1_000)
        watchdog.onDroppedFrames(droppedFrames = 50, elapsedMs = 1_000)

        watchdog.reset()

        assertThat(watchdog.tier).isEqualTo(Tier.Full)
    }

    // ── decideVideoEnhance ───────────────────────────────────

    private fun decide(
        options: VideoEnhanceOptions = full,
        broken: Boolean = false,
        hdr: Boolean = false,
        width: Int = 854,
        height: Int = 480,
        surfaceWidth: Int = 1920,
        surfaceHeight: Int = 1080,
        tier: Tier = Tier.Full,
    ) = decideVideoEnhance(options, broken, hdr, width, height, surfaceWidth, surfaceHeight, tier)

    @Test
    fun `a broken GL pipeline disables enhancement for good`() {
        assertThat(decide(broken = true)).isEqualTo(EnhanceDecision(EnhanceLevel.None, VideoEnhanceState.Failed))
    }

    @Test
    fun `HDR video is never processed on the GPU`() {
        assertThat(decide(hdr = true)).isEqualTo(EnhanceDecision(EnhanceLevel.None, VideoEnhanceState.Unsupported))
    }

    @Test
    fun `before the video size is known only the cheap pipeline is prepared`() {
        // VideoEffect 管线必须在 prepare() 之前建立，但此时还判断不了要不要放大
        assertThat(decide(width = 0, height = 0))
            .isEqualTo(EnhanceDecision(EnhanceLevel.SharpenOnly, VideoEnhanceState.Active))
    }

    @Test
    fun `before the video size is known the reported state still reflects the watchdog tier`() {
        // 上一部视频里已经降过档：换视频时状态不能先弹回「生效」再落回去，否则每个视频都提示一遍
        assertThat(decide(width = 0, height = 0, tier = Tier.SharpenOnly))
            .isEqualTo(EnhanceDecision(EnhanceLevel.SharpenOnly, VideoEnhanceState.Reduced))
        assertThat(decide(width = 0, height = 0, tier = Tier.Off))
            .isEqualTo(EnhanceDecision(EnhanceLevel.None, VideoEnhanceState.Overloaded))
    }

    @Test
    fun `auto mode keeps the pipeline prepared before the video size is known`() {
        assertThat(decide(auto, width = 0, height = 0))
            .isEqualTo(EnhanceDecision(EnhanceLevel.SharpenOnly, VideoEnhanceState.Active))
    }

    @Test
    fun `video above the height limit is left to the display pipeline`() {
        assertThat(decide(width = 3840, height = 2160, surfaceWidth = 3840, surfaceHeight = 2160))
            .isEqualTo(EnhanceDecision(EnhanceLevel.None, VideoEnhanceState.Unsupported))
    }

    @Test
    fun `a video that needs upscaling gets sharpening and upscaling`() {
        assertThat(decide()).isEqualTo(EnhanceDecision(EnhanceLevel.SharpenAndUpscale, VideoEnhanceState.Active))
    }

    @Test
    fun `always-on mode sharpens pixel-perfect video without upscaling`() {
        val decision = decide(width = 1920, height = 1080)

        assertThat(decision).isEqualTo(EnhanceDecision(EnhanceLevel.SharpenOnly, VideoEnhanceState.Active))
    }

    @Test
    fun `auto mode leaves pixel-perfect video alone`() {
        // 「自动」的承诺是只在放大时介入：不为了锐化一帧 1080P 白占 GPU
        val decision = decide(auto, width = 1920, height = 1080)

        assertThat(decision).isEqualTo(EnhanceDecision(EnhanceLevel.None, VideoEnhanceState.Off))
    }

    @Test
    fun `auto mode kicks in as soon as upscaling is needed`() {
        assertThat(decide(auto)).isEqualTo(EnhanceDecision(EnhanceLevel.SharpenAndUpscale, VideoEnhanceState.Active))
    }

    @Test
    fun `after one drop report the upscale is dropped and the state is Reduced`() {
        val decision = decide(tier = Tier.SharpenOnly)

        assertThat(decision).isEqualTo(EnhanceDecision(EnhanceLevel.SharpenOnly, VideoEnhanceState.Reduced))
    }

    @Test
    fun `after a second drop report enhancement is switched off and reported as Overloaded`() {
        assertThat(decide(tier = Tier.Off)).isEqualTo(EnhanceDecision(EnhanceLevel.None, VideoEnhanceState.Overloaded))
    }

    @Test
    fun `a pixel-perfect video is Off rather than Overloaded once the watchdog gave up`() {
        // 自动模式下点对点的视频本来就没接管，看门狗关掉后不该把它报成「过载」
        assertThat(decide(auto, width = 1920, height = 1080, tier = Tier.Off))
            .isEqualTo(EnhanceDecision(EnhanceLevel.None, VideoEnhanceState.Off))
    }
}
