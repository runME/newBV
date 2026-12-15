package dev.frost819.newbv.biliapi.http.entity.season

import dev.frost819.newbv.biliapi.entity.video.season.SkipRange
import dev.frost819.newbv.biliapi.entity.video.season.SkipRanges
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * 番剧用户观看状态（`GET /pgc/view/web/season/user/status`）的响应体。
 *
 * 服务端在这里按分集下发片头 / 片尾的时间范围，网页端播放器据此提供「跳过片头 / 片尾」。
 * `progress` 的字段随版本变化较大（观看记录、付费提示等），这里不整体建模，
 * 只保留原始结构，由 [parseSkipRanges] 宽松地取出需要的两段。
 *
 * @property progress 观看记录与分段信息；未登录或接口未下发时为 null
 */
@Serializable
data class PgcSeasonUserStatusResponse(
    val progress: JsonElement? = null,
)

/**
 * 从用户观看状态里取片头 / 片尾范围。
 *
 * 两种写法都认：`[start, end]` 两元素数组，或 `{"start": …, "end": …}` / `{"from": …, "to": …}` 对象；
 * 单位是秒，内部换成毫秒。显式的 `hasIntro` / `hasOutro`（或下划线写法）为 false 时忽略对应段。
 * 任何字段缺失、类型不符、范围无效（终点不大于起点）都按「没有这一段」处理，不抛异常。
 *
 * @param progress 响应里的 `progress` 节点
 * @return 解析出的范围；什么都没有时为 [SkipRanges.EMPTY]
 */
internal fun parseSkipRanges(progress: JsonElement?): SkipRanges {
    val obj = progress as? JsonObject ?: return SkipRanges.EMPTY
    return SkipRanges(
        intro = obj.skipRange("intro", "hasIntro", "has_intro"),
        outro = obj.skipRange("outro", "hasOutro", "has_outro"),
    )
}

private fun JsonObject.skipRange(
    rangeKey: String,
    vararg flagKeys: String,
): SkipRange? {
    if (flagKeys.any { key -> this[key].isExplicitlyFalse() }) return null
    val range =
        when (val element = this[rangeKey]) {
            is JsonArray -> {
                if (element.size >= 2) skipRangeOf(element[0], element[1]) else null
            }

            is JsonObject -> skipRangeOf(element["start"] ?: element["from"], element["end"] ?: element["to"])

            else -> null
        }
    return range?.takeIf { it.isValid }
}

/** 标志位明确表示「没有」：布尔 false 或 B 站惯用的 0；缺省或其它取值都不算。 */
private fun JsonElement?.isExplicitlyFalse(): Boolean {
    val primitive = this as? JsonPrimitive ?: return false
    primitive.booleanOrNull?.let { return !it }
    return primitive.content == "0"
}

private fun skipRangeOf(
    start: JsonElement?,
    end: JsonElement?,
): SkipRange? {
    val startMs = start?.asMillis() ?: return null
    val endMs = end?.asMillis() ?: return null
    return SkipRange(startMs = startMs, endMs = endMs)
}

/** 把秒（整数或小数）换成毫秒；不是数字时为 null。 */
private fun JsonElement.asMillis(): Long? =
    (this as? JsonPrimitive)?.content?.toDoubleOrNull()?.let { (it * 1000f).toLong() }
