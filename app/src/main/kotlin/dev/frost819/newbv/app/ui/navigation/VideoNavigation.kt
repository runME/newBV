package dev.frost819.newbv.app.ui.navigation

import android.annotation.SuppressLint
import android.os.Bundle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavOptions
import androidx.navigation.navOptions
import dev.frost819.newbv.app.ui.component.videocard.VideoCardData
import dev.frost819.newbv.biliapi.util.AvBvConverter
import dev.frost819.newbv.biliapi.util.VideoIdParser
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.data.datastore.Prefs

private val logger = Loggers.get("VideoNavigation")

/**
 * 视频卡统一导航入口。
 *
 * 按优先级决定目标：
 * 1. **番剧**（有有效 EP ID）→ 番剧详情页（[PgcFeatureRoute]）
 * 2. **普通视频** + `forceDetail || showVideoInfo` → 视频详情页（[VideoDetailRoute]）
 * 3. **普通视频** + 直进播放 → 播放器（[VideoPlayerRoute]），弹出已有播放器保证单例，
 *    并把它之上打开的页面放回新播放器之下（见 [navigateToVideoPlayer]）
 *
 * @param data 卡片数据（含 aid/cid/bvid/epid/title/cover）
 * @param forceDetail 强制进入详情页（用于卡片的“详情”操作，忽略 `showVideoInfo`）
 */
fun NavController.navigateFromVideoCard(
    data: VideoCardData,
    forceDetail: Boolean = false,
) {
    logger.info {
        "[CARD] click aid=${data.avid}, cid=${data.cid ?: 0L}, epid=${data.epid}, title=${data.title.take(80)}"
    }
    val epid = data.epid?.takeIf { it != 0 }
    when {
        epid != null -> {
            navigate(PgcFeatureRoute(epid = epid.toLong()))
        }

        forceDetail || Prefs.showVideoInfo -> {
            navigate(VideoDetailRoute(aid = data.avid, bvid = data.bvid))
        }

        else -> {
            navigateToVideoPlayer(
                VideoPlayerRoute(
                    aid = data.avid,
                    cid = data.cid ?: 0L,
                    bvid = data.bvid,
                    title = data.title,
                    cover = data.cover,
                ),
            )
        }
    }
}

/**
 * 进入点播播放器，同时保持返回栈中只有一个播放器。
 *
 * 所有「进入点播播放器」的导航都应经过这里。栈里已有的播放器会被弹出；如果旧播放器之上
 * 还开着页面（从播放器进入的 UP 主页、详情页，以及从它们继续进入的页面），这些页面按原顺序
 * 放回到新播放器之下——否则从这些页面点视频直进播放后，返回会落到旧播放器的下一层，
 * 而不是刚才所在的页面。
 *
 * 放回去的页面是新的返回栈条目，返回时重新加载。
 *
 * @param route 要进入的播放器路由
 */
fun NavController.navigateToVideoPlayer(route: VideoPlayerRoute) {
    // 旧播放器之上的页面，自下而上
    val pagesAbovePlayer = pagesAboveLastVideoPlayer()
    val bottomPage = pagesAbovePlayer.firstOrNull()
    if (bottomPage == null) {
        navigate(route) {
            popUpTo<VideoPlayerRoute> { inclusive = true }
            launchSingleTop = true
        }
        return
    }
    // 借最底下那个页面的导航完成「弹出旧播放器」，其余页面和播放器依次压到它上面
    navigateToEntry(bottomPage, navOptions { popUpTo<VideoPlayerRoute> { inclusive = true } })
    pagesAbovePlayer.drop(1).forEach { navigateToEntry(it) }
    navigate(route) { launchSingleTop = true }
}

/**
 * 返回栈中最后一个点播播放器之上的全部页面，自下而上；栈里没有播放器时为空。
 *
 * 读取完整返回栈没有公开 API（[NavController.previousBackStackEntry] 只能看到当前条目的下一个），
 * 只能用限制在库组内使用的 [NavController.currentBackStack]。它自 Navigation 2.9 起是稳定的
 * StateFlow；升级 Navigation 时若签名有变会在编译期暴露，不会悄悄出错。
 */
@SuppressLint("RestrictedApi")
private fun NavController.pagesAboveLastVideoPlayer(): List<NavBackStackEntry> {
    val entries = currentBackStack.value
    val playerIndex = entries.indexOfLast { it.destination.hasRoute(VideoPlayerRoute::class) }
    if (playerIndex == -1) return emptyList()
    return entries.subList(playerIndex + 1, entries.size).toList()
}

/**
 * 按原参数重新进入某个返回栈条目对应的页面。
 *
 * @param entry 要复现的返回栈条目
 * @param navOptions 本次导航的附加选项
 */
private fun NavController.navigateToEntry(
    entry: NavBackStackEntry,
    navOptions: NavOptions? = null,
) {
    navigate(entry.destination.id, Bundle(entry.arguments), navOptions)
}

/**
 * 播放器内“打开视频详情”导航。
 *
 * 始终在播放器之上新建视频详情页并保留播放器，返回后可继续播放。
 * 无论播放器下层是什么页面（首页、详情页等），都再开一个详情页，
 * 避免回退到旧详情页而丢掉当前正在播放的播放器。
 *
 * @param aid 当前播放视频的 AV 号
 */
fun NavController.navigateToVideoDetailFromPlayer(aid: Long) {
    navigate(VideoDetailRoute(aid = aid)) {
        launchSingleTop = true
    }
}

/**
 * 尝试把用户输入当作视频 ID 直达详情页。
 *
 * 支持 BV 号、AV 号与 B 站视频链接（见 [VideoIdParser]）。命中时直接打开
 * 视频详情页，跳过搜索接口——这类输入用搜索结果反而要多点一次。
 *
 * @param input 搜索框中用户输入的内容。
 * @return true 表示已识别为视频 ID 并完成导航；false 表示应回退到普通搜索。
 */
fun NavController.navigateToVideoById(input: String): Boolean {
    val bvid = VideoIdParser.parseBvid(input) ?: return false
    val aid = AvBvConverter.bv2av(bvid)
    logger.info { "[CARD] search by video id input=${input.take(60)} bvid=$bvid aid=$aid" }
    navigate(VideoDetailRoute(aid = aid, bvid = bvid)) {
        launchSingleTop = true
    }
    return true
}

/**
 * 视频详情页发现这个稿件是番剧的一集时，换成番剧详情页。
 *
 * 视频详情页被替换掉而不是叠在下面：它只认得出这一集，返回时直接回到来源页，
 * 不会先经过一个只有这一集的详情页。
 *
 * @param epid 这一集的分集 ID
 */
fun NavController.navigateToSeasonFromVideoDetail(epid: Int) {
    navigate(PgcFeatureRoute(epid = epid.toLong())) {
        popUpTo<VideoDetailRoute> { inclusive = true }
    }
}
