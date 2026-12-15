package dev.frost819.newbv.app.util

import dev.frost819.newbv.data.datastore.PersonalTopNavItem

/**
 * 个人页顶部 Tab 的显示顺序。
 *
 * 置顶的 Tab 排在最左，其余按组轮转跟在后面；收藏和历史算一组，始终挨在一起，不因为置顶的是哪一个
 * 而被拆到两头。只有历史被置顶时它排在这一组的最前面（置顶的必须在最左），这时变成历史在收藏左边。
 *
 * [PersonalTopNavItem] 的枚举顺序是持久化用的（按 ordinal 存，见 `Prefs.firstPersonalTopNavItem`），
 * 不能拿它当显示顺序改。历史原先排在收藏前面，就是直接用了枚举顺序的缘故。
 *
 * @param first 置顶的 Tab
 * @return 从左到右的完整 Tab 列表，每个 Tab 各出现一次
 */
internal fun orderPersonalTabs(first: PersonalTopNavItem): List<PersonalTopNavItem> {
    val groups =
        listOf(
            listOf(PersonalTopNavItem.ToView),
            listOf(PersonalTopNavItem.Favorite, PersonalTopNavItem.History),
            listOf(PersonalTopNavItem.FollowingSeason),
        )
    val startIndex = groups.indexOfFirst { first in it }
    // 四个 Tab 都在上面三组里；真漏了哪个就退回枚举顺序，至少不让 Tab 消失
    if (startIndex == -1) return PersonalTopNavItem.entries
    val ordered = (groups.drop(startIndex) + groups.take(startIndex)).flatten().toMutableList()
    if (first == PersonalTopNavItem.History) {
        ordered.removeAt(ordered.indexOf(first))
        ordered.add(0, first)
    }
    return ordered
}
