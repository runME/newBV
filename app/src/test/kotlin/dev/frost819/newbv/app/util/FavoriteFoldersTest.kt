package dev.frost819.newbv.app.util

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.biliapi.entity.FavoriteFolderMetadata
import org.junit.jupiter.api.Test

/**
 * [defaultFavoriteFolder] 的单元测试。
 *
 * 验证按名字匹配优先、默认收藏夹改名后退回到 id 最小的收藏夹、空列表返回 null。
 */
class FavoriteFoldersTest {
    private fun folder(
        id: Long,
        title: String,
    ) = FavoriteFolderMetadata(
        id = id,
        fid = id,
        mid = 1L,
        title = title,
        cover = null,
        videoInThisFav = false,
        mediaCount = 0,
    )

    @Test
    fun `folder named default is preferred`() {
        val folders = listOf(folder(id = 10, title = "默认收藏夹"), folder(id = 5, title = "电影"))

        assertThat(folders.defaultFavoriteFolder()?.id).isEqualTo(10L)
    }

    @Test
    fun `renamed default folder falls back to the folder with the smallest id`() {
        val folders =
            listOf(folder(id = 30, title = "番剧"), folder(id = 12, title = "我的收藏"), folder(id = 45, title = "电影"))

        assertThat(folders.defaultFavoriteFolder()?.id).isEqualTo(12L)
    }

    @Test
    fun `empty list returns null`() {
        assertThat(emptyList<FavoriteFolderMetadata>().defaultFavoriteFolder()).isNull()
    }

    // ── withDefaultFolderSecond ──────────────────────────────────────

    @Test
    fun `default folder in first place moves to second and the rest keep their order`() {
        val folders =
            listOf(
                folder(id = 1, title = "默认收藏夹"),
                folder(id = 2, title = "儿童 英语"),
                folder(id = 3, title = "纪录片"),
                folder(id = 4, title = "电影"),
            )

        val ordered = folders.withDefaultFolderSecond()

        assertThat(ordered.map { it.id }).containsExactly(2L, 1L, 3L, 4L).inOrder()
    }

    @Test
    fun `default folder not in first place keeps the server order`() {
        val folders =
            listOf(folder(id = 2, title = "儿童 英语"), folder(id = 1, title = "默认收藏夹"), folder(id = 3, title = "电影"))

        assertThat(folders.withDefaultFolderSecond()).isSameInstanceAs(folders)
    }

    @Test
    fun `renamed default folder is left alone`() {
        // 改过名的默认收藏夹认不出来：仍按接口顺序，不能靠「id 最小」去猜着挪
        val folders = listOf(folder(id = 1, title = "我的收藏"), folder(id = 2, title = "儿童 英语"))

        assertThat(folders.withDefaultFolderSecond().map { it.id }).containsExactly(1L, 2L).inOrder()
    }

    @Test
    fun `single folder or empty list is returned unchanged`() {
        val single = listOf(folder(id = 1, title = "默认收藏夹"))
        val empty = emptyList<FavoriteFolderMetadata>()

        assertThat(single.withDefaultFolderSecond()).isSameInstanceAs(single)
        assertThat(empty.withDefaultFolderSecond()).isSameInstanceAs(empty)
    }
}
