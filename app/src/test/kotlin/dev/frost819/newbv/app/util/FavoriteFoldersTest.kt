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
}
