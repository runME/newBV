package dev.frost819.newbv.biliapi.http.entity.season

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.biliapi.entity.video.season.SkipRange
import dev.frost819.newbv.biliapi.entity.video.season.SkipRanges
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Test

/**
 * [parseSkipRanges] 的单元测试。
 *
 * 接口 `progress` 的写法随版本变化，这里把见过的几种形式与各种残缺输入都钉住：
 * 任何解析不出来都按「没有这一段」处理，不能抛异常。
 */
class PgcSeasonUserStatusResponseTest {
    private fun parse(json: String) = parseSkipRanges(Json.parseToJsonElement(json))

    @Test
    fun `parses intro and outro given as start-end arrays in seconds`() {
        val ranges = parse("""{"intro":[23,90],"outro":[1430,1480]}""")

        assertThat(ranges.intro).isEqualTo(SkipRange(23_000L, 90_000L))
        assertThat(ranges.outro).isEqualTo(SkipRange(1_430_000L, 1_480_000L))
        assertThat(ranges.isEmpty).isFalse()
    }

    @Test
    fun `parses ranges given as start-end objects`() {
        val ranges = parse("""{"intro":{"start":10,"end":45.5},"outro":{"from":100,"to":130}}""")

        assertThat(ranges.intro).isEqualTo(SkipRange(10_000L, 45_500L))
        assertThat(ranges.outro).isEqualTo(SkipRange(100_000L, 130_000L))
    }

    @Test
    fun `intro only yields empty outro`() {
        val ranges = parse("""{"intro":[0,15]}""")

        assertThat(ranges.intro).isNotNull()
        assertThat(ranges.outro).isNull()
    }

    @Test
    fun `explicit false flags drop the matching range`() {
        val camel = parse("""{"intro":[0,15],"hasIntro":false,"outro":[100,120],"hasOutro":true}""")
        val snake = parse("""{"intro":[0,15],"outro":[100,120],"has_outro":0}""")

        assertThat(camel.intro).isNull()
        assertThat(camel.outro).isNotNull()
        assertThat(snake.intro).isNotNull()
        assertThat(snake.outro).isNull()
    }

    @Test
    fun `invalid or malformed ranges are dropped`() {
        // 终点不大于起点
        assertThat(parse("""{"intro":[90,90]}""").intro).isNull()
        assertThat(parse("""{"intro":[90,23]}""").intro).isNull()
        // 数组元素不足
        assertThat(parse("""{"intro":[0]}""").intro).isNull()
        // 不是数字
        assertThat(parse("""{"intro":["a","b"]}""").intro).isNull()
        // 类型不符
        assertThat(parse("""{"intro":"0-15"}""").intro).isNull()
        assertThat(parse("""{"intro":null}""").intro).isNull()
    }

    @Test
    fun `missing progress yields empty ranges`() {
        assertThat(parseSkipRanges(null)).isEqualTo(SkipRanges.EMPTY)
        assertThat(parseSkipRanges(JsonNull)).isEqualTo(SkipRanges.EMPTY)
        assertThat(parseSkipRanges(JsonPrimitive("x"))).isEqualTo(SkipRanges.EMPTY)
        assertThat(parseSkipRanges(JsonObject(emptyMap()))).isEqualTo(SkipRanges.EMPTY)
        // 没有分段信息、只有观看记录
        assertThat(parse("""{"last_ep_id":1,"last_ep_index":"3"}""").isEmpty).isTrue()
    }

    @Test
    fun `deserializes response with progress kept as raw json`() {
        val response =
            Json { ignoreUnknownKeys = true }.decodeFromString<PgcSeasonUserStatusResponse>(
                """{"progress":{"intro":[5,20],"last_ep_id":7},"vip_info":{"status":1}}""",
            )

        val ranges = parseSkipRanges(response.progress)
        assertThat(ranges.intro).isEqualTo(SkipRange(5_000L, 20_000L))
        assertThat(ranges.outro).isNull()
    }
}
