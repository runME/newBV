package dev.frost819.newbv.app.util

import dev.frost819.newbv.app.ui.component.settings.displayName
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorSegment

/**
 * 空降助手的判定（纯函数，无副作用）。
 *
 * 两件事：
 * - 播放位置落在哪个还没处理过的分段里（自动跳过和手动提示问的是同一个问题）
 * - 用户自己拖到了哪些分段里（这些分段不再跳）
 *
 * 分段记录的视频时长和实际时长对不上的（视频后来被重新剪辑过）一律不采用，见 [SponsorSegment.matchesDuration]。
 */
object SponsorSkipPolicy {
    /**
     * 播放位置落在哪个还没处理过的分段里。
     *
     * @param positionMs 播放位置（毫秒）
     * @param segments 社区节点给当前分 P 的分段
     * @param done 已经跳过、或用户自己拖进去过的分段 ID
     * @param durationMs 播放器给出的总时长（毫秒）；总时长还不知道时传 0，此时只采用没记录时长的分段
     * @return 命中的分段；没有时为 null
     */
    fun segmentAt(
        positionMs: Long,
        segments: List<SponsorSegment>,
        done: Set<String>,
        durationMs: Long,
    ): SponsorSegment? =
        segments.firstOrNull {
            it.id !in done &&
                it.matchesDuration(durationMs) &&
                it.contains(positionMs)
        }

    /**
     * 一个位置被哪些分段盖住。用户拖到这个位置时，这些分段都不该再跳。
     *
     * @param positionMs 位置（毫秒）
     * @param segments 社区节点给当前分 P 的分段
     * @param durationMs 播放器给出的总时长（毫秒），含义同 [segmentAt]
     * @return 盖住这个位置的分段；没有时为空列表
     */
    fun segmentsAt(
        positionMs: Long,
        segments: List<SponsorSegment>,
        durationMs: Long,
    ): List<SponsorSegment> = segments.filter { it.matchesDuration(durationMs) && it.contains(positionMs) }

    /**
     * 跳过分段后落到哪里。
     *
     * 分段终点就是落点；终点已经到了视频末尾（比如片尾的分段）时落在总时长前一点的位置上——
     * 正好落在末尾的话播放器立刻判播完，连播会直接切走，观众来不及看到「已跳过」的提示。
     *
     * @param segment 要跳过的分段
     * @param durationMs 播放器给出的总时长（毫秒）
     * @return 落点（毫秒）
     */
    fun skipTarget(
        segment: SponsorSegment,
        durationMs: Long,
    ): Long {
        if (durationMs <= 0L) return segment.endMs
        return segment.endMs.coerceAtMost((durationMs - END_MARGIN_MS).coerceAtLeast(0L))
    }

    /**
     * 手动提示模式的提示文案：播到了 [segment] 里，等用户决定。
     *
     * @param segment 当前命中的分段
     */
    fun promptText(segment: SponsorSegment): String = "${segment.category.displayName}片段，按确认键跳过"

    /**
     * 跳过之后的提示文案，自动跳过与手动跳过共用。
     *
     * @param segment 刚跳过的分段
     */
    fun skippedTipText(segment: SponsorSegment): String = "已跳过${segment.category.displayName}"

    /** 离视频末尾至少留这么多（毫秒），见 [skipTarget]。 */
    const val END_MARGIN_MS = 1_000L
}
