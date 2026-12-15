package dev.frost819.newbv.biliapi.http.entity.video

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.biliapi.entity.video.VideoAiSummary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Test

/**
 * AI 总结响应解析：`model_result` 既可能是对象也可能是一段 JSON 字符串，各种「没有摘要」都要落到 null。
 */
class VideoAiSummaryResponseTest {
    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

    private fun decode(text: String): VideoAiSummaryResponse = json.decodeFromString(text)

    @Test
    fun `decodes the full data object`() {
        val response =
            decode(
                """{"code":0,"stid":"5117037934391059183","status":0,"like_num":6,"dislike_num":2,
                    "model_result":{"result_type":2,"summary":"视频讲了两件事。","outline":[
                      {"title":"第一部分","timestamp":1,"part_outline":[{"timestamp":1,"content":"要点甲"}]},
                      {"title":"第二部分","timestamp":241,"part_outline":[{"timestamp":241,"content":"要点乙"}]}
                    ]}}""",
            )

        assertThat(response.code).isEqualTo(0)
        assertThat(response.likeNum).isEqualTo(6)
        assertThat(response.dislikeNum).isEqualTo(2)
        val summary = response.toSummary()
        assertThat(summary).isNotNull()
        assertThat(summary?.stid).isEqualTo("5117037934391059183")
        assertThat(summary?.summary).isEqualTo("视频讲了两件事。")
        assertThat(summary?.outline?.map { it.title }).containsExactly("第一部分", "第二部分").inOrder()
        assertThat(summary?.outline?.get(1)?.timestampSec).isEqualTo(241L)
        assertThat(
            summary?.outline?.get(1)?.parts,
        ).containsExactly(VideoAiSummary.Part(timestampSec = 241L, content = "要点乙"))
    }

    @Test
    fun `model result delivered as a json string is parsed again`() {
        // web 端拿到的经常是字符串形态：整段 JSON 被转义过一次
        val response =
            decode(
                """{"code":1,"stid":0,"model_result":"{\"result_type\":1,\"summary\":\"只有摘要\",\"outline\":null}"}""",
            )

        // 业务码 1 表示没有摘要：即使正文里有东西也不认
        assertThat(response.toSummary()).isNull()
        val model = VideoAiSummaryResponse.parseModelResult(response.modelResult)
        assertThat(model?.get("summary")).isEqualTo(JsonPrimitive("只有摘要"))
    }

    @Test
    fun `code zero with a string model result yields a summary without outline`() {
        val response =
            decode(
                """{"code":0,"stid":"1","model_result":"{\"result_type\":1,\"summary\":\"只有摘要\",\"outline\":null}"}""",
            )

        val summary = response.toSummary()

        assertThat(summary?.summary).isEqualTo("只有摘要")
        assertThat(summary?.outline).isEmpty()
        assertThat(summary?.stid).isEqualTo("1")
    }

    @Test
    fun `unsupported no summary and error codes yield null`() {
        assertThat(decode("""{"code":-1,"model_result":null}""").toSummary()).isNull()
        assertThat(decode("""{"code":1,"stid":0}""").toSummary()).isNull()
        assertThat(decode("""{"code":0,"model_result":{"result_type":0,"summary":""}}""").toSummary()).isNull()
        assertThat(decode("""{"code":0}""").toSummary()).isNull()
        assertThat(decode("""{"code":0,"model_result":"not json"}""").toSummary()).isNull()
        assertThat(decode("""{"code":0,"model_result":[1,2]}""").toSummary()).isNull()
    }

    @Test
    fun `outline entries without title and parts are dropped and timestamps may be floats`() {
        val response =
            decode(
                """{"code":0,"model_result":{"result_type":2,"summary":"s","outline":[
                    {"title":"","timestamp":12.0,"part_outline":[{"timestamp":12,"content":""}]},
                    {"title":"有标题","timestamp":"30","part_outline":[{"timestamp":31.5,"content":"要点"}]}
                ]}}""",
            )

        val outline = response.toSummary()?.outline

        assertThat(outline).hasSize(1)
        assertThat(outline?.get(0)?.timestampSec).isEqualTo(30L)
        assertThat(
            outline
                ?.get(0)
                ?.parts
                ?.get(0)
                ?.timestampSec,
        ).isEqualTo(31L)
    }

    @Test
    fun `stid may come as a number`() {
        val response = decode("""{"code":0,"stid":12345,"model_result":{"summary":"s"}}""")

        assertThat(response.toSummary()?.stid).isEqualTo("12345")
    }
}
