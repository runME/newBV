package dev.frost819.newbv.biliapi.entity.video

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 视频分段看点（章节）。
 *
 * 来自播放器信息接口 `/x/player/wbi/v2` 的 `view_points`：UP 主或平台给视频打的时间段标记。
 * 相邻段落首尾相接、覆盖整个视频，首段从 0 秒起；`from` / `to` 的单位是秒。
 *
 * @property type 看点类型；实测章节为 2，其余取值同样按章节展示
 * @property from 段落起始（秒）
 * @property to 段落结束（秒）
 * @property content 段落标题
 * @property imgUrl 段落封面
 * @property logoUrl 段落角标图，通常为空
 */
@Serializable
data class VideoViewPoint(
    val type: Int = 0,
    val from: Float = 0f,
    val to: Float = 0f,
    val content: String = "",
    @SerialName("imgUrl")
    val imgUrl: String = "",
    @SerialName("logoUrl")
    val logoUrl: String = "",
) {
    /** 段落起始（毫秒）。 */
    val fromMs: Long get() = (from * 1000f).toLong()

    /** 段落结束（毫秒）。 */
    val toMs: Long get() = (to * 1000f).toLong()
}
