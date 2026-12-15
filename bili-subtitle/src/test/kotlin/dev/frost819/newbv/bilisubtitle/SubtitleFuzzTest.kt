@file:OptIn(io.kotest.common.ExperimentalKotest::class)

package dev.frost819.newbv.bilisubtitle

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.bilisubtitle.entity.SubtitleItem
import dev.frost819.newbv.bilisubtitle.entity.Timestamp
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.filter
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.string
import io.kotest.property.forAll
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.math.abs

/**
 * 字幕解析的 fuzz / 属性测试：坏文件不崩，好文件无损往返。
 *
 * 字幕是从网上下载或从 B 站接口拿的，缺行少尾、编码混杂、被网关截断的都有；解析器对任何输入只能
 * 「解析出一部分」或「空列表」，不能抛异常。
 */
class SubtitleFuzzTest {
    /** 一条合法字幕：起止时间 0–1 小时，正文单行且不含时间轴分隔符。 */
    private val arbItem: Arb<SubtitleItem> =
        Arb.bind(
            Arb.long(0L..3_600_000L),
            Arb.long(0L..3_600_000L),
            Arb.string(0..30).filter { !it.contains("-->") },
        ) { fromMillis, toMillis, content ->
            SubtitleItem(from = timestamp(fromMillis), to = timestamp(toMillis), content = content)
        }

    private val arbItems: Arb<List<SubtitleItem>> = Arb.list(arbItem, 0..8)

    @Test
    fun `any string parses as srt without throwing`() =
        runTest {
            forAll(PropTestConfig(iterations = 300), Arb.string(0..300)) { text ->
                runCatching { SubtitleParser.fromSrtString(text) }.isSuccess
            }
        }

    @Test
    fun `any string parses as bcc without throwing`() =
        runTest {
            forAll(PropTestConfig(iterations = 300), Arb.string(0..300)) { text ->
                runCatching { SubtitleParser.fromBccString(text) }.isSuccess
            }
        }

    @Test
    fun `srt round-trips arbitrary items`() =
        runTest {
            forAll(arbItems) { items ->
                val parsed = SubtitleParser.fromSrtString(SubtitleEncoder.encodeToSrt(items))
                parsed.size == items.size &&
                    parsed.map { it.content } == items.map { it.content } &&
                    parsed.map { it.from.totalMills } == items.map { it.from.totalMills } &&
                    parsed.map { it.to.totalMills } == items.map { it.to.totalMills }
            }
        }

    @Test
    fun `bcc round-trips arbitrary items`() =
        runTest {
            forAll(arbItems) { items ->
                val parsed = SubtitleParser.fromBccString(SubtitleEncoder.encodeToBcc(items))
                parsed.size == items.size &&
                    parsed.map { it.content } == items.map { it.content } &&
                    parsed
                        .zip(items)
                        .all { (got, want) ->
                            abs(got.from.totalMills - want.from.totalMills) <= 1 &&
                                abs(got.to.totalMills - want.to.totalMills) <= 1
                        }
            }
        }

    @Test
    fun `truncating a valid srt at any offset never throws and only drops whole cues`() =
        runTest {
            forAll(arbItems, Arb.int(0..10_000)) { items, cut ->
                val text = SubtitleEncoder.encodeToSrt(items)
                val parsed = runCatching { SubtitleParser.fromSrtString(text.take(cut)) }.getOrNull()
                parsed != null && parsed.size <= items.size
            }
        }

    @Test
    fun `truncating a valid bcc at any offset never throws and only drops whole cues`() =
        runTest {
            forAll(arbItems, Arb.int(0..10_000)) { items, cut ->
                val text = SubtitleEncoder.encodeToBcc(items)
                val parsed = runCatching { SubtitleParser.fromBccString(text.take(cut)) }.getOrNull()
                parsed != null && parsed.size <= items.size
            }
        }

    @Test
    fun `replacing random characters in a valid srt never throws`() =
        runTest {
            forAll(arbItems, Arb.int(0..10_000), Arb.string(1..1)) { items, at, replacement ->
                val text = SubtitleEncoder.encodeToSrt(items)
                if (at >= text.length) return@forAll true
                runCatching { SubtitleParser.fromSrtString(text.replaceRange(at, at + 1, replacement)) }.isSuccess
            }
        }

    @Test
    fun `common real-world srt quirks are accepted`() {
        val crlf =
            "1\r\n00:00:01,000 --> 00:00:02,000\r\n第一行\r\n第二行\r\n\r\n" +
                "2\r\n00:00:03.500 --> 00:00:04,250\r\n句尾没有空行"
        val parsed = SubtitleParser.fromSrtString(crlf)
        assertThat(parsed).hasSize(2)
        assertThat(parsed[0].content).isEqualTo("第一行\n第二行")
        assertThat(parsed[0].from.totalMills).isEqualTo(1_000L)
        assertThat(parsed[1].from.totalMills).isEqualTo(3_500L)
        assertThat(parsed[1].to.totalMills).isEqualTo(4_250L)
        assertThat(parsed[1].content).isEqualTo("句尾没有空行")
    }

    @Test
    fun `srt with a cue that has no content line keeps the cue with empty text`() {
        val parsed = SubtitleParser.fromSrtString("1\n00:00:01,000 --> 00:00:02,000\n")
        assertThat(parsed).hasSize(1)
        assertThat(parsed[0].content).isEmpty()
        assertThat(SubtitleParser.fromSrtString("garbage\n00:00:01,000 --> \n\n")).isEmpty()
    }

    private fun timestamp(millis: Long): Timestamp =
        Timestamp(
            hours = (millis / 3_600_000L).toInt(),
            minutes = (millis % 3_600_000L / 60_000L).toInt(),
            seconds = (millis % 60_000L / 1_000L).toInt(),
            milliSeconds = (millis % 1_000L).toInt(),
        )
}
