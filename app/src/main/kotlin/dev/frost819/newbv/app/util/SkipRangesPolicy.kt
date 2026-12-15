package dev.frost819.newbv.app.util

import dev.frost819.newbv.biliapi.entity.video.season.SkipRanges

/** 可自动跳过的段落。 */
enum class SkipSegment {
    /** 片头。 */
    Intro,

    /** 片尾。 */
    Outro,
}

/**
 * 一次自动跳过的决定。
 *
 * @property segment 跳的是哪一段
 * @property targetMs 跳到哪里（毫秒），即该段的终点
 */
data class SkipDecision(
    val segment: SkipSegment,
    val targetMs: Long,
)

/**
 * 片头 / 片尾自动跳过的判定（纯函数，无副作用）。
 *
 * 规则：
 * - 设置里关掉的段不跳
 * - 本集已经跳过、或用户自己拖回去过的段不再跳（`done` 为 true）
 * - 播放位置落在范围内才跳，目标是范围终点；片尾终点接近总时长时，跳过去后播放器自然播完
 * - 片头优先于片尾（两段重叠或服务端给了异常数据时先处理片头）
 */
object SkipRangesPolicy {
    /**
     * 判断当前是否需要跳过。
     *
     * @param positionMs 当前播放位置（毫秒）
     * @param ranges 服务端为本集下发的片头 / 片尾范围；为空时什么都不跳
     * @param skipIntroEnabled 设置：是否自动跳过片头
     * @param skipOutroEnabled 设置：是否自动跳过片尾
     * @param introDone 本集片头是否已跳过或已被用户取消
     * @param outroDone 本集片尾是否已跳过或已被用户取消
     * @return 需要跳过时的决定；不需要时为 null
     */
    fun evaluate(
        positionMs: Long,
        ranges: SkipRanges,
        skipIntroEnabled: Boolean,
        skipOutroEnabled: Boolean,
        introDone: Boolean,
        outroDone: Boolean,
    ): SkipDecision? {
        val intro = ranges.intro
        if (skipIntroEnabled && !introDone && intro != null && intro.contains(positionMs)) {
            return SkipDecision(SkipSegment.Intro, intro.endMs)
        }
        val outro = ranges.outro
        if (skipOutroEnabled && !outroDone && outro != null && outro.contains(positionMs)) {
            return SkipDecision(SkipSegment.Outro, outro.endMs)
        }
        return null
    }
}
