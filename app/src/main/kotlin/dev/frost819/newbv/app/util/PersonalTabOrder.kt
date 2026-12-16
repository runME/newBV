package dev.frost819.newbv.app.util

import dev.frost819.newbv.data.datastore.PersonalTopNavItem

/**
 * 个人页顶部 Tab 的默认显示顺序（从左到右）：收藏、历史、追番、稍后再看。
 *
 * 这是没置顶别的 Tab 时的顺序，也是置顶了别的 Tab 之后「其余 Tab」的先后。
 * 收藏和历史在这里是挨着的，置顶只是把一个 Tab 挪到最前，所以这两个始终相邻。
 */
internal val defaultPersonalTabOrder: List<PersonalTopNavItem> =
    listOf(
        PersonalTopNavItem.Favorite,
        PersonalTopNavItem.History,
        PersonalTopNavItem.FollowingSeason,
        PersonalTopNavItem.ToView,
    )

/**
 * 个人页顶部 Tab 的显示顺序。
 *
 * 置顶的 Tab 排在最左，其余按 [defaultPersonalTabOrder] 跟在后面。只有历史被置顶时它排在收藏左边
 * （置顶的必须在最左）。
 *
 * [PersonalTopNavItem] 的枚举顺序是持久化用的（按 ordinal 存，见 `Prefs.firstPersonalTopNavItem`），
 * 不能拿它当显示顺序改：枚举里稍后再看排在最前、历史排在收藏前面，那不是用户看到的顺序。
 *
 * @param first 置顶的 Tab
 * @return 从左到右的完整 Tab 列表，每个 Tab 各出现一次；没登记进 [defaultPersonalTabOrder] 的 Tab 排在最后
 */
internal fun orderPersonalTabs(first: PersonalTopNavItem): List<PersonalTopNavItem> =
    listOf(first) +
        defaultPersonalTabOrder.filter { it != first } +
        PersonalTopNavItem.entries.filter { it != first && it !in defaultPersonalTabOrder }
