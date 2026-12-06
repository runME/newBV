package dev.frost819.newbv.app.ui.navigation

import androidx.navigation.NavController
import dev.frost819.newbv.app.ui.component.videocard.VideoCardData
import dev.frost819.newbv.biliapi.util.AvBvConverter

/**
 * 提交搜索：关键词是 BV 号时直接打开对应视频，否则进入搜索结果页。
 *
 * BV 号唯一对应一个视频，再按关键词搜索没有意义。目标视频按视频卡统一入口进入，
 * 因此遵循「显示视频信息」偏好：开启时进详情页，关闭时直接播放。
 *
 * @param keyword 搜索关键词，首尾空白会被忽略
 */
fun NavController.navigateFromSearch(keyword: String) {
    val trimmed = keyword.trim()
    if (!AvBvConverter.isBvId(trimmed)) {
        navigate(SearchResultRoute(keyword = trimmed))
        return
    }
    // 标题、封面由详情接口补全，这里只需要 aid 与 bvid
    navigateFromVideoCard(
        VideoCardData(
            avid = AvBvConverter.bv2av(trimmed),
            bvid = trimmed,
            title = "",
            cover = "",
            upName = "",
        ),
    )
}
