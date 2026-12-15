package dev.frost819.newbv.biliapi.entity.video.season

/**
 * 一段可跳过的时间范围（毫秒）。
 *
 * 用于番剧片头 / 片尾：起点包含、终点不包含，与播放位置的半开区间语义一致，
 * 跳过时把播放位置定位到 [endMs] 即可。
 *
 * @property startMs 范围起点（毫秒）
 * @property endMs 范围终点（毫秒）
 */
data class SkipRange(
    val startMs: Long,
    val endMs: Long,
) {
    /** 终点在起点之后才算有效；服务端给出空段或倒序段时视为没有。 */
    val isValid: Boolean get() = endMs > startMs

    /** [timeMs] 是否落在范围内。 */
    fun contains(timeMs: Long): Boolean = timeMs >= startMs && timeMs < endMs
}

/**
 * 番剧分集的片头 / 片尾时间范围。
 *
 * 由服务端按分集下发（见 [dev.frost819.newbv.biliapi.http.BiliHttpApi.getPgcSeasonUserStatus]），
 * 两段都可能缺失；接口未下发或解析失败时为 [EMPTY]。
 *
 * @property intro 片头范围；没有片头时为 null
 * @property outro 片尾范围；没有片尾时为 null
 */
data class SkipRanges(
    val intro: SkipRange? = null,
    val outro: SkipRange? = null,
) {
    /** 两段都没有：没有可跳过的内容。 */
    val isEmpty: Boolean get() = intro == null && outro == null

    companion object {
        /** 没有任何可跳过内容的空范围。 */
        val EMPTY = SkipRanges()
    }
}
