package dev.frost819.newbv.app.util

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorCategory
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorSegment
import org.junit.jupiter.api.Test

/**
 * [SponsorSkipPolicy] 的单元测试。
 *
 * 钉住三件事：哪个分段命中当前位置（已处理过的、时长对不上的不算）、用户拖进哪些分段、跳完落在哪里。
 */
class SponsorSkipPolicyTest {
    private fun segment(
        id: String,
        startMs: Long,
        endMs: Long,
        videoDurationMs: Long = 0L,
    ) = SponsorSegment(
        id = id,
        category = SponsorCategory.Sponsor,
        startMs = startMs,
        endMs = endMs,
        videoDurationMs = videoDurationMs,
    )

    private val segments =
        listOf(
            segment("a", 10_000L, 20_000L),
            segment("b", 30_000L, 45_000L, videoDurationMs = 100_000L),
            segment("c", 60_000L, 70_000L, videoDurationMs = 200_000L),
        )

    @Test
    fun `the segment covering the position wins`() {
        assertThat(SponsorSkipPolicy.segmentAt(10_000L, segments, emptySet(), 100_000L)?.id).isEqualTo("a")
        assertThat(SponsorSkipPolicy.segmentAt(19_999L, segments, emptySet(), 100_000L)?.id).isEqualTo("a")
        assertThat(SponsorSkipPolicy.segmentAt(31_000L, segments, emptySet(), 100_000L)?.id).isEqualTo("b")
    }

    @Test
    fun `the end of a segment does not count as inside it`() {
        assertThat(SponsorSkipPolicy.segmentAt(20_000L, segments, emptySet(), 100_000L)).isNull()
        assertThat(SponsorSkipPolicy.segmentAt(9_999L, segments, emptySet(), 100_000L)).isNull()
    }

    @Test
    fun `segments that were already handled are not hit again`() {
        val done = setOf("a", "b")

        assertThat(SponsorSkipPolicy.segmentAt(12_000L, segments, done, 100_000L)).isNull()
        assertThat(SponsorSkipPolicy.segmentAt(31_000L, segments, done, 100_000L)).isNull()
    }

    @Test
    fun `segments recorded for a different cut of the video are ignored`() {
        // c 提交时视频长 200 秒，现在只有 100 秒：起止已经对不上，不采用
        assertThat(SponsorSkipPolicy.segmentAt(65_000L, segments, emptySet(), 100_000L)).isNull()
        // b 与实际时长只差 0（在容差内），照常采用
        assertThat(SponsorSkipPolicy.segmentAt(65_000L, segments, emptySet(), 200_000L)?.id).isEqualTo("c")
        assertThat(SponsorSkipPolicy.segmentAt(31_000L, segments, emptySet(), 101_500L)?.id).isEqualTo("b")
        assertThat(SponsorSkipPolicy.segmentAt(31_000L, segments, emptySet(), 103_000L)).isNull()
    }

    @Test
    fun `while the duration is unknown only segments without a recorded duration are used`() {
        assertThat(SponsorSkipPolicy.segmentAt(12_000L, segments, emptySet(), 0L)?.id).isEqualTo("a")
        assertThat(SponsorSkipPolicy.segmentAt(31_000L, segments, emptySet(), 0L)).isNull()
    }

    @Test
    fun `nothing to hit without segments`() {
        assertThat(SponsorSkipPolicy.segmentAt(12_000L, emptyList(), emptySet(), 100_000L)).isNull()
        assertThat(SponsorSkipPolicy.segmentsAt(12_000L, emptyList(), 100_000L)).isEmpty()
    }

    @Test
    fun `seeking into a segment marks every segment covering the landing point`() {
        val overlapping = segments + segment("d", 15_000L, 35_000L)

        assertThat(SponsorSkipPolicy.segmentsAt(17_000L, overlapping, 100_000L).map { it.id }).containsExactly("a", "d")
        assertThat(SponsorSkipPolicy.segmentsAt(31_000L, overlapping, 100_000L).map { it.id }).containsExactly("b", "d")
        assertThat(SponsorSkipPolicy.segmentsAt(50_000L, overlapping, 100_000L)).isEmpty()
        // 时长对不上的分段不标记：它本来就不会跳
        assertThat(SponsorSkipPolicy.segmentsAt(65_000L, overlapping, 100_000L)).isEmpty()
    }

    @Test
    fun `skipping lands on the end of the segment`() {
        assertThat(SponsorSkipPolicy.skipTarget(segment("a", 10_000L, 20_000L), 100_000L)).isEqualTo(20_000L)
    }

    @Test
    fun `skipping lands just before the end of the video when the segment reaches it`() {
        // 正好落在末尾的话播放器立刻判播完，连播直接切走，观众看不到「已跳过」
        assertThat(SponsorSkipPolicy.skipTarget(segment("outro", 90_000L, 100_000L), 100_000L)).isEqualTo(99_000L)
        // 分段终点超过总时长（节点的数据不干净）时同样收回来
        assertThat(SponsorSkipPolicy.skipTarget(segment("long", 90_000L, 130_000L), 100_000L)).isEqualTo(99_000L)
    }

    @Test
    fun `the target never goes beyond one second before the end of the video`() {
        // 落点可能因此早于分段起点（整段都在最后一秒里）；跳不跳由调用方按位置决定，见 PlayerViewModel
        assertThat(SponsorSkipPolicy.skipTarget(segment("tail", 99_500L, 99_900L), 100_000L)).isEqualTo(99_000L)
        assertThat(SponsorSkipPolicy.skipTarget(segment("whole", 0L, 100_000L), 500L)).isEqualTo(0L)
    }

    @Test
    fun `skipping keeps the raw end while the duration is unknown`() {
        assertThat(SponsorSkipPolicy.skipTarget(segment("a", 90_000L, 100_000L), 0L)).isEqualTo(100_000L)
    }

    @Test
    fun `the prompt and the tip name the category`() {
        val intro = SponsorSegment("a", SponsorCategory.Intro, 0L, 5_000L)

        assertThat(SponsorSkipPolicy.promptText(segment("a", 0L, 5_000L))).isEqualTo("恰饭/赞助广告片段，按确认键跳过")
        assertThat(SponsorSkipPolicy.promptText(intro)).isEqualTo("片头片段，按确认键跳过")
        assertThat(SponsorSkipPolicy.skippedTipText(intro)).isEqualTo("已跳过片头")
    }
}
