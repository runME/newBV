package dev.frost819.newbv.app.entity.player

import dev.frost819.newbv.biliapi.http.entity.danmaku.DanmakuData

/**
 * 弹幕热力：高能进度条的数据。
 *
 * 把整段视频按固定桶数切开，每个桶是对应时间段内弹幕条数的归一化密度（0..1，最大处为 1）。
 * 弹幕是分段加载的，这里逐段累加、随时可以出图：只有一部分分段时热力先覆盖那一段，
 * 后面的分段到了再更新。
 *
 * @property density 各桶密度，长度固定为 [BUCKET_COUNT]；没有任何数据时全为 0
 * @property spanMs 热力覆盖的总时长（毫秒），即分段大小 × 分段数。画在进度条上时要按它与
 *   视频实际时长的比换算横向位置：最后一个分段通常只占一部分，热力的跨度会比视频略长
 */
class DanmakuHeatmap(
    val density: FloatArray,
    val spanMs: Long,
) {
    companion object {
        /** 桶数：按进度条横向像素数取的够用值，再多也画不出来。 */
        const val BUCKET_COUNT = 240
    }
}

/**
 * 把一个分段的弹幕按秒计数。
 *
 * 落在分段范围之外的时间（服务端偶有给出）按边界截断；负数按 0 秒计。
 *
 * @param segment 分段内的弹幕
 * @param segmentSeconds 分段时长（秒）；小于 1 时按 1 秒计
 * @return 每秒弹幕条数，下标是分段内的秒偏移
 */
internal fun histogramOf(
    segment: List<DanmakuData>,
    segmentSeconds: Int,
): IntArray {
    val seconds = segmentSeconds.coerceAtLeast(1)
    val counts = IntArray(seconds)
    for (item in segment) {
        val second = item.time.toInt().coerceAtLeast(0)
        if (second >= seconds) continue
        counts[second]++
    }
    return counts
}

/**
 * [DanmakuHeatmap] 的累加器。
 *
 * 按分段登记每秒计数，[build] 时归并到固定桶数并归一化。不是线程安全的：弹幕分段在
 * 同一个协程里串行处理，调用方不必加锁。
 *
 * @param segmentSizeMs 分段时长（毫秒），以 dm/view 元数据为准
 * @param segmentTotal 分段总数；0 表示未知，[build] 时按已登记的最大段号估算跨度
 */
internal class DanmakuHeatmapBuilder(
    private val segmentSizeMs: Long,
    private val segmentTotal: Int,
) {
    /** 分段号 → 该段每秒计数（从 1 开始编号，与接口一致）。 */
    private val perSegment = sortedMapOf<Int, IntArray>()

    /** 这个分段是否已经登记过。 */
    fun contains(segmentIndex: Int): Boolean = perSegment.containsKey(segmentIndex)

    /** 登记一个分段的每秒计数；重复登记同一分段时覆盖。 */
    fun add(
        segmentIndex: Int,
        counts: IntArray,
    ) {
        perSegment[segmentIndex] = counts
    }

    /** 已登记的分段数。 */
    val size: Int get() = perSegment.size

    /**
     * 归并成固定桶数的归一化密度。
     *
     * 没有任何数据时返回全 0、跨度按元数据算的热力（调用方据此决定画不画）。
     */
    fun build(): DanmakuHeatmap {
        val sizeMs = segmentSizeMs.coerceAtLeast(1L)
        val segments =
            when {
                segmentTotal > 0 -> segmentTotal
                // 总数未知：按最后一个有数据的分段估算，后面没加载的部分只能是空的
                perSegment.isNotEmpty() -> perSegment.lastKey()
                else -> 1
            }
        val spanMs = sizeMs * segments
        val density = FloatArray(DanmakuHeatmap.BUCKET_COUNT)
        if (perSegment.isEmpty()) return DanmakuHeatmap(density, spanMs)

        // 每个桶覆盖的时长（毫秒，可以是小数）：桶 i 覆盖 [i * bucketMs, (i + 1) * bucketMs)
        val bucketMs = spanMs.toDouble() / DanmakuHeatmap.BUCKET_COUNT
        var max = 0f
        for ((segmentIndex, counts) in perSegment) {
            val segmentStartMs = (segmentIndex - 1).toDouble() * sizeMs
            for (second in counts.indices) {
                val count = counts[second]
                if (count == 0) continue
                val timeMs = segmentStartMs + second * 1000.0
                val bucket = (timeMs / bucketMs).toInt().coerceIn(0, DanmakuHeatmap.BUCKET_COUNT - 1)
                density[bucket] += count
                if (density[bucket] > max) max = density[bucket]
            }
        }
        if (max > 0f) {
            for (i in density.indices) density[i] /= max
        }
        return DanmakuHeatmap(density, spanMs)
    }
}
