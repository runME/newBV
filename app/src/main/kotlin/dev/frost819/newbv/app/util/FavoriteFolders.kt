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

/**
 * 默认收藏夹不让它排在第一位。
 *
 * 接口按用户在网页端拖出来的顺序返回，默认收藏夹没人动过的话就排第一；但它只是一键收藏的落脚点，
 * 用户自己建的第一个收藏夹通常才是常看的那个。所以只把名字还叫「默认收藏夹」的那个挪到第二位，
 * 原来第二的顶上来，其余顺序不动。默认收藏夹不在第一位（用户已在网页端排过）或改过名的，都按接口顺序。
 *
 * @return 排好序的列表；不需要调整时返回原列表。
 */
internal fun List<FavoriteFolderMetadata>.withDefaultFolderSecond(): List<FavoriteFolderMetadata> {
    if (size < 2 || first().title != DEFAULT_FAVORITE_FOLDER_TITLE) return this
    return listOf(this[1], this[0]) + subList(2, size)
}
