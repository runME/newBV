package dev.frost819.newbv.biliapi.entity.video.season

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/**
 * [Episode.displayTitle] 的单元测试。
 *
 * 验证番剧分集的显示标题：有完整标题时 [Episode.title] 只是集数序号，两者要拼在一起。
 */
class EpisodeDisplayTitleTest {
    private fun episode(
        title: String,
        longTitle: String,
    ) = Episode(
        id = 1,
        aid = 100L,
        bvid = "BV100",
        cid = 200L,
        epid = 500,
        title = title,
        longTitle = longTitle,
        cover = "http://cover.test",
        duration = 1440,
        dimension = null,
    )

    @Test
    fun `number title with a long title is joined with it`() {
        // 番剧接口在有完整标题时把 title 约定为纯序号：葫芦兄弟第 1 集是 title="1"、long_title="神峰奇遇"
        assertThat(episode(title = "1", longTitle = "神峰奇遇").displayTitle).isEqualTo("1 神峰奇遇")
    }

    @Test
    fun `zero padded number title is kept as is`() {
        // 小猪佩奇第一季的序号带前导零，不要自己格式化
        assertThat(episode(title = "01", longTitle = "泥坑").displayTitle).isEqualTo("01 泥坑")
    }

    @Test
    fun `empty long title falls back to the title`() {
        // PV、电影这类没有完整标题的分集
        assertThat(episode(title = "预告", longTitle = "").displayTitle).isEqualTo("预告")
    }

    @Test
    fun `blank long title falls back to the title`() {
        assertThat(episode(title = "正片", longTitle = "  ").displayTitle).isEqualTo("正片")
    }

    @Test
    fun `same title and long title is not repeated`() {
        // 投稿视频的分 P：两个字段填的是同一个值
        assertThat(episode(title = "P1", longTitle = "P1").displayTitle).isEqualTo("P1")
    }

    @Test
    fun `title already containing the long title is kept as is`() {
        assertThat(episode(title = "1 神峰奇遇", longTitle = "神峰奇遇").displayTitle).isEqualTo("1 神峰奇遇")
    }

    @Test
    fun `blank title falls back to the long title`() {
        assertThat(episode(title = "", longTitle = "神峰奇遇").displayTitle).isEqualTo("神峰奇遇")
    }
}
