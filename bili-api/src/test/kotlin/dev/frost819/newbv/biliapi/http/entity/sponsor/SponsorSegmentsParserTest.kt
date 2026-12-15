package dev.frost819.newbv.biliapi.http.entity.sponsor

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorCategory
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorSegment
import org.junit.jupiter.api.Test
import kotlin.random.Random

/**
 * [SponsorSegmentsParser] 的单元测试。
 *
 * 节点是别人架的，响应什么形状都可能出现。这里把真实响应的形状钉住，再把各种不合格的项过一遍：
 * 不合格的单项丢掉、其余照常，整体不是数组就当没有分段，任何输入都不抛异常。
 */
class SponsorSegmentsParserTest {
    private val cid = 934994900L
    private val categories = setOf(SponsorCategory.Sponsor, SponsorCategory.Intro, SponsorCategory.MusicOffTopic)

    /** 节点的真实响应（2026-12-16 从 bsb.prts.cc 取的）。 */
    private val realBody =
        """[{"UUID":"1fe50399fd96c4e67071e551c0affca661a30e00531fa59e36133022253af4657",""" +
            """"actionType":"skip","category":"music_offtopic","cid":"934994900","description":"","locked":0,""" +
            """"segment":[319.554,357.546],"videoDuration":357.546,"votes":1}]"""

    private fun parse(
        body: String,
        wanted: Collection<SponsorCategory> = categories,
    ) = SponsorSegmentsParser.parse(body, cid, wanted)

    private fun row(
        uuid: String = "id-1",
        category: String = "sponsor",
        cidValue: String = "\"934994900\"",
        range: String = "[12.5,40.2]",
        extra: String = "",
    ): String =
        """{"UUID":"$uuid","actionType":"skip","category":"$category","cid":$cidValue,"segment":$range,"votes":3$extra}"""

    @Test
    fun `parses the shape the community node returns`() {
        val segments = parse(realBody)

        assertThat(segments).containsExactly(
            SponsorSegment(
                id = "1fe50399fd96c4e67071e551c0affca661a30e00531fa59e36133022253af4657",
                category = SponsorCategory.MusicOffTopic,
                startMs = 319_554L,
                endMs = 357_546L,
                videoDurationMs = 357_546L,
            ),
        )
    }

    @Test
    fun `seconds become whole milliseconds`() {
        val segments = parse("[" + row(range = "[0,0.5004]") + "]")

        assertThat(segments.single().startMs).isEqualTo(0L)
        assertThat(segments.single().endMs).isEqualTo(500L)
        assertThat(segments.single().contains(499L)).isTrue()
        assertThat(segments.single().contains(500L)).isFalse()
    }

    @Test
    fun `empty bodies yield nothing`() {
        assertThat(parse("")).isEmpty()
        assertThat(parse("   \n")).isEmpty()
        assertThat(parse("[]")).isEmpty()
    }

    @Test
    fun `bodies that are not a JSON array yield nothing`() {
        listOf(
            "null",
            "{}",
            "{\"message\":\"Unknown category provided.\"}",
            "sponsor",
            "42",
            "true",
            "not json",
            "[1,2",
        ).forEach { body -> assertThat(parse(body)).isEmpty() }
    }

    @Test
    fun `an oversized body is not parsed`() {
        val padding = " ".repeat(SponsorSegmentsParser.MAX_BODY_LENGTH + 1)

        assertThat(parse(padding + "[]")).isEmpty()
    }

    @Test
    fun `rows of another part of the video are dropped`() {
        // 分段按分 P 记：别的 P 的起止对不上这一 P，跳了就是误伤
        assertThat(parse("[" + row(cidValue = "\"137649199\"") + "]")).isEmpty()
        assertThat(parse("[" + row(cidValue = "137649199") + "]")).isEmpty()
    }

    @Test
    fun `rows without a part id are dropped`() {
        val noCid = """{"UUID":"id-1","actionType":"skip","category":"sponsor","segment":[1,2],"votes":3}"""

        assertThat(parse("[$noCid]")).isEmpty()
    }

    @Test
    fun `the part id may be given as a string or as a number`() {
        assertThat(parse("[" + row(uuid = "a", cidValue = "\"934994900\"") + "]")).hasSize(1)
        assertThat(parse("[" + row(uuid = "b", cidValue = "934994900") + "]")).hasSize(1)
    }

    @Test
    fun `rows that are not skip actions are dropped`() {
        assertThat(parse("[" + row().replace("\"actionType\":\"skip\"", "\"actionType\":\"mute\"") + "]")).isEmpty()
        assertThat(parse("[" + row().replace("\"actionType\":\"skip\",", "") + "]")).isEmpty()
    }

    @Test
    fun `rows outside the requested categories or with unknown categories are dropped`() {
        assertThat(parse("[" + row(category = "filler") + "]")).isEmpty()
        assertThat(parse("[" + row(category = "skip_highlight") + "]")).isEmpty()
        assertThat(parse("[" + row().replace("\"category\":\"sponsor\"", "\"category\":\"\"") + "]")).isEmpty()
        assertThat(parse("[" + row(category = "filler") + "]", wanted = setOf(SponsorCategory.Filler))).hasSize(1)
    }

    @Test
    fun `rows with a broken range are dropped`() {
        val broken =
            listOf(
                "[40.2,12.5]",
                "[12.5,12.5]",
                "[-1,12.5]",
                "[12.5]",
                "[12.5,40.2,50]",
                "[]",
                "\"12.5-40.2\"",
                "[\"12.5\",40.2]",
                "[null,40.2]",
                "[12.5,604801]",
            )

        broken.forEach { range -> assertThat(parse("[" + row(range = range) + "]")).isEmpty() }
    }

    @Test
    fun `downvoted rows are dropped but missing or zero votes are kept`() {
        assertThat(parse("[" + row().replace("\"votes\":3", "\"votes\":-1") + "]")).isEmpty()
        assertThat(parse("[" + row().replace("\"votes\":3", "\"votes\":-0.5") + "]")).isEmpty()
        assertThat(parse("[" + row().replace("\"votes\":3", "\"votes\":0") + "]")).hasSize(1)
        assertThat(parse("[" + row().replace(",\"votes\":3", "") + "]")).hasSize(1)
    }

    @Test
    fun `rows without a usable id and repeated ids are dropped`() {
        val noUuid = """{"actionType":"skip","category":"sponsor","cid":"934994900","segment":[1,2],"votes":3}"""
        assertThat(parse("[$noUuid]")).isEmpty()
        assertThat(parse("[" + row(uuid = "") + "]")).isEmpty()
        assertThat(parse("[" + row(uuid = "x".repeat(129)) + "]")).isEmpty()

        val segments = parse("[" + row(uuid = "same") + "," + row(uuid = "same", range = "[50,60]") + "]")

        assertThat(segments.map { it.startMs }).containsExactly(12_500L)
    }

    @Test
    fun `video duration is taken when it is a sane number and zero otherwise`() {
        val ok = parse("[" + row(extra = ",\"videoDuration\":213.4") + "]").single()
        val missing = parse("[" + row() + "]").single()
        val negative = parse("[" + row(extra = ",\"videoDuration\":-3") + "]").single()
        val text = parse("[" + row(extra = ",\"videoDuration\":\"213\"") + "]").single()

        assertThat(ok.videoDurationMs).isEqualTo(213_400L)
        assertThat(missing.videoDurationMs).isEqualTo(0L)
        assertThat(negative.videoDurationMs).isEqualTo(0L)
        assertThat(text.videoDurationMs).isEqualTo(0L)
    }

    @Test
    fun `junk between the rows is ignored`() {
        val junk = """[null,"sponsor",42,[],{},""" + row() + """,true]"""

        assertThat(parse(junk)).hasSize(1)
    }

    @Test
    fun `segments come back sorted by start`() {
        val body =
            "[" + row(uuid = "c", range = "[300,310]") + "," + row(uuid = "a", range = "[10,20]") + "," +
                row(uuid = "b", range = "[100,110]") +
                "]"

        assertThat(parse(body).map { it.id }).containsExactly("a", "b", "c").inOrder()
    }

    @Test
    fun `no more than the cap is taken`() {
        val rows =
            (0 until SponsorSegmentsParser.MAX_SEGMENTS + 20).joinToString(
                ",",
            ) { index -> row(uuid = "id-$index", range = "[$index,${index + 0.5}]") }

        assertThat(parse("[$rows]")).hasSize(SponsorSegmentsParser.MAX_SEGMENTS)
    }

    @Test
    fun `nothing is requested nothing is returned`() {
        assertThat(parse(realBody, wanted = emptySet())).isEmpty()
    }

    @Test
    fun `any input parses without throwing`() {
        // 节点不受我们控制：固定种子的随机垃圾也只是一律得到空列表或少量分段，不能抛异常
        val random = Random(20261216)
        val alphabet = "{}[]\",:0123456789.eE+-tnulrasb \n\u0000\uFFFF中文"

        repeat(2_000) {
            val body = String(CharArray(random.nextInt(0, 200)) { alphabet[random.nextInt(alphabet.length)] })
            val segments = parse(body)

            segments.forEach { segment ->
                assertThat(segment.endMs).isGreaterThan(segment.startMs)
                assertThat(segment.startMs).isAtLeast(0L)
                assertThat(segment.category).isIn(categories)
            }
        }
    }
}
