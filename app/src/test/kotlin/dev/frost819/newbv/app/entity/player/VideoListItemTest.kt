package dev.frost819.newbv.app.entity.player

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.biliapi.entity.video.Dimension
import dev.frost819.newbv.biliapi.entity.video.VideoPage
import dev.frost819.newbv.biliapi.entity.video.season.Episode
import dev.frost819.newbv.biliapi.entity.video.season.SeasonDetail
import dev.frost819.newbv.biliapi.entity.video.season.Section
import org.junit.jupiter.api.Test

/**
 * [VideoListItem] 的单元测试。
 *
 * 验证默认值、相等性、copy 及 ugcPages 字段，以及番剧详情转选集列表的 [toVideoListItems]。
 */
class VideoListItemTest {
    @Test
    fun `default values for optional fields are null`() {
        val item = VideoListItem(aid = 1L, cid = 10L, title = "test")

        assertThat(item.epid).isNull()
        assertThat(item.seasonId).isNull()
        assertThat(item.ugcPages).isNull()
    }

    @Test
    fun `required fields are set correctly`() {
        val item = VideoListItem(aid = 100L, cid = 200L, title = "视频标题")

        assertThat(item.aid).isEqualTo(100L)
        assertThat(item.cid).isEqualTo(200L)
        assertThat(item.title).isEqualTo("视频标题")
    }

    @Test
    fun `all fields set correctly`() {
        val pages =
            listOf(
                VideoPage(cid = 10L, index = 1, title = "P1", duration = 60, dimension = Dimension(1920, 1080)),
            )
        val item =
            VideoListItem(
                aid = 1L,
                cid = 10L,
                epid = 100,
                seasonId = 200,
                title = "番剧分集",
                ugcPages = pages,
            )

        assertThat(item.epid).isEqualTo(100)
        assertThat(item.seasonId).isEqualTo(200)
        assertThat(item.ugcPages).hasSize(1)
        assertThat(item.ugcPages!![0].title).isEqualTo("P1")
    }

    @Test
    fun `two items with same fields are equal`() {
        val item1 = VideoListItem(aid = 1L, cid = 10L, title = "test")
        val item2 = VideoListItem(aid = 1L, cid = 10L, title = "test")

        assertThat(item1).isEqualTo(item2)
        assertThat(item1.hashCode()).isEqualTo(item2.hashCode())
    }

    @Test
    fun `items with different aid are not equal`() {
        val item1 = VideoListItem(aid = 1L, cid = 10L, title = "test")
        val item2 = VideoListItem(aid = 2L, cid = 10L, title = "test")

        assertThat(item1).isNotEqualTo(item2)
    }

    @Test
    fun `copy with different cid preserves other fields`() {
        val original =
            VideoListItem(
                aid = 1L,
                cid = 10L,
                epid = 100,
                seasonId = 200,
                title = "original",
            )
        val copied = original.copy(cid = 20L)

        assertThat(copied.cid).isEqualTo(20L)
        assertThat(copied.aid).isEqualTo(original.aid)
        assertThat(copied.epid).isEqualTo(original.epid)
        assertThat(copied.seasonId).isEqualTo(original.seasonId)
        assertThat(copied.title).isEqualTo(original.title)
    }

    @Test
    fun `copy with different title creates new instance`() {
        val original = VideoListItem(aid = 1L, cid = 10L, title = "original")
        val copied = original.copy(title = "updated")

        assertThat(original.title).isEqualTo("original")
        assertThat(copied.title).isEqualTo("updated")
    }

    @Test
    fun `toString contains class name and fields`() {
        val item = VideoListItem(aid = 1L, cid = 10L, title = "test")

        assertThat(item.toString()).contains("VideoListItem")
        assertThat(item.toString()).contains("aid=1")
        assertThat(item.toString()).contains("cid=10")
        assertThat(item.toString()).contains("test")
    }

    // ── SeasonDetail.toVideoListItems ────────────────────────────────

    private fun seasonEpisode(
        id: Int,
        aid: Long,
        cid: Long,
        title: String = "$id",
        longTitle: String = "第${id}集",
    ) = Episode(
        id = id,
        aid = aid,
        bvid = "BV$id",
        cid = cid,
        epid = id * 100,
        title = title,
        longTitle = longTitle,
        cover = "",
        duration = 1440,
        dimension = null,
    )

    private fun seasonDetail(
        episodes: List<Episode>,
        sections: List<Section> = emptyList(),
    ) = SeasonDetail(
        title = "葫芦兄弟",
        styles = emptyList(),
        cover = "",
        description = "",
        subType = 4,
        seasonId = 2514,
        userStatus = SeasonDetail.UserStatus(follow = false, pay = false),
        publish = SeasonDetail.Publish(isPublished = true, publishDate = ""),
        newEpDesc = "",
        episodes = episodes,
        sections = sections,
    )

    @Test
    fun `toVideoListItems lists main episodes before extra sections`() {
        val pv = seasonEpisode(id = 9, aid = 900L, cid = 9000L, title = "预告", longTitle = "")

        val items =
            seasonDetail(
                episodes = listOf(seasonEpisode(1, 100L, 1000L), seasonEpisode(2, 200L, 2000L)),
                sections = listOf(Section(id = 5, title = "PV", episodes = listOf(pv))),
            ).toVideoListItems()

        assertThat(items.map { it.aid }).containsExactly(100L, 200L, 900L).inOrder()
    }

    @Test
    fun `toVideoListItems carries the ids needed to play a bangumi episode`() {
        // 分集 ID 决定取流走番剧接口，season ID 标记这一项来自整季分集列表
        val items = seasonDetail(episodes = listOf(seasonEpisode(1, 100L, 1000L))).toVideoListItems()

        assertThat(items.single().aid).isEqualTo(100L)
        assertThat(items.single().cid).isEqualTo(1000L)
        assertThat(items.single().epid).isEqualTo(100)
        assertThat(items.single().seasonId).isEqualTo(2514)
    }

    @Test
    fun `toVideoListItems uses the display title instead of the bare episode number`() {
        // 番剧接口的 title 只是序号，直接用的话选集列表里全是 1、2、3
        val items =
            seasonDetail(
                episodes =
                    listOf(
                        seasonEpisode(1, 100L, 1000L, title = "1", longTitle = "神峰奇遇"),
                        seasonEpisode(2, 200L, 2000L, title = "2", longTitle = "七色葫芦"),
                    ),
            ).toVideoListItems()

        assertThat(items.map { it.title }).containsExactly("1 神峰奇遇", "2 七色葫芦").inOrder()
    }

    @Test
    fun `toVideoListItems is empty for a season without episodes`() {
        assertThat(seasonDetail(episodes = emptyList()).toVideoListItems()).isEmpty()
    }
}
