package dev.frost819.newbv.biliapi.http.entity.history

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 历史搜索接口一页的解析结果。
 *
 * @property items 能认出来的视频、番剧记录，按服务端的顺序
 * @property rawCount 服务端给的原始条数（含直播、专栏这些不展示的类型）。接口不单独说「还有没有下一页」，
 *   这一页一条都没有就是到底了，所以判断翻页要看原始条数，不能看 [items]
 */
data class HistorySearchResult(
    val items: List<HistorySearchItem>,
    val rawCount: Int,
)

/**
 * 历史搜索结果里的一条，只取界面上用得到的字段。
 *
 * 和 `/x/web-interface/history/cursor` 的条目是同一组字段，但搜索接口的类型松得多：
 * 数字经常以字符串给出，`history.oid` 可能缺失（要用 `kid` 顶上），所以不走那个严格的模型。
 *
 * @property oid 稿件 avid
 * @property bvid 稿件 BV 号
 * @property cid 分 P CID
 * @property kid 历史记录 ID
 * @property epid 剧集 ID，仅番剧
 * @property business 业务类型：`archive` 视频、`pgc` 番剧
 * @property title 标题
 * @property cover 封面地址，带协议
 * @property authorName UP 主昵称
 * @property authorMid UP 主 mid
 * @property duration 总时长（秒）
 * @property progress 播放进度（秒），-1 表示已看完
 */
data class HistorySearchItem(
    val oid: Long,
    val bvid: String,
    val cid: Long,
    val kid: Long,
    val epid: Int?,
    val business: String,
    val title: String,
    val cover: String,
    val authorName: String,
    val authorMid: Long,
    val duration: Int,
    val progress: Int,
)

/**
 * 历史搜索接口（`GET /x/web-interface/history/search`）的宽松解析。
 *
 * `data` 在没有结果时可能是 null，`list` 也可能是 null；单条缺字段只丢那一条。
 * 任何输入都不抛异常，最坏的情况是得到一个空页。
 */
object HistorySearchParser {
    /**
     * 解析一页。
     *
     * @param data 响应里的 `data`
     * @return 解析结果；`data` 不是对象、没有列表时条数为 0
     */
    fun parse(data: JsonElement?): HistorySearchResult {
        val list = (data as? JsonObject)?.get("list") as? JsonArray ?: return emptyResult()
        val items = list.mapNotNull { (it as? JsonObject)?.let(::parseItem) }
        return HistorySearchResult(items = items, rawCount = list.size)
    }

    private fun emptyResult() = HistorySearchResult(items = emptyList(), rawCount = 0)

    private fun parseItem(row: JsonObject): HistorySearchItem? {
        val history = row["history"] as? JsonObject ?: return null
        val business = history.stringOf("business") ?: return null
        if (business != "archive" && business != "pgc") return null
        // 搜索结果里 history.oid 可能缺失：依次看条目自己的 oid、kid（视频、番剧的 kid 就是稿件 avid）
        val oid = history.positiveOf("oid") ?: row.positiveOf("oid") ?: row.positiveOf("kid") ?: return null
        val title = row.stringOf("title") ?: return null
        return HistorySearchItem(
            oid = oid,
            bvid = history.stringOf("bvid").orEmpty(),
            cid = history.longOf("cid") ?: 0L,
            kid = row.longOf("kid") ?: 0L,
            epid = history.longOf("epid")?.toInt(),
            business = business,
            title = title,
            cover = row.stringOf("cover")?.let(::withScheme).orEmpty(),
            authorName = row.stringOf("author_name").orEmpty(),
            authorMid = row.longOf("author_mid") ?: 0L,
            duration = row.longOf("duration")?.toInt() ?: 0,
            progress = row.longOf("progress")?.toInt() ?: 0,
        )
    }

    /** 封面常以 `//i0.hdslb.com/…` 给出，不带协议；补上 https 才能直接交给图片加载器。 */
    private fun withScheme(url: String): String = if (url.startsWith("//")) "https:$url" else url

    private fun JsonObject.stringOf(key: String): String? =
        (this[key] as? JsonPrimitive)
            ?.takeIf {
                it !is JsonNull
            }?.content

    /** 数字可能以数字给出，也可能以字符串给出（"9007199254740993"）。 */
    private fun JsonObject.longOf(key: String): Long? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        if (primitive is JsonNull) return null
        return primitive.longOrNull ?: primitive.content.toLongOrNull()
    }

    /** 取一个正整数。缺失、读不出数、不大于 0 都算没有：这个接口里 0 和缺失是一回事。 */
    private fun JsonObject.positiveOf(key: String): Long? = longOf(key)?.takeIf { it > 0L }
}
