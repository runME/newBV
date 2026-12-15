package dev.frost819.newbv.biliapi.entity.video

/**
 * 视频的 AI 总结（B 站服务端生成，见 bilibili-API-collect `docs/video/summary.md`）。
 *
 * @property summary 概括整个视频的一段文字
 * @property outline 分段提纲，按时间顺序；只有摘要时为空
 * @property stid 摘要 ID，点赞 / 点踩时要用
 */
data class VideoAiSummary(
    val summary: String,
    val outline: List<Section>,
    val stid: String,
) {
    /**
     * 提纲里的一段。
     *
     * @property title 段落标题
     * @property timestampSec 段落起始时间（秒），点它跳到那里
     * @property parts 这一段里的要点
     */
    data class Section(
        val title: String,
        val timestampSec: Long,
        val parts: List<Part>,
    )

    /**
     * 段落里的一个要点。
     *
     * @property timestampSec 要点起始时间（秒）
     * @property content 小结内容
     */
    data class Part(
        val timestampSec: Long,
        val content: String,
    )
}
