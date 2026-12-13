package dev.frost819.newbv.biliapi.util

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/**
 * [VideoIdParser] 的单元测试。
 *
 * 覆盖 BV 号、AV 号、视频链接的识别，以及「普通搜索词不应被误判为视频 ID」的负向用例。
 */
class VideoIdParserTest {
    @Test
    fun `parses plain bvid`() {
        assertThat(VideoIdParser.parseBvid("BV17x411w7KC")).isEqualTo("BV17x411w7KC")
    }

    @Test
    fun `parses plain bvid with surrounding whitespace`() {
        assertThat(VideoIdParser.parseBvid("  BV17x411w7KC\n")).isEqualTo("BV17x411w7KC")
    }

    @Test
    fun `normalizes lowercase bv prefix`() {
        assertThat(VideoIdParser.parseBvid("bv17x411w7KC")).isEqualTo("BV17x411w7KC")
    }

    @Test
    fun `parses av number and converts to bvid`() {
        assertThat(VideoIdParser.parseBvid("av170001")).isEqualTo("BV17x411w7KC")
    }

    @Test
    fun `parses av number with uppercase prefix`() {
        assertThat(VideoIdParser.parseBvid("AV170001")).isEqualTo("BV17x411w7KC")
    }

    @Test
    fun `parses bvid from video link`() {
        assertThat(VideoIdParser.parseBvid("https://www.bilibili.com/video/BV17x411w7KC"))
            .isEqualTo("BV17x411w7KC")
    }

    @Test
    fun `parses bvid from video link with query params`() {
        assertThat(VideoIdParser.parseBvid("https://www.bilibili.com/video/BV17x411w7KC?p=2&t=30"))
            .isEqualTo("BV17x411w7KC")
    }

    @Test
    fun `parses av from video link`() {
        assertThat(VideoIdParser.parseBvid("https://www.bilibili.com/video/av170001"))
            .isEqualTo("BV17x411w7KC")
    }

    @Test
    fun `returns null for regular keyword`() {
        assertThat(VideoIdParser.parseBvid("原神")).isNull()
    }

    @Test
    fun `returns null for lone bv text`() {
        assertThat(VideoIdParser.parseBvid("BV")).isNull()
        assertThat(VideoIdParser.parseBvid("bv号怎么用")).isNull()
    }

    @Test
    fun `returns null for bvid with wrong length`() {
        assertThat(VideoIdParser.parseBvid("BV17x411w7K")).isNull()
        assertThat(VideoIdParser.parseBvid("BV17x411w7KCX")).isNull()
    }

    @Test
    fun `returns null for bvid containing ambiguous characters`() {
        // 0 与 O 不在 BV 号字符集中，属于常见手误
        assertThat(VideoIdParser.parseBvid("BV10x411w7KC")).isNull()
        assertThat(VideoIdParser.parseBvid("BV1Ox411w7KC")).isNull()
    }

    @Test
    fun `returns null for bare digits`() {
        // 裸数字更可能是想搜索的关键词，不做 AV 号解析
        assertThat(VideoIdParser.parseBvid("170001")).isNull()
    }

    @Test
    fun `returns null for av without digits`() {
        assertThat(VideoIdParser.parseBvid("av")).isNull()
    }

    @Test
    fun `returns null for av zero`() {
        assertThat(VideoIdParser.parseBvid("av0")).isNull()
    }

    @Test
    fun `returns null for out of range av number`() {
        assertThat(VideoIdParser.parseBvid("av${1L shl 51}")).isNull()
    }

    @Test
    fun `isVideoId agrees with parseBvid`() {
        assertThat(VideoIdParser.isVideoId("BV17x411w7KC")).isTrue()
        assertThat(VideoIdParser.isVideoId("原神")).isFalse()
    }

    // ── 本分支补充的用例（追加在末尾，上面的部分与上游保持一致）──────────

    @Test
    fun `bv prefix accepts mixed case`() {
        // 遥控器上打大写字母要按上档键，照着输入小写前缀是常事
        assertThat(VideoIdParser.parseBvid("Bv17x411w7KC")).isEqualTo("BV17x411w7KC")
        assertThat(VideoIdParser.parseBvid("bV17x411w7KC")).isEqualTo("BV17x411w7KC")
    }

    @Test
    fun `body case is preserved`() {
        // 只有前缀不分大小写：正文本身是大小写敏感的编码，不能替用户改写
        assertThat(VideoIdParser.parseBvid("bv17X411w7KC")).isEqualTo("BV17X411w7KC")
    }

    @Test
    fun `parses bvid with lowercase prefix from video link`() {
        assertThat(VideoIdParser.parseBvid("https://www.bilibili.com/video/bv17x411w7KC?p=1"))
            .isEqualTo("BV17x411w7KC")
    }

    @Test
    fun `parses av from video link with uppercase prefix and params`() {
        assertThat(VideoIdParser.parseBvid("https://www.bilibili.com/video/AV170001/?p=2"))
            .isEqualTo("BV17x411w7KC")
    }

    @Test
    fun `returns null for empty input`() {
        assertThat(VideoIdParser.parseBvid("")).isNull()
        assertThat(VideoIdParser.parseBvid("   ")).isNull()
    }

    @Test
    fun `returns null for bvid containing I or l`() {
        // 与 0、O 一样不在 BV 号字符集中，属于常见手误
        assertThat(VideoIdParser.parseBvid("BV17x411w7KI")).isNull()
        assertThat(VideoIdParser.parseBvid("BV17x411w7Kl")).isNull()
    }

    @Test
    fun `returns null for bvid from link containing ambiguous characters`() {
        // 链接里同样是手误的 BV 号也不能换算成别的视频
        assertThat(VideoIdParser.parseBvid("https://www.bilibili.com/video/BV10x411w7KC")).isNull()
    }

    @Test
    fun `returns null for av number too large for Long`() {
        assertThat(VideoIdParser.parseBvid("av99999999999999999999999")).isNull()
    }

    @Test
    fun `av and bvid of the same video parse to the same bvid`() {
        assertThat(VideoIdParser.parseBvid("av170001")).isEqualTo(VideoIdParser.parseBvid("BV17x411w7KC"))
    }
}
