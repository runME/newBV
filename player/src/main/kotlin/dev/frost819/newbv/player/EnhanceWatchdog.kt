package dev.frost819.newbv.player

/**
 * 端侧画质增强的掉帧看门狗。
 *
 * 效果管线跟不上时 Media3 会丢帧，攒够一批才回调（见
 * [androidx.media3.exoplayer.AnalyticsListener.onDroppedVideoFrames]）。
 * 每收到一批、且丢得够密集，就降一档：「锐化 + 放大」→「只锐化」→ 关闭。
 *
 * 丢帧数是累计的，解码器跟不上时的零星丢帧也算在里面。所以只看密度：一批是在几秒到几十秒内
 * 丢完的，才像是 GPU 跟不上；摊在几分钟里丢完的，与增强无关，降档也救不了。
 *
 * 只锐化几乎不占 GPU：降到它之后还密集丢帧，说明瓶颈多半不在增强，但仍然再降一次直接关掉——
 * 把视频通路原样还给显示通路，是唯一能保证回到开启前表现的做法。
 */
internal class EnhanceWatchdog {
    /** 增强档位，成本从高到低。 */
    enum class Tier {
        /** 锐化 + 双三次放大。 */
        Full,

        /** 只锐化，缩放交回显示通路。 */
        SharpenOnly,

        /** 关闭。 */
        Off,
    }

    /** 当前档位。 */
    var tier: Tier = Tier.Full
        private set

    /** 重置为最高档（用户重新设置增强时调用）。 */
    fun reset() {
        tier = Tier.Full
    }

    /**
     * 效果管线报告了一批掉帧；够密集才降一档。
     *
     * @param droppedFrames 这一批丢了多少帧
     * @param elapsedMs 这批帧是从多久开始丢的（Media3 从起播或上一批回调时开始计时）
     * @return 是否发生了降档；丢得零星、或已经在最低档时返回 false。
     */
    fun onDroppedFrames(
        droppedFrames: Int,
        elapsedMs: Long,
    ): Boolean {
        if (droppedFrames <= 0) return false
        val dropsPerSecond =
            if (elapsedMs > 0) {
                droppedFrames * 1000f / elapsedMs
            } else {
                Float.POSITIVE_INFINITY
            }
        if (dropsPerSecond < DROP_RATE_THRESHOLD_PER_SECOND) return false

        val next =
            when (tier) {
                Tier.Full -> Tier.SharpenOnly
                Tier.SharpenOnly -> Tier.Off
                Tier.Off -> Tier.Off
            }
        val degraded = next != tier
        tier = next
        return degraded
    }

    private companion object {
        /** 每秒至少丢这么多帧，才算增强造成的：25fps 的视频每秒丢 1 帧已经能看出卡顿。 */
        private const val DROP_RATE_THRESHOLD_PER_SECOND = 1f
    }
}
