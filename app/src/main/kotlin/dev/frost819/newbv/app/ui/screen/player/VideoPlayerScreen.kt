package dev.frost819.newbv.app.ui.screen.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.navigation.NavController
import dev.frost819.newbv.app.entity.player.VideoListItem
import dev.frost819.newbv.app.entity.player.shortcut.PlayerCustomShortcutAction
import dev.frost819.newbv.app.ui.component.comment.CommentDialogMode
import dev.frost819.newbv.app.ui.component.comment.CommentsDialog
import dev.frost819.newbv.app.ui.component.player.VideoInteractionDialog
import dev.frost819.newbv.app.ui.component.player.VideoPlayerController
import dev.frost819.newbv.app.ui.component.rememberDoublePressExit
import dev.frost819.newbv.app.ui.component.videocard.VideoCardData
import dev.frost819.newbv.app.ui.component.videocard.isPgc
import dev.frost819.newbv.app.ui.navigation.UserSpaceRoute
import dev.frost819.newbv.app.ui.navigation.navigateFromVideoCard
import dev.frost819.newbv.app.ui.navigation.navigateToVideoDetailFromPlayer
import dev.frost819.newbv.app.ui.state.player.PlayerState
import dev.frost819.newbv.app.util.ToastUtils
import dev.frost819.newbv.app.util.VideoShotImageCache
import dev.frost819.newbv.app.viewmodel.comment.CommentViewModel
import dev.frost819.newbv.app.viewmodel.player.AiSummaryViewModel
import dev.frost819.newbv.app.viewmodel.player.DanmakuViewModel
import dev.frost819.newbv.app.viewmodel.player.PlayerViewModel
import dev.frost819.newbv.app.viewmodel.player.SubtitleViewModel
import dev.frost819.newbv.app.viewmodel.player.VideoListViewModel
import dev.frost819.newbv.app.viewmodel.player.VideoPlayerMenuNavItem
import dev.frost819.newbv.app.viewmodel.settings.BlockViewModel
import dev.frost819.newbv.biliapi.entity.danmaku.DanmakuMaskFrame
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.danmaku.component.DanmakuPlayerCompose
import dev.frost819.newbv.danmaku.util.DanmakuMaskFinder
import dev.frost819.newbv.danmaku.util.calculateMaskDelay
import dev.frost819.newbv.danmaku.util.danmakuMask
import dev.frost819.newbv.player.BvVideoPlayer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlin.math.absoluteValue

/**
 * 视频播放器页面。
 *
 * 收集 5 个 ViewModel 的状态，组装 UI 层并传递给 [VideoPlayerController]。
 * 管理播放器生命周期、心跳、弹幕蒙版更新循环。
 */
@Composable
fun VideoPlayerScreen(
    navController: NavController,
    playerViewModel: PlayerViewModel = hiltViewModel(),
    danmakuViewModel: DanmakuViewModel = hiltViewModel(),
    subtitleViewModel: SubtitleViewModel = hiltViewModel(),
    videoListViewModel: VideoListViewModel = hiltViewModel(),
    commentViewModel: CommentViewModel = hiltViewModel(),
    aiSummaryViewModel: AiSummaryViewModel = hiltViewModel(),
    blockViewModel: BlockViewModel = hiltViewModel(),
) {
    val logger = Loggers.get("VideoPlayerScreen")
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val videoPlayer = playerViewModel.videoPlayer
    val danmakuPlayer = danmakuViewModel.danmakuPlayer

    val uiState by playerViewModel.uiState.collectAsState()
    val seekerState = playerViewModel.seekerState.collectAsState()
    val danmakuState by danmakuViewModel.danmakuState.collectAsState()
    val danmakuMask by danmakuViewModel.danmakuMask.collectAsState()
    val videoListState by videoListViewModel.videoListState.collectAsState()
    val subtitleState by subtitleViewModel.subtitleState.collectAsState()
    val subtitleId by subtitleViewModel.subtitleId.collectAsState()
    val subtitleData by subtitleViewModel.subtitleData.collectAsState()
    val subtitleList by subtitleViewModel.subtitleList.collectAsState()
    val sharedState by playerViewModel.videoSharedState.collectAsState()

    val maskFinder = remember { DanmakuMaskFinder() }
    var currentDanmakuMaskFrame by remember { mutableStateOf<DanmakuMaskFrame?>(null) }
    var showInteractionDialog by remember { mutableStateOf(false) }
    var showCommentsDialog by remember { mutableStateOf(false) }
    var resumeAfterComments by remember { mutableStateOf(false) }
    var resumeAfterInteraction by remember { mutableStateOf(false) }

    val videoShotCache by remember(uiState.videoShot) { mutableStateOf(VideoShotImageCache()) }

    // 弹幕热力以 State 透传给进度条叶子节点：分段每加载一段就更新一次，不该重组整个控制层
    val danmakuHeatmapState = danmakuViewModel.danmakuHeatmap.collectAsState()
    // 定时关闭的剩余时间每秒更新一次：只在顶部信息栏与定时面板里显示
    val sleepTimer by playerViewModel.sleepTimer.collectAsState()
    // AI 总结按需加载：导航焦点落到「AI 总结」上才请求，换视频后清空
    val aiSummary by aiSummaryViewModel.uiState.collectAsState()
    // 黑名单：交互弹窗里「屏蔽TA」的按钮状态要跟着变
    val blockedUsers by blockViewModel.blockedUsers.collectAsState()
    val blockedMids = remember(blockedUsers) { blockedUsers.mapTo(HashSet()) { it.mid } }

    // 打开评论面板：暂停播放与弹幕，并记录关闭后是否需要恢复
    fun openComments() {
        logger.info { "[CARD] openComments aid=${uiState.aid}" }
        // 看播放意图而不是 playerState：重新缓冲时状态不是 Playing，但用户并没有暂停
        resumeAfterComments = playerViewModel.wantsPlayback
        playerViewModel.pausePlayback()
        danmakuViewModel.pause()
        showCommentsDialog = true
    }

    // 关闭评论面板：返回键、面板按钮与自定义快捷键共用，避免恢复逻辑两套
    fun dismissComments() {
        showCommentsDialog = false
        if (resumeAfterComments) {
            playerViewModel.resumePlayback()
            danmakuViewModel.play()
        }
        resumeAfterComments = false
    }

    // 打开互动面板：暂停播放与弹幕，并记录关闭后是否需要恢复
    fun openInteraction() {
        logger.info { "[CARD] openVideoInteraction aid=${uiState.aid}" }
        resumeAfterInteraction = playerViewModel.wantsPlayback
        playerViewModel.pausePlayback()
        danmakuViewModel.pause()
        showInteractionDialog = true
    }

    // 关闭互动面板：返回键、面板按钮与自定义快捷键共用
    fun dismissInteraction() {
        showInteractionDialog = false
        if (resumeAfterInteraction) {
            playerViewModel.resumePlayback()
            danmakuViewModel.play()
        }
        resumeAfterInteraction = false
    }

    // 合并 UI 状态（包含 videoList 和 relatedVideos）
    val mergedUiState =
        remember(
            uiState,
            danmakuState,
            danmakuMask,
            subtitleState,
            subtitleId,
            subtitleData,
            subtitleList,
            videoListState.videoList,
            videoListState.relatedVideos,
        ) {
            uiState.copy(
                danmakuState = danmakuState,
                danmakuMask = danmakuMask,
                subtitleState = subtitleState,
                subtitleId = subtitleId,
                subtitleData = subtitleData,
                subtitleList = subtitleList,
                videoList = videoListState.videoList,
                relatedVideos = videoListState.relatedVideos.map { VideoCardData.fromRelatedVideo(it) },
            )
        }

    // 屏蔽备份的导入 / 导出结果只提示一句
    LaunchedEffect(Unit) {
        blockViewModel.uiEffect.collect { ToastUtils.show(context, it) }
    }

    // UI Effect 收集
    LaunchedEffect(Unit) {
        playerViewModel.uiEffect.collect { effect ->
            when (effect) {
                dev.frost819.newbv.app.ui.state.player.PlayerUiEffect.FinishActivity -> {
                    navController.popBackStack()
                }
                is dev.frost819.newbv.app.ui.state.player.PlayerUiEffect.ShowToast -> {
                    ToastUtils.show(context, effect.message)
                }
                dev.frost819.newbv.app.ui.state.player.PlayerUiEffect.PlayEnded -> {
                    playerViewModel.onPlaybackEnded()
                }
            }
        }
    }

    // 相关视频归属随当前播放视频切换（播放器内切视频不会更新导航路由参数）
    LaunchedEffect(uiState.aid) {
        videoListViewModel.setCurrentAid(uiState.aid)
    }

    // 切换视频事件：协调弹幕/字幕/蒙版重载
    LaunchedEffect(Unit) {
        playerViewModel.videoSwitchEvent.collect { event ->
            danmakuViewModel.clearDanmaku()
            // 切集瞬间历史进度尚未异步加载，通常从第 1 段开始；
            // 断点续播 seek 后由下方进度同步驱动目标段加载
            danmakuViewModel.loadDanmaku(
                aid = event.aid,
                cid = event.cid,
                initialPositionMs = uiState.lastPlayed.toLong() * 1000,
            )
            danmakuViewModel.loadDanmakuMask()
            subtitleViewModel.clearSubtitle()
            subtitleViewModel.loadSubtitleList(event.aid, event.cid)
            aiSummaryViewModel.reset()
        }
    }

    // 弹幕开着：视频播放中且未缓冲时弹幕运行；暂停/出错/结束/缓冲/弹幕关着时引擎停下，
    // 关着弹幕时不再只是把透明度设成 0 白白渲染
    val danmakuEnabled = danmakuState.enabledTypes.isNotEmpty()
    LaunchedEffect(uiState.playerState, uiState.isBuffering, danmakuEnabled) {
        if (danmakuViewModel.shouldRun(uiState.playerState, uiState.isBuffering, danmakuEnabled)) {
            danmakuViewModel.play()
        } else {
            danmakuViewModel.pause()
        }
    }

    // 弹幕时间轴同步：喂入视频位置，VM 内驱动分段加载并按位置跳变自动对齐引擎时钟。
    // 弹幕关着时不喂：引擎已停，也不必下载弹幕分段；重新打开后下一次节拍就会对齐并补加载
    LaunchedEffect(danmakuEnabled) {
        playerViewModel.seekerState
            .map { it.currentTime }
            .collect { position ->
                if (danmakuEnabled) danmakuViewModel.onVideoPositionChanged(position)
            }
    }

    // 弹幕倍速同步：初始默认倍速、菜单/快捷键切换、播放器重建等所有路径统一由播放速度状态驱动
    LaunchedEffect(uiState.playSpeed) {
        danmakuViewModel.updateSpeed(uiState.playSpeed)
    }

    // 心跳循环（5s 延迟后，每 15s 发送）
    LaunchedEffect(Unit) {
        delay(5000)
        while (isActive) {
            if (uiState.playerState == PlayerState.Playing) {
                playerViewModel.trySendHeartbeat()
            }
            delay(15000)
        }
    }

    // 弹幕蒙版更新循环
    LaunchedEffect(danmakuState.maskEnabled, danmakuMask) {
        if (!danmakuState.maskEnabled || danmakuMask == null) {
            currentDanmakuMaskFrame = null
            return@LaunchedEffect
        }
        maskFinder.reset()
        val mask = danmakuMask ?: return@LaunchedEffect
        var lastCheckTime = -1L
        while (isActive) {
            val currentTime = seekerState.value.currentTime
            val isPlaying = uiState.playerState == PlayerState.Playing
            val isTimeJumping = (currentTime - lastCheckTime).absoluteValue > 200
            if (isPlaying || isTimeJumping) {
                val foundFrame = maskFinder.findFrame(mask, currentTime)
                if (currentDanmakuMaskFrame != foundFrame) {
                    currentDanmakuMaskFrame = foundFrame
                }
                lastCheckTime = currentTime
                val delayTime = calculateMaskDelay(foundFrame, currentTime, isPlaying)
                delay(delayTime)
            } else {
                delay(500L)
            }
        }
    }

    // 生命周期管理：切到后台（HOME 等）时暂停并取消待执行的自动连播，
    // 避免倒计时在后台到点后启动播放器导致「无画面有声」；回到前台不自动续播，由用户手动开始
    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_PAUSE -> {
                        // 无论当前是否在播放都取消待执行的自动连播：
                        // 播放已结束（倒计时进行中）时同样需要在后台放弃连播
                        playerViewModel.onPlayerPageInactive()
                    }
                    else -> {}
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // 退出播放器：遥控器返回键走二次确认，屏幕上的返回按钮直接退出
    val exitPlayer: () -> Unit = { navController.popBackStack() }

    // 双击退出：TV 遥控器（Controller onExit）和非 TV（BackHandler）共用同一计时器
    val handleBack =
        rememberDoublePressExit(
            onExit = exitPlayer,
            message = "再按一次退出播放",
        )
    BackHandler { handleBack() }

    VideoPlayerController(
        modifier = Modifier.fillMaxSize(),
        isPgc = uiState.isPgc,
        isLooping = uiState.isLooping,
        videoShotCache = videoShotCache,
        uiState = mergedUiState,
        seekerState = seekerState,
        danmakuHeatmap = danmakuHeatmapState,
        sleepTimer = sleepTimer,
        onSleepTimerChange = { option -> playerViewModel.setSleepTimer(option) },
        aiSummary = aiSummary,
        onAiSummaryRetry = { aiSummaryViewModel.refresh(uiState.aid, uiState.cid, uiState.authorMid) },
        onNavItemFocused = { item ->
            if (item == VideoPlayerMenuNavItem.AiSummary) {
                aiSummaryViewModel.load(aid = uiState.aid, cid = uiState.cid, upMid = uiState.authorMid)
            }
        },
        onPlay = {
            logger.info { "[PLAYBACK] play aid=${uiState.aid}, cid=${uiState.cid}" }
            playerViewModel.togglePlayPause()
        },
        onPause = {
            logger.info { "[PLAYBACK] pause aid=${uiState.aid}, cid=${uiState.cid}" }
            playerViewModel.togglePlayPause()
        },
        onExit = {
            logger.info { "[PLAYBACK] exit aid=${uiState.aid}, cid=${uiState.cid}" }
            handleBack()
        },
        onBackButton = {
            logger.info { "[PLAYBACK] back button aid=${uiState.aid}, cid=${uiState.cid}" }
            exitPlayer()
        },
        onGoTime = { time ->
            logger.info { "[PLAYBACK] seek aid=${uiState.aid}, cid=${uiState.cid}, positionMs=$time" }
            // 弹幕引擎时钟由进度喂入按位置跳变自动对齐，无需在此单独通知弹幕
            playerViewModel.seekToTime(time)
        },
        onBackToStart = { playerViewModel.backToStart() },
        onRetry = { playerViewModel.retryPlayback() },
        onCancelSkipToNextEp = { playerViewModel.cancelPlayNext() },
        onPlayNewVideo = { item: VideoListItem ->
            logger.info { "[PLAYBACK] switch aid=${item.aid}, cid=${item.cid}" }
            playerViewModel.playNewVideo(item)
        },
        onPlayPrevious = { playerViewModel.playPreviousNow() },
        onPlayNext = { playerViewModel.playNextNow() },
        onToggleLoop = {
            logger.info { "[PLAYBACK] loopToggle enabled=${!uiState.isLooping}" }
            playerViewModel.toggleLoop()
        },
        onToggleSubtitle = { subtitleViewModel.toggleSubtitle() },
        onGoToUpPage = {
            logger.info { "[NAV] playerToUp mid=${uiState.authorMid}" }
            navController.navigate(UserSpaceRoute(mid = uiState.authorMid, name = uiState.authorName)) {
                launchSingleTop = true
            }
        },
        onGoToVideoDetail = {
            logger.info { "[NAV] playerToVideoDetail aid=${uiState.aid}" }
            navController.navigateToVideoDetailFromPlayer(uiState.aid)
        },
        onShowInteraction = {
            // 自定义键 / 控制栏按钮都是 toggle：已打开则关闭，未打开则打开
            if (showInteractionDialog) dismissInteraction() else openInteraction()
        },
        onShowComments = {
            // 自定义键 / 控制栏按钮都是 toggle：已打开则关闭，未打开则打开
            if (showCommentsDialog) dismissComments() else openComments()
        },
        onMediaProfileSettingChange = { action -> playerViewModel.updateMediaProfile(action) },
        onAspectRatioChange = { ratio -> playerViewModel.updateVideoAspectRatio(ratio) },
        onPlaySpeedChange = { speed ->
            logger.info { "[PLAYBACK] speedChange aid=${uiState.aid}, speed=$speed" }
            playerViewModel.updatePlaySpeed(speed)
            // 弹幕倍速由 LaunchedEffect(uiState.playSpeed) 统一同步，此处无需直接调用
        },
        // 菜单里选的倍速要记住：下次打开播放器还是它。手势/快捷键的临时切换不记
        onPlaySpeedSelected = { speed -> playerViewModel.selectPlaySpeed(speed) },
        onDanmakuSettingChange = { action -> danmakuViewModel.updateDanmakuState(action) },
        onSubtitleChange = { subtitle -> subtitleViewModel.selectSubtitle(subtitle.id) },
        onSubtitleSettingChange = { action -> subtitleViewModel.updateSubtitleState(action) },
        onRelatedVideoClicked = { video: VideoCardData ->
            logger.info { "[CARD] relatedVideo aid=${video.avid}, cid=${video.cid ?: 0L}, epid=${video.epid}" }
            if (video.isPgc) {
                navController.navigateFromVideoCard(video)
            } else {
                playerViewModel.playNewVideo(
                    VideoListItem(
                        aid = video.avid,
                        cid = video.cid ?: 0,
                        title = video.title,
                        authorMid = video.upMid,
                        authorName = video.upName,
                    ),
                )
            }
        },
        onToggleDanmaku = { danmakuViewModel.toggleDanmaku() },
        onShowShortcutTip = { text -> playerViewModel.showShortcutTip(text) },
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            // 视频画面
            val aspectRatio =
                uiState.aspectRatio.ratio ?: run {
                    if (uiState.videoWidth > 0 && uiState.videoHeight > 0) {
                        uiState.videoWidth.toFloat() / uiState.videoHeight.toFloat()
                    } else {
                        16f / 9f
                    }
                }

            if (videoPlayer != null) {
                BvVideoPlayer(
                    modifier = Modifier.fillMaxHeight().aspectRatio(aspectRatio),
                    videoPlayer = videoPlayer,
                )
            }

            // 弹幕层
            if (danmakuPlayer != null) {
                DanmakuPlayerCompose(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .alpha(if (danmakuEnabled) danmakuState.alpha else 0f)
                            .danmakuMask(
                                frame = currentDanmakuMaskFrame,
                                aspectRatio = aspectRatio,
                            ),
                    danmakuPlayer = danmakuPlayer,
                )
            }
        }
    }

    if (showInteractionDialog) {
        VideoInteractionDialog(
            actionState = sharedState?.takeIf { it.aid == uiState.aid },
            onLike = { playerViewModel.toggleVideoLike() },
            onCoin = { playerViewModel.sendVideoCoin() },
            onFavorite = { playerViewModel.toggleVideoFavorite() },
            onOneClickTriple = { playerViewModel.oneClickTripleAction() },
            authorBlocked = uiState.authorMid.takeIf { it > 0 }?.let { it in blockedMids },
            onToggleBlock = { blockViewModel.toggleBlock(mid = uiState.authorMid, name = uiState.authorName) },
            onDismiss = { dismissInteraction() },
            onShortcutAction = { action ->
                if (action == PlayerCustomShortcutAction.OpenInteraction) {
                    dismissInteraction()
                    true
                } else {
                    false
                }
            },
        )
    }

    if (showCommentsDialog) {
        CommentsDialog(
            aid = uiState.aid,
            mode = CommentDialogMode.Player,
            viewModel = commentViewModel,
            onDismiss = { dismissComments() },
            onShortcutAction = { action ->
                if (action == PlayerCustomShortcutAction.OpenComments) {
                    dismissComments()
                    true
                } else {
                    false
                }
            },
        )
    }
}
