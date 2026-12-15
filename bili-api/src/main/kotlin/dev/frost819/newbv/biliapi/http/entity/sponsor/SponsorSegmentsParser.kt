package dev.frost819.newbv.biliapi.http.entity.sponsor

import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorCategory
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorSegment
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.roundToLong

/**
 * 社区节点 `GET /api/skipSegments` 响应体的解析。
 *
 * 响应是一个数组，每项形如
 * `{"UUID":"…","actionType":"skip","category":"sponsor","cid":"137649199","segment":[12.5,40.2],"videoDuration":213.4,"votes":3}`。
 *
 * 节点是别人架的，响应什么形状都可能出现，所以这里**从不抛异常**：整体不是 JSON 数组就当没有分段，
 * 单项不合格就丢掉那一项，其余照常。丢的规则（与其它客户端一致）：
 * - `actionType` 不是 `skip`，或 `cid` 与请求的不一致——那是别的分 P 的分段，跳了就是误伤正文
 * - 类别不在请求的范围内，或类别名不认识
 * - 起止不是两个有限的秒数、起点为负、终点不大于起点、终点超过 7 天
 * - 被踩的分段（`votes` 小于 0）
 * - `UUID` 重复的后者
 */
object SponsorSegmentsParser {
    /** 一次最多接受的分段数，按起点排好序后取前这么多。 */
    const val MAX_SEGMENTS = 512

    /** 响应体长度上限（字符），超过就不解析。 */
    const val MAX_BODY_LENGTH = 512 * 1024

    /** 最多检查多少个数组项，免得对方回一个超长数组时白跑一趟。 */
    private const val MAX_ROWS_TO_SCAN = 4 * MAX_SEGMENTS

    /** 一周内的秒数；再长的终点不可信。 */
    private const val MAX_END_SECONDS = 7.0 * 24 * 3600

    private const val MAX_ID_LENGTH = 128

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 解析响应体。
     *
     * @param body 响应体原文
     * @param cid 请求的分 P 号，用来逐项核对
     * @param categories 请求的类别，只保留这些类别的分段
     * @return 合格的分段，按起点升序；没有任何合格分段时为空列表
     */
    fun parse(
        body: String,
        cid: Long,
        categories: Collection<SponsorCategory>,
    ): List<SponsorSegment> {
        if (body.isBlank() || body.length > MAX_BODY_LENGTH || categories.isEmpty()) return emptyList()

        val root =
            runCatching { json.parseToJsonElement(body) }.getOrNull()
                ?: return emptyList()
        if (root !is JsonArray) return emptyList()

        val wanted = categories.toSet()
        val seenIds = HashSet<String>()
        val segments = ArrayList<SponsorSegment>()
        for (index in 0 until minOf(root.size, MAX_ROWS_TO_SCAN)) {
            val row = root[index]
            if (row !is JsonObject) continue

            // 不是「跳过」类型的动作（比如高能点标记）不能拿来跳
            if (row.stringOf("actionType") != "skip") continue
            if (row.stringOf("cid") != cid.toString()) continue

            val category = row.stringOf("category")?.let(SponsorCategory::fromCode) ?: continue
            if (category !in wanted) continue

            val id = row.stringOf("UUID")?.takeIf { it.isNotEmpty() && it.length <= MAX_ID_LENGTH } ?: continue
            if (!seenIds.add(id)) continue

            val range = row["segment"]
            if (range !is JsonArray || range.size != 2) continue
            val startSeconds = range[0].secondsOrNull() ?: continue
            val endSeconds = range[1].secondsOrNull() ?: continue
            if (startSeconds < 0.0 || endSeconds <= startSeconds || endSeconds > MAX_END_SECONDS) continue

            val votes = row["votes"]?.secondsOrNull()
            if (votes != null && votes < 0.0) continue

            val durationSeconds = row["videoDuration"]?.secondsOrNull()
            segments +=
                SponsorSegment(
                    id = id,
                    category = category,
                    startMs = secondsToMs(startSeconds),
                    endMs = secondsToMs(endSeconds),
                    videoDurationMs =
                        if (durationSeconds == null ||
                            durationSeconds < 0.0
                        ) {
                            0L
                        } else {
                            secondsToMs(durationSeconds)
                        },
                )
        }

        return segments.sortedBy { it.startMs }.take(MAX_SEGMENTS)
    }

    /**
     * 标识字段的值。节点上有的字段是字符串、有的是数字（`cid` 两种都见过），所以字符串和数字都认；
     * 缺失、为空白、是布尔或 null 时为 null。
     */
    private fun JsonObject.stringOf(key: String): String? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        return primitive.content.takeIf { it.isNotBlank() && it != "true" && it != "false" && it != "null" }
    }

    /** 数值字段的值；不是裸的有限数字（布尔、字符串、对象、NaN 之类）时为 null。 */
    private fun JsonElement.secondsOrNull(): Double? {
        val primitive = this as? JsonPrimitive ?: return null
        if (primitive.isString) return null
        // kotlinx 的 xxxOrNull 对个别畸形内容会抛下标越界，这里一律当成「不是数字」
        val value = runCatching { primitive.doubleOrNull }.getOrNull() ?: return null
        return value.takeIf { it.isFinite() }
    }

    private fun secondsToMs(seconds: Double): Long = (seconds * 1000.0).roundToLong()
}
