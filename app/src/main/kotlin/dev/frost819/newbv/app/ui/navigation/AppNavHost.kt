package dev.frost819.newbv.app.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import dev.frost819.newbv.app.network.cast.CastCommand
import dev.frost819.newbv.app.network.cast.CastCommandBus
import dev.frost819.newbv.app.ui.screen.detail.videoDetailScreen
import dev.frost819.newbv.app.ui.screen.home.homeScreen
import dev.frost819.newbv.app.ui.screen.live.liveAreaScreen
import dev.frost819.newbv.app.ui.screen.live.liveFollowScreen
import dev.frost819.newbv.app.ui.screen.login.loginScreen
import dev.frost819.newbv.app.ui.screen.pgc.pgcFeatureScreen
import dev.frost819.newbv.app.ui.screen.player.livePlayerScreen
import dev.frost819.newbv.app.ui.screen.player.seasonPlayerScreen
import dev.frost819.newbv.app.ui.screen.player.videoPlayerScreen
import dev.frost819.newbv.app.ui.screen.search.searchResultScreen
import dev.frost819.newbv.app.ui.screen.settings.settingsScreen
import dev.frost819.newbv.app.ui.screen.user.followScreen
import dev.frost819.newbv.app.ui.screen.user.userSpaceScreen
import dev.frost819.newbv.app.ui.screen.user.userSwitchScreen
import dev.frost819.newbv.core.log.Loggers

/**
 * 应用 Navigation 宿主。
 *
 * 单 Activity 架构：所有页面通过 Navigation-Compose 导航，无新 Activity 启动。
 * 路由定义见 [Routes]。
 *
 * 投屏的「播放」指令也在这里落地：手机端发来的 [CastCommand.PlayVideo] / [CastCommand.PlayLive]
 * 从任何页面都能直接打开播放器，与从卡片点进去走同一个入口。
 *
 * @param navController 导航控制器，默认使用 [rememberNavController]
 * @param startDestination 起始路由，默认 [HomeRoute]
 * @param castCommandBus 投屏指令总线；由 [dev.frost819.newbv.app.MainActivity] 注入，预览 / 测试可不传
 */
@Composable
fun AppNavHost(
    navController: NavHostController = rememberNavController(),
    startDestination: Any = HomeRoute,
    castCommandBus: CastCommandBus? = null,
) {
    val logger = Loggers.get("AppNavHost")

    LaunchedEffect(castCommandBus, navController) {
        val bus = castCommandBus ?: return@LaunchedEffect
        bus.commands.collect { command ->
            when (command) {
                is CastCommand.PlayVideo -> {
                    logger.info { "[CAST] play video aid=${command.aid}, cid=${command.cid}, epid=${command.epid}" }
                    navController.navigateToVideoPlayer(
                        VideoPlayerRoute(
                            aid = command.aid,
                            cid = command.cid,
                            epid = command.epid.takeIf { it > 0 }?.toLong(),
                        ),
                    )
                }

                is CastCommand.PlayLive -> {
                    logger.info { "[CAST] play live roomId=${command.roomId}" }
                    navController.navigate(LivePlayerRoute(roomId = command.roomId)) { launchSingleTop = true }
                }

                // 暂停 / 继续 / 跳转 / 停止 / 弹幕开关由播放器处理
                else -> Unit
            }
        }
    }

    LaunchedEffect(navController) {
        var previousRoute: String? = null
        navController.currentBackStackEntryFlow.collect { entry ->
            val route = entry.destination.route?.substringAfterLast('.') ?: "unknown"
            if (previousRoute != null && previousRoute != route) {
                logger.info { "[NAV] from=$previousRoute to=$route" }
            }
            previousRoute = route
        }
    }

    NavHost(
        navController = navController,
        startDestination = startDestination,
    ) {
        // ── 主流程 ────────────────────────────────────────────────────
        homeScreen(navController)
        searchResultScreen(navController)

        // ── 视频详情 ─────────────────────────────────────────────────
        videoDetailScreen(navController)

        // ── 直播 ─────────────────────────────────────────────────────
        liveAreaScreen(navController)
        liveFollowScreen(navController)

        // ── 播放器 ───────────────────────────────────────────────────
        videoPlayerScreen(navController)
        seasonPlayerScreen(navController)
        livePlayerScreen(navController)

        // ── 用户 ─────────────────────────────────────────────────────
        userSpaceScreen(navController)
        followScreen(navController)

        // ── PGC ──────────────────────────────────────────────────────
        pgcFeatureScreen(navController)

        // ── 设置 ─────────────────────────────────────────────────────
        settingsScreen(navController)
        userSwitchScreen(navController)

        // ── 登录 ─────────────────────────────────────────────────────
        loginScreen(navController)
    }
}
