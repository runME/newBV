package dev.frost819.newbv.app.util

import dev.frost819.newbv.biliapi.entity.FavoriteFolderMetadata

private const val DEFAULT_FAVORITE_FOLDER_TITLE = "默认收藏夹"

/**
 * 找出用户的默认收藏夹。
 *
 * 默认收藏夹是注册账号时自动创建的，不能删除，id 在所有收藏夹里最小；名字通常是「默认收藏夹」，
 * 但用户可以改名。所以先按名字找，找不到就取 id 最小的那个，而不是直接报「未找到默认收藏夹」。
 *
 * @return 默认收藏夹；列表为空时返回 null。
 */
internal fun List<FavoriteFolderMetadata>.defaultFavoriteFolder(): FavoriteFolderMetadata? =
    firstOrNull { it.title == DEFAULT_FAVORITE_FOLDER_TITLE } ?: minByOrNull { it.id }
