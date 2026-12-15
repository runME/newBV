package dev.frost819.newbv.biliapi.http.entity.video

import dev.frost819.newbv.biliapi.entity.video.VideoAiSummary
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject

/**
 * `/x/web-interface/view/conclusion/get` 的 `data`。
 *
 * 只做宽松承载，字段都允许缺；业务含义在 [toSummary]：
 * - `code`：-1 不支持 AI 摘要（敏感内容等）、0 有摘要、1 无摘要（未识别到语音）；
 *   `code == 1` 且 `stid == 0` 表示服务端刚把视频排进总结队列，稍后再查会有
 * - `model_result`：**多数情况下是一个 JSON 字符串**而不是对象（web 端自己再 parse 一遍），
 *   两种形态都要认
 * - `stid`：文档写的是字符串，`code == 1` 时可能是数字 0
 *
 * @property code 业务码，见上
 * @property modelResult 摘要内容，对象或 JSON 字符串
 * @property stid 摘要 ID
 * @property likeNum 点赞数
 * @property dislikeNum 点踩数
 */
@Serializable
data class VideoAiSummaryResponse(
    val code: Int? = null,
    @SerialName("model_result") val modelResult: JsonElement? = null,
    val stid: JsonElement? = null,
    @SerialName("like_num") val likeNum: Int = 0,
    @SerialName("dislike_num") val dislikeNum: Int = 0,
) {
    /**
     * 解析成 [VideoAiSummary]。
     *
     * @return 有摘要时返回；不支持、无摘要、内容为空或结构不对时为 null，不抛异常
     */
    fun toSummary(): VideoAiSummary? {
        if (code != CODE_HAS_SUMMARY) return null
        val model = parseModelResult(modelResult) ?: return null
        val summary = model.stringOf("summary")?.trim().orEmpty()
        if (summary.isEmpty()) return null
        val sections =
            (model["outline"] as? JsonArray)
                ?.mapNotNull { element ->
                    val obj = element as? JsonObject ?: return@mapNotNull null
                    val title = obj.stringOf("title")?.trim().orEmpty()
                    val parts =
                        (obj["part_outline"] as? JsonArray)
                            ?.mapNotNull { part ->
                                val partObj = part as? JsonObject ?: return@mapNotNull null
                                val content = partObj.stringOf("content")?.trim().orEmpty()
                                if (content.isEmpty()) return@mapNotNull null
                                VideoAiSummary.Part(
                                    timestampSec = partObj.longOf("timestamp") ?: 0L,
                                    content = content,
                                )
                            }.orEmpty()
                    // 没有标题也没有要点的空段落没有展示价值
                    if (title.isEmpty() && parts.isEmpty()) return@mapNotNull null
                    VideoAiSummary.Section(
                        title = title,
                        timestampSec = obj.longOf("timestamp") ?: 0L,
                        parts = parts,
                    )
                }.orEmpty()
        return VideoAiSummary(
            summary = summary,
            outline = sections,
            stid = stid?.let { (it as? JsonPrimitive)?.content }.orEmpty(),
        )
    }

    companion object {
        /** 有摘要的业务码。 */
        const val CODE_HAS_SUMMARY = 0

        private val lenientJson =
            Json {
                ignoreUnknownKeys = true
                isLenient = true
            }

        /**
         * 把 `model_result` 归一成一个对象：本来就是对象就直接用，是 JSON 字符串就再 parse 一遍。
         *
         * @return 解析不出来、不是对象时为 null
         */
        fun parseModelResult(element: JsonElement?): JsonObject? {
            val direct = element as? JsonObject
            if (direct != null) return direct
            val text = (element as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            return runCatching { lenientJson.parseToJsonElement(text).jsonObject }.getOrNull()
        }

        private fun JsonObject.stringOf(key: String): String? = (this[key] as? JsonPrimitive)?.content

        private fun JsonObject.longOf(key: String): Long? {
            val primitive = this[key] as? JsonPrimitive ?: return null
            return primitive.doubleOrNull?.toLong()
        }
    }
}
