@file:OptIn(UnstableApi::class)

package dev.frost819.newbv.player.impl.exo

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener

/*
 * 滑动窗口吞吐计。
 *
 * media3 的 TransferListener 是 UnstableApi，整文件统一 OptIn（标在顶层声明上 lint 不认）。
 */

/**
 * 滑动窗口吞吐计：把 [TransferListener] 上报的网络字节数换算成「字节 / 秒」。
 *
 * 按 [bucketMs] 分桶、只保留最近 [bucketCount] 个桶。读数 = 窗口内字节总数 ÷ 实际流逝的时间，
 * 窗口还没填满时按已流逝的时间算，所以起播瞬间的读数不会被摊薄；窗口里没有流量时为 0。
 * 流量停下之后读数随时间衰减、滑出窗口后归零——调试面板上看到的就是「此刻还在传多少」，
 * 而不是 media3 给自适应码率用的那种平滑估计值（那种值在缓冲满、停止下载之后很久都不归零）。
 *
 * 只统计网络传输：asset / 本地文件不走网络，算进去会把「网速」带偏。
 * media3 在加载线程上回调、读数在主线程上取，两边都持有同一把锁。
 *
 * @param bucketMs 每个桶覆盖的时长（毫秒）
 * @param bucketCount 保留的桶数，窗口总长为 [bucketMs] × [bucketCount]
 * @param clock 单调时钟（毫秒），默认 [SystemClock.elapsedRealtime]；测试里注入虚拟时钟
 */
internal class SlidingWindowThroughput(
    private val bucketMs: Long = DEFAULT_BUCKET_MS,
    private val bucketCount: Int = DEFAULT_BUCKET_COUNT,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : TransferListener {
    private val bucketBytes = LongArray(bucketCount)

    /** 各桶对应的周期序号（`时间 / bucketMs`），[PERIOD_EMPTY] 表示空桶。 */
    private val bucketPeriods = LongArray(bucketCount) { PERIOD_EMPTY }

    init {
        require(bucketMs > 0 && bucketCount > 0) { "bucketMs and bucketCount must be positive" }
    }

    override fun onTransferInitializing(
        source: DataSource,
        dataSpec: DataSpec,
        isNetwork: Boolean,
    ) = Unit

    override fun onTransferStart(
        source: DataSource,
        dataSpec: DataSpec,
        isNetwork: Boolean,
    ) = Unit

    override fun onTransferEnd(
        source: DataSource,
        dataSpec: DataSpec,
        isNetwork: Boolean,
    ) = Unit

    override fun onBytesTransferred(
        source: DataSource,
        dataSpec: DataSpec,
        isNetwork: Boolean,
        bytesTransferred: Int,
    ) {
        if (!isNetwork || bytesTransferred <= 0) return
        record(bytesTransferred.toLong(), clock())
    }

    /** 当前窗口内的平均吞吐（字节 / 秒），窗口内没有流量时为 0。 */
    fun bytesPerSecond(): Long = bytesPerSecondAt(clock())

    /** 把 [bytes] 记到 [nowMs] 所在的桶里；该桶还在窗口内就累加，已被下一轮复用就先清零。 */
    @Synchronized
    internal fun record(
        bytes: Long,
        nowMs: Long,
    ) {
        val period = nowMs / bucketMs
        val index = (period % bucketCount).toInt()
        if (bucketPeriods[index] != period) {
            bucketPeriods[index] = period
            bucketBytes[index] = 0L
        }
        bucketBytes[index] += bytes
    }

    /**
     * [nowMs] 时刻的读数（字节 / 秒）。
     *
     * 流逝时间从窗口内最老的桶的起点算起：窗口没填满时读数反映的是这一小段的真实速度；
     * 但至少按一个桶算，否则刚开始传、只过了几十毫秒时读数会被放大十几倍。
     */
    @Synchronized
    internal fun bytesPerSecondAt(nowMs: Long): Long {
        val currentPeriod = nowMs / bucketMs
        var totalBytes = 0L
        var oldestPeriod = PERIOD_EMPTY
        for (i in 0 until bucketCount) {
            val period = bucketPeriods[i]
            if (period == PERIOD_EMPTY || period + bucketCount <= currentPeriod) continue
            totalBytes += bucketBytes[i]
            if (oldestPeriod == PERIOD_EMPTY || period < oldestPeriod) oldestPeriod = period
        }
        if (totalBytes <= 0L) return 0L
        val elapsedMs = (nowMs - oldestPeriod * bucketMs).coerceIn(bucketMs, bucketMs * bucketCount)
        return totalBytes * 1000L / elapsedMs
    }

    private companion object {
        const val DEFAULT_BUCKET_MS = 500L
        const val DEFAULT_BUCKET_COUNT = 6
        const val PERIOD_EMPTY = -1L
    }
}
