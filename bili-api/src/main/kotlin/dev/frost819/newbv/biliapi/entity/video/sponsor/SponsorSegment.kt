package dev.frost819.newbv.biliapi.entity.video.sponsor

/**
 * 空降助手的分段类别，即社区节点上的 `category` 值。
 *
 * 排列顺序不能改、新类别只能追加在末尾：设置里用「第几位」存成一个位掩码，重排之后用户存的偏好就对不上了。
 *
 * @property code 节点上的类别名
 */
enum class SponsorCategory(
    val code: String,
) {
    /** 恰饭、赞助广告。 */
    Sponsor("sponsor"),

    /** 片头：正片开始前的铺垫。 */
    Intro("intro"),

    /** 片尾：求三连、订阅之类的收尾。 */
    Outro("outro"),

    /** 自我推广：宣传自己的商品、课程、其它频道。 */
    SelfPromo("selfpromo"),

    /** 互动提醒：三连、关注、点赞提醒。 */
    Interaction("interaction"),

    /** 前情回顾、下集预告。 */
    Preview("preview"),

    /** 音乐视频里的非音乐部分（开场白、幕后）。 */
    MusicOffTopic("music_offtopic"),

    /** 凑时长的无意义片段。 */
    Filler("filler"),

    /** 会员专享、充电专属的提示。 */
    ExclusiveAccess("exclusive_access"),
    ;

    /** 这一类在位掩码里对应的位。 */
    val mask: Int
        get() = 1 shl ordinal

    companion object {
        /**
         * 默认勾选的类别。
         *
         * 与其它客户端的默认值一致：恰饭、片头、片尾、自我推广、互动提醒、预告。
         * 其余几类容易误伤正文，默认不勾。
         */
        val DEFAULT_MASK: Int =
            setOf(Sponsor, Intro, Outro, SelfPromo, Interaction, Preview).fold(0) { acc, category ->
                acc or
                    category.mask
            }

        /** 从节点上的类别名反查；不认识的返回 null。 */
        fun fromCode(code: String): SponsorCategory? = entries.firstOrNull { it.code == code }

        /** 位掩码里勾选了哪些类别；一位都没勾时返回空集。 */
        fun fromMask(mask: Int): Set<SponsorCategory> = entries.filterTo(mutableSetOf()) { mask and it.mask != 0 }
    }
}

/**
 * 社区节点给出的一个可跳过分段。
 *
 * @property id 节点上的分段 ID，用来记「这一段已经跳过」
 * @property category 类别
 * @property startMs 起点（毫秒）
 * @property endMs 终点（毫秒），大于 [startMs]
 * @property videoDurationMs 提交这一段时视频的时长（毫秒）；节点没给时为 0。视频后来被重新剪辑过的话，
 *   分段就对不上了，调用方拿它和实际时长比一下再决定用不用（见 [matchesDuration]）
 */
data class SponsorSegment(
    val id: String,
    val category: SponsorCategory,
    val startMs: Long,
    val endMs: Long,
    val videoDurationMs: Long = 0L,
) {
    /** 这一段的时长（毫秒）。 */
    val durationMs: Long
        get() = endMs - startMs

    /**
     * 播放位置是否落在这段里。半开区间 `[startMs, endMs)`：终点本身不算，跳过去之后不会再落进来。
     *
     * @param positionMs 播放位置（毫秒）
     */
    fun contains(positionMs: Long): Boolean = positionMs >= startMs && positionMs < endMs

    /**
     * 分段是否还适用于当前视频。
     *
     * 节点没给时长时无条件适用；给了就要求与实际时长相差不超过 [SponsorSegment.DURATION_TOLERANCE_MS]，
     * 否则说明视频被重新剪辑过，分段的起止已经不可信。
     *
     * @param durationMs 播放器给出的视频总时长（毫秒）
     */
    fun matchesDuration(durationMs: Long): Boolean =
        videoDurationMs <= 0L || kotlin.math.abs(videoDurationMs - durationMs) <= DURATION_TOLERANCE_MS

    companion object {
        /** 分段记录的视频时长与实际时长允许的偏差（毫秒）。 */
        const val DURATION_TOLERANCE_MS = 2_000L
    }
}
