package dev.frost819.newbv.biliapi.http.entity.history

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.jupiter.api.Test
import kotlin.random.Random

/**
 * [HistorySearchParser] 的单元测试。
 *
 * 这个接口没有凭证验证过，形状按同一组字段的游标接口和公开的抓包记录来写。解析必须比形状更宽容：
 * `data`、`list` 可能是 null，数字可能是字符串，坏一条只丢一条，任何输入都不抛异常。
 */
class HistorySearchParserTest {
    private val json = Json { ignoreUnknownKeys = true }

    /** 一条和游标接口同形状的视频记录，数字按字符串给出。 */
    private fun archive(
        kid: String = "\"9007199254740997\"",
        oid: String = "170001",
        title: String = "\"云端历史\"",
    ): String =
        """{"kid":$kid,"title":$title,"long_title":"","cover":"//i0.hdslb.com/cover.jpg",""" +
            """"uri":"bilibili://video/170001","author_name":"作者","author_face":"","author_mid":"9007199254740993",""" +
            """"view_at":1791324000,""" +
            """"progress":30,"badge":"稿件","show_title":"","duration":100,"current":"","total":0,""" +
            """"history":{"oid":$oid,"epid":0,"bvid":"BV1234567890","page":2,"cid":"1051761130",""" +
            """"part":"第二 P","business":"archive","dt":3}}"""

    private val pgc =
        """{"kid":5,"title":"番剧","cover":"https://i0.hdslb.com/b.jpg","author_name":"","author_mid":0,""" +
            """"duration":1400,"progress":-1,"history":{"business":"pgc","bvid":"","cid":7,"epid":123}}"""

    private fun dataWithList(list: String): JsonElement = json.parseToJsonElement("""{"list":[$list]}""")

    @Test
    fun `parses a page and reads numbers whether they come as strings or numbers`() {
        val result = HistorySearchParser.parse(dataWithList(archive() + "," + pgc))

        assertThat(result.rawCount).isEqualTo(2)
        val first = result.items[0]
        assertThat(first.oid).isEqualTo(170001L)
        assertThat(first.kid).isEqualTo(9007199254740997L)
        assertThat(first.cid).isEqualTo(1051761130L)
        assertThat(first.bvid).isEqualTo("BV1234567890")
        assertThat(first.business).isEqualTo("archive")
        assertThat(first.epid).isEqualTo(0)
        // 协议相对地址补上 https
        assertThat(first.cover).isEqualTo("https://i0.hdslb.com/cover.jpg")
        assertThat(first.authorName).isEqualTo("作者")
        assertThat(first.authorMid).isEqualTo(9007199254740993L)
        assertThat(first.duration).isEqualTo(100)
        assertThat(first.progress).isEqualTo(30)

        val second = result.items[1]
        assertThat(second.oid).isEqualTo(5L)
        assertThat(second.epid).isEqualTo(123)
        assertThat(second.progress).isEqualTo(-1)
        assertThat(second.cover).isEqualTo("https://i0.hdslb.com/b.jpg")
    }

    @Test
    fun `a missing oid falls back to the history id`() {
        val result = HistorySearchParser.parse(dataWithList(archive(oid = "0")))

        assertThat(result.items.single().oid).isEqualTo(9007199254740997L)
    }

    @Test
    fun `a missing oid is also looked up on the entry itself before the history id`() {
        val own =
            """{"oid":170001,"kid":5,"title":"自己的 oid","history":{"business":"archive","bvid":"BV1"}}"""
        val ownItem = HistorySearchParser.parse(dataWithList(own)).items.single()

        assertThat(ownItem.oid).isEqualTo(170001L)

        // 条目自己的 oid 是 0：和没有一样，接着用 kid
        val zero =
            """{"oid":0,"kid":5,"title":"oid 是 0","history":{"business":"archive"}}"""
        val zeroItem = HistorySearchParser.parse(dataWithList(zero)).items.single()

        assertThat(zeroItem.oid).isEqualTo(5L)
    }

    @Test
    fun `entries with no usable id are dropped`() {
        val result = HistorySearchParser.parse(dataWithList(archive(oid = "0", kid = "0")))

        assertThat(result.items).isEmpty()
        assertThat(result.rawCount).isEqualTo(1)
    }

    @Test
    fun `null data and null list mean an empty page`() {
        val emptyData =
            listOf(
                null,
                json.parseToJsonElement("null"),
                json.parseToJsonElement("{}"),
                json.parseToJsonElement("""{"list":null}"""),
                json.parseToJsonElement("""{"list":{}}"""),
                json.parseToJsonElement("""{"list":"x"}"""),
                json.parseToJsonElement("[]"),
                json.parseToJsonElement("\"text\""),
                json.parseToJsonElement("42"),
            )

        emptyData.forEach { data ->
            val result = HistorySearchParser.parse(data)

            assertThat(result.items).isEmpty()
            assertThat(result.rawCount).isEqualTo(0)
        }
    }

    @Test
    fun `entries of other business types are not returned but still count as a non-empty page`() {
        val live =
            """{"kid":9,"title":"直播间","author_name":"主播","history":{"oid":9,"business":"live","bvid":"","cid":0}}"""
        val result = HistorySearchParser.parse(dataWithList(archive() + "," + live))

        // 翻页要看原始条数：只有直播的一页后面可能还有视频
        assertThat(result.rawCount).isEqualTo(2)
        assertThat(result.items.map { it.title }).containsExactly("云端历史")
    }

    @Test
    fun `broken entries are dropped one by one`() {
        val noHistory = """{"kid":1,"title":"没有 history"}"""
        val noTitle = """{"kid":2,"history":{"oid":2,"business":"archive"}}"""
        val notAnObject = """"随便写的""""
        val rows = listOf(noHistory, archive(), noTitle, notAnObject)

        val result = HistorySearchParser.parse(dataWithList(rows.joinToString(",")))

        assertThat(result.rawCount).isEqualTo(4)
        assertThat(result.items.map { it.title }).containsExactly("云端历史")
    }

    @Test
    fun `unreadable numbers become zero instead of dropping the entry`() {
        val result = HistorySearchParser.parse(dataWithList(archive(kid = "\"abc\"")))

        val item = result.items.single()
        assertThat(item.oid).isEqualTo(170001L)
        assertThat(item.kid).isEqualTo(0L)
    }

    @Test
    fun `any input parses without throwing`() {
        val random = Random(20261216)
        val alphabet = "{}[]\",:0123456789.eE+-tnulrasbhistorykidoidcid \n\u0000中文"

        repeat(2_000) {
            val text = String(CharArray(random.nextInt(0, 200)) { alphabet[random.nextInt(alphabet.length)] })
            val element: JsonElement? = runCatching { json.parseToJsonElement(text) }.getOrNull()

            val result = HistorySearchParser.parse(element)

            result.items.forEach { item ->
                assertThat(item.oid).isGreaterThan(0L)
                assertThat(item.business).isAnyOf("archive", "pgc")
            }
        }
    }
}
