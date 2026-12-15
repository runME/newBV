package dev.frost819.newbv.app.entity.player

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dev.frost819.newbv.biliapi.http.entity.danmaku.DanmakuData
import org.junit.jupiter.api.Test

/**
 * 弹幕热力的单元测试：按秒直方图与归一化累加器。
 */
class DanmakuHeatmapTest {
    private fun danmaku(
        id: Long,
        timeSec: Float,
    ) = DanmakuData(
        time = timeSec,
        type = 1,
        size = 25,
        color = 0xFFFFFF,
        timestamp = 0,
        pool = 0,
        midHash = "hash",
        dmid = id,
        level = 0,
        text = "dm-$id",
    )

    @Test
    fun `histogram counts danmaku per second and clamps out-of-range times`() {
        val counts =
            histogramOf(
                segment =
                    listOf(
                        danmaku(1, 10.2f),
                        danmaku(2, 10.9f),
                        danmaku(3, 20f),
                        danmaku(4, -5f),
                        danmaku(5, 999f),
                    ),
                segmentSeconds = 360,
            )

        assertThat(counts.size).isEqualTo(360)
        assertThat(counts[10]).isEqualTo(2)
        assertThat(counts[20]).isEqualTo(1)
        // 负数按 0 秒计，超出分段的时间丢弃
        assertThat(counts[0]).isEqualTo(1)
        assertThat(counts.sum()).isEqualTo(4)
    }

    @Test
    fun `histogram with non-positive segment seconds falls back to one second`() {
        val counts = histogramOf(listOf(danmaku(1, 3f)), segmentSeconds = 0)

        assertThat(counts.size).isEqualTo(1)
        assertThat(counts[0]).isEqualTo(0)
    }

    @Test
    fun `builder without any segment yields all-zero density with metadata span`() {
        val heatmap = DanmakuHeatmapBuilder(segmentSizeMs = 360_000L, segmentTotal = 3).build()

        assertThat(heatmap.density.size).isEqualTo(DanmakuHeatmap.BUCKET_COUNT)
        assertThat(heatmap.density.all { it == 0f }).isTrue()
        assertThat(heatmap.spanMs).isEqualTo(1_080_000L)
    }

    @Test
    fun `builder normalizes against the busiest bucket across segments`() {
        val builder = DanmakuHeatmapBuilder(segmentSizeMs = 360_000L, segmentTotal = 3)
        builder.add(1, histogramOf(listOf(danmaku(1, 10f), danmaku(2, 10.5f), danmaku(3, 20f)), 360))
        builder.add(2, histogramOf(listOf(danmaku(4, 5f)), 360))

        val heatmap = builder.build()

        assertThat(heatmap.spanMs).isEqualTo(1_080_000L)
        // 1080 秒 / 240 桶 = 4.5 秒一桶：10 秒与 10.5 秒同桶（2 条，最热）、20 秒 1 条、第 2 段第 5 秒处 1 条
        val bucketOf10s = (10_000.0 / (1_080_000.0 / DanmakuHeatmap.BUCKET_COUNT)).toInt()
        val bucketOf20s = (20_000.0 / (1_080_000.0 / DanmakuHeatmap.BUCKET_COUNT)).toInt()
        // 第 2 段第 5 秒：从整段视频开头算是 360 + 5 秒
        val bucketOf365s = ((360_000.0 + 5_000.0) / (1_080_000.0 / DanmakuHeatmap.BUCKET_COUNT)).toInt()
        assertThat(heatmap.density[bucketOf10s]).isEqualTo(1f)
        assertThat(heatmap.density[bucketOf20s]).isEqualTo(0.5f)
        assertThat(heatmap.density[bucketOf365s]).isEqualTo(0.5f)
        assertThat(heatmap.density.sum()).isWithin(1e-6f).of(2f)
    }

    @Test
    fun `builder without total estimates span from the last registered segment`() {
        val builder = DanmakuHeatmapBuilder(segmentSizeMs = 360_000L, segmentTotal = 0)

        assertThat(builder.build().spanMs).isEqualTo(360_000L)

        builder.add(4, histogramOf(listOf(danmaku(1, 1f)), 360))
        assertThat(builder.build().spanMs).isEqualTo(1_440_000L)
        assertThat(builder.size).isEqualTo(1)
        assertThat(builder.contains(4)).isTrue()
        assertThat(builder.contains(3)).isFalse()
    }

    @Test
    fun `builder overwrites a segment registered twice`() {
        val builder = DanmakuHeatmapBuilder(segmentSizeMs = 60_000L, segmentTotal = 1)
        builder.add(1, histogramOf(listOf(danmaku(1, 1f), danmaku(2, 1f)), 60))
        builder.add(1, histogramOf(listOf(danmaku(1, 30f)), 60))

        val heatmap = builder.build()

        assertWithMessage("density sums to the second registration only").that(heatmap.density.sum()).isEqualTo(1f)
        assertThat(builder.size).isEqualTo(1)
    }

    @Test
    fun `every bucket maps inside the fixed count for long videos`() {
        // 6 小时、60 段，最后一秒也要落在最后一个桶里，不能越界
        val builder = DanmakuHeatmapBuilder(segmentSizeMs = 360_000L, segmentTotal = 60)
        val last = IntArray(360)
        last[359] = 7
        builder.add(60, last)

        val heatmap = builder.build()

        assertThat(heatmap.density[DanmakuHeatmap.BUCKET_COUNT - 1]).isEqualTo(1f)
        assertThat(heatmap.spanMs).isEqualTo(21_600_000L)
    }
}
