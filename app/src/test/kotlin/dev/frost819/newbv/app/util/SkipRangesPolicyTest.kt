package dev.frost819.newbv.app.util

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.biliapi.entity.video.season.SkipRange
import dev.frost819.newbv.biliapi.entity.video.season.SkipRanges
import org.junit.jupiter.api.Test

/**
 * [SkipRangesPolicy] 的单元测试：片头 / 片尾自动跳过的判定规则。
 */
class SkipRangesPolicyTest {
    private val ranges =
        SkipRanges(
            intro = SkipRange(startMs = 0L, endMs = 90_000L),
            outro = SkipRange(startMs = 1_430_000L, endMs = 1_480_000L),
        )

    private fun evaluate(
        positionMs: Long,
        ranges: SkipRanges = this.ranges,
        skipIntro: Boolean = true,
        skipOutro: Boolean = true,
        introDone: Boolean = false,
        outroDone: Boolean = false,
    ) = SkipRangesPolicy.evaluate(positionMs, ranges, skipIntro, skipOutro, introDone, outroDone)

    @Test
    fun `position inside intro seeks to the end of intro`() {
        val decision = evaluate(positionMs = 30_000L)

        assertThat(decision).isEqualTo(SkipDecision(SkipSegment.Intro, targetMs = 90_000L))
    }

    @Test
    fun `position inside outro seeks to the end of outro`() {
        val decision = evaluate(positionMs = 1_450_000L)

        assertThat(decision).isEqualTo(SkipDecision(SkipSegment.Outro, targetMs = 1_480_000L))
    }

    @Test
    fun `position outside both ranges does nothing`() {
        assertThat(evaluate(positionMs = 600_000L)).isNull()
        // 范围终点不包含：已经停在片头结束处就不再跳
        assertThat(evaluate(positionMs = 90_000L)).isNull()
        assertThat(evaluate(positionMs = 1_480_000L)).isNull()
    }

    @Test
    fun `disabled switches suppress the matching range`() {
        assertThat(evaluate(positionMs = 30_000L, skipIntro = false)).isNull()
        assertThat(evaluate(positionMs = 1_450_000L, skipOutro = false)).isNull()
        // 只关一个，另一个照跳
        assertThat(evaluate(positionMs = 1_450_000L, skipIntro = false)?.segment).isEqualTo(SkipSegment.Outro)
        assertThat(evaluate(positionMs = 30_000L, skipOutro = false)?.segment).isEqualTo(SkipSegment.Intro)
    }

    @Test
    fun `done flags suppress the matching range`() {
        // 已经跳过一次，或用户拖回去过：不再跳
        assertThat(evaluate(positionMs = 30_000L, introDone = true)).isNull()
        assertThat(evaluate(positionMs = 1_450_000L, outroDone = true)).isNull()
    }

    @Test
    fun `empty ranges never skip`() {
        assertThat(evaluate(positionMs = 30_000L, ranges = SkipRanges.EMPTY)).isNull()
        assertThat(evaluate(positionMs = 30_000L, ranges = SkipRanges(intro = null, outro = null))).isNull()
    }

    @Test
    fun `intro wins when ranges overlap`() {
        val overlapping =
            SkipRanges(
                intro = SkipRange(0L, 100_000L),
                outro = SkipRange(50_000L, 120_000L),
            )

        assertThat(evaluate(positionMs = 60_000L, ranges = overlapping)?.segment).isEqualTo(SkipSegment.Intro)
    }

    @Test
    fun `skip range contains is half-open`() {
        val range = SkipRange(10_000L, 20_000L)

        assertThat(range.contains(9_999L)).isFalse()
        assertThat(range.contains(10_000L)).isTrue()
        assertThat(range.contains(19_999L)).isTrue()
        assertThat(range.contains(20_000L)).isFalse()
        assertThat(range.isValid).isTrue()
        assertThat(SkipRange(20_000L, 20_000L).isValid).isFalse()
        assertThat(SkipRange(30_000L, 20_000L).isValid).isFalse()
    }
}
