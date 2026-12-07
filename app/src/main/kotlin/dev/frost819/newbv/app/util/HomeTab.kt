package dev.frost819.newbv.app.util

import dev.frost819.newbv.data.datastore.HomeTopNavItem

/**
 * 首页排在最前面的分类（进入首页时选中、拿到初始焦点的就是它）。
 *
 * 首选分类是「动态」而用户没有登录时换成推荐：动态页在未登录时只有一句「请先登录」，
 * 新用户第一次打开不该落在一个什么都看不了的页面上。顶部分类从这个分类开始排，
 * 所以未登录时动态排在最后；登录后恢复成偏好里的顺序。
 *
 * @param preferred 偏好设置里的首选分类
 * @param isLogin 当前是否已登录
 */
internal fun initialHomeTab(
    preferred: HomeTopNavItem,
    isLogin: Boolean,
): HomeTopNavItem = if (preferred == HomeTopNavItem.Dynamics && !isLogin) HomeTopNavItem.Recommend else preferred
