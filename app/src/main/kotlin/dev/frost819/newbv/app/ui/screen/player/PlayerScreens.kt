package dev.frost819.newbv.app.ui.screen.player

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import dev.frost819.newbv.app.ui.component.PlaceholderScreen
import dev.frost819.newbv.app.ui.navigation.LivePlayerRoute
import dev.frost819.newbv.app.ui.navigation.SeasonPlayerRoute
import dev.frost819.newbv.app.ui.navigation.VideoPlayerRoute
import dev.frost819.newbv.app.ui.state.live.LivePlayerState
import dev.frost819.newbv.app.ui.state.player.PlayerState
import dev.frost819.newbv.app.viewmodel.player.DanmakuViewModel
import dev.frost819.newbv.app.viewmodel.player.PlayerViewModel
import dev.frost819.newbv.app.viewmodel.player.SubtitleViewModel
import dev.frost819.newbv.app.viewmodel.player.VideoListViewModel

/**
 * 视频播放器页面注册。
 *
 * 从 [VideoPlayerRoute] 提取参数，初始化 PlayerViewModel 和 DanmakuViewModel，
 * 配置全屏 + 隐藏系统栏，然后渲染 [VideoPlayerScreen]。
 */
fun NavGraphBuilder.videoPlayerScreen(navController: NavController) {
    composable<VideoPlayerRoute> { backStackEntry ->
        val route = backStackEntry.toRoute<VideoPlayerRoute>()
        val context = LocalContext.current
        val playerViewModel: PlayerViewModel = hiltViewModel()
        val danmakuViewModel: DanmakuViewModel = hiltViewModel()
        val subtitleViewModel: SubtitleViewModel = hiltViewModel()
        val videoListViewModel: VideoListViewModel = hiltViewModel()

        // 初始化播放器状态 + 加载视频资源（顺序执行，避免竞态）
        LaunchedEffect(route.aid) {
            // 返回本页时播放器仍在 ViewModel 中，跳过重复加载以保留进度
            if (playerViewModel.isSessionStarted) return@LaunchedEffect
            // 1. 设置播放状态（aid/cid/title 等）。
            //    fromSeason 恒为 false：番剧分集的进度沿用按 aid/cid 上报，subType / seasonId 用不上；
            //    取流走番剧接口还是普通视频接口由 epid 决定（PlayerViewModel.fetchPlayData）
            playerViewModel.init(
                aid = route.aid,
                cid = route.cid,
                epid = route.epid?.toInt(),
                title = route.title,
                lastPlayed = 0,
                fromSeason = false,
                subType = 0,
                seasonId = 0,
                authorName = "",
            )
            // 2. 设置当前视频 aid（过滤 repository 数据，防止叠加打开错位）
            videoListViewModel.setCurrentAid(route.aid)
            // 3. 详情请求先发出去：创建播放器、初始化弹幕引擎的这段时间它就在路上。
            //    路由带着分 P 时取流也不等详情（见 PlayerViewModel.loadVideoDetail）
            val playWithoutDetail = route.cid != 0L
            val detailLoaded =
                playerViewModel.startVideoDetailLoad(
                    aid = route.aid,
                    bvid = route.bvid,
                    playbackAlreadyRequested = playWithoutDetail,
                )
            // 4. 初始化 ExoPlayer（同步，确保 videoPlayer 就绪）
            playerViewModel.initVideoPlayer(context)
            // 5. 初始化弹幕播放器
            danmakuViewModel.init()
            if (!playWithoutDetail) {
                // 未指定分 P（route.cid 为 0，如首页/推荐封面直进）：分 P 只能从详情里拿，等它。
                // 加载失败不影响播放，只是没有历史进度与选集列表
                detailLoaded.await()
            }
            // 6. 获取播放地址并开始播放。分 P 是指定的时取流不等详情：
            //    历史进度、番剧分集的身份由详情回来后补上
            playerViewModel.markSessionStarted()
            playerViewModel.loadVideoWithResources()
            // 7. 加载弹幕、字幕（不挡起播；route.cid 为 0 时用的是详情补上的 cid）。
            //    弹幕分段加载按历史进度（秒 → 毫秒）定位初始分段
            val actualCid = playerViewModel.uiState.value.cid
            danmakuViewModel.loadDanmaku(
                aid = route.aid,
                cid = actualCid,
                initialPositionMs =
                    playerViewModel.uiState.value.lastPlayed
                        .toLong() * 1000,
            )
            danmakuViewModel.loadDanmakuMask()
            subtitleViewModel.loadSubtitleList(route.aid, actualCid)
        }

        // 离开页面（如打开详情/UP 主空间）时暂停并取消待执行的自动连播；
        // 播放器与弹幕保留在 ViewModel 中，返回后保持暂停（issue #346）
        DisposableEffect(Unit) {
            onDispose {
                playerViewModel.onPlayerPageInactive()
                danmakuViewModel.pause()
            }
        }

        // 全屏 + 隐藏系统栏，并按播放状态保持屏幕常亮（issue #283）
        val playerUiState by playerViewModel.uiState.collectAsState()
        PlayerWindowEffect(
            keepScreenOn = playerUiState.playerState == PlayerState.Playing || playerUiState.isBuffering,
        )

        VideoPlayerScreen(
            navController = navController,
            playerViewModel = playerViewModel,
            danmakuViewModel = danmakuViewModel,
            subtitleViewModel = subtitleViewModel,
            videoListViewModel = videoListViewModel,
        )
    }
}

fun NavGraphBuilder.seasonPlayerScreen(navController: NavController) {
    composable<SeasonPlayerRoute> { backStackEntry ->
        val route = backStackEntry.toRoute<SeasonPlayerRoute>()
        PlaceholderScreen(title = "Season Player (epid=${route.epid}, sid=${route.sid})")
    }
}

fun NavGraphBuilder.livePlayerScreen(navController: NavController) {
    composable<LivePlayerRoute> { backStackEntry ->
        val route = backStackEntry.toRoute<LivePlayerRoute>()
        val context = LocalContext.current
        val viewModel: dev.frost819.newbv.app.viewmodel.live.LivePlayerViewModel = hiltViewModel()
        val danmakuViewModel: DanmakuViewModel = hiltViewModel()

        LaunchedEffect(route.roomId) {
            viewModel.init(
                roomId = route.roomId,
                title = route.title,
                cover = route.cover,
            )
            danmakuViewModel.init()
            viewModel.initVideoPlayer(context)
            viewModel.loadLive(
                roomId = route.roomId,
                danmakuPlayer = danmakuViewModel.danmakuPlayer,
            )
        }

        DisposableEffect(Unit) {
            onDispose {
                viewModel.detachPlayer()
                danmakuViewModel.release()
            }
        }

        // 切到后台（HOME 等）：停掉声音与弹幕连接，否则直播间在后台照常出声、弹幕 WebSocket 白耗流量；
        // 回到前台只把弹幕接回来，起播留给用户按播放（与点播页一致）
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner) {
            val observer =
                LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_PAUSE -> viewModel.onPlayerPageInactive()
                        Lifecycle.Event.ON_RESUME -> viewModel.onPlayerPageActive()
                        else -> {}
                    }
                }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
            }
        }

        // 全屏 + 隐藏系统栏，并按播放状态保持屏幕常亮（issue #283）
        val liveUiState by viewModel.uiState.collectAsState()
        PlayerWindowEffect(
            keepScreenOn = liveUiState.playerState == LivePlayerState.Playing || liveUiState.isBuffering,
        )

        LivePlayerScreen(
            navController = navController,
            viewModel = viewModel,
            danmakuViewModel = danmakuViewModel,
        )
    }
}

/**
 * 播放器页面通用窗口效果。
 *
 * 进入时全屏 + 隐藏系统栏，离开时恢复系统栏；播放/缓冲期间
 * 添加 [WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON]，暂停/结束/出错后清除，
 * 使暂停后可正常进入系统屏保，且离开播放页时兜底清除避免常亮泄漏。
 *
 * 全屏与常亮拆成两个 [DisposableEffect]：全屏仅在进入/离开时切换，
 * 常亮随 [keepScreenOn] 变化，避免暂停时反复 show/hide 系统栏造成闪烁。
 *
 * @param keepScreenOn 是否需要保持屏幕常亮。
 */
@Composable
private fun PlayerWindowEffect(keepScreenOn: Boolean) {
    val window = LocalActivity.current?.window

    // 全屏 + 隐藏系统栏
    DisposableEffect(window) {
        window?.let {
            WindowCompat.setDecorFitsSystemWindows(it, false)
            WindowInsetsControllerCompat(it, it.decorView).apply {
                hide(WindowInsetsCompat.Type.systemBars())
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
        onDispose {
            window?.let {
                WindowCompat.setDecorFitsSystemWindows(it, true)
                WindowInsetsControllerCompat(it, it.decorView).show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    // 播放/缓冲期间保持屏幕常亮
    DisposableEffect(window, keepScreenOn) {
        if (keepScreenOn) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
}
