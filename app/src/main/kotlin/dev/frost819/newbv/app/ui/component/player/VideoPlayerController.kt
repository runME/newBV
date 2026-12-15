package dev.frost819.newbv.app.ui.component.player

import android.content.Context
import android.media.AudioManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import dev.frost819.newbv.app.entity.player.DanmakuHeatmap
import dev.frost819.newbv.app.entity.player.VideoAspectRatio
import dev.frost819.newbv.app.entity.player.VideoListItem
import dev.frost819.newbv.app.entity.player.shortcut.PlayerCustomShortcutAction
import dev.frost819.newbv.app.entity.player.shortcut.PlayerCustomShortcutCatalog
import dev.frost819.newbv.app.entity.player.shortcut.PlayerCustomShortcutsStore
import dev.frost819.newbv.app.entity.player.shortcut.findShortcut
import dev.frost819.newbv.app.entity.player.shortcut.pgcUnsupportedShortcutActions
import dev.frost819.newbv.app.ui.action.player.DanmakuSettingAction
import dev.frost819.newbv.app.ui.action.player.MediaProfileSettingAction
import dev.frost819.newbv.app.ui.action.player.SubtitleSettingAction
import dev.frost819.newbv.app.ui.component.player.menu.MenuController
import dev.frost819.newbv.app.ui.state.player.PlayerState
import dev.frost819.newbv.app.ui.state.player.PlayerUiState
import dev.frost819.newbv.app.ui.state.player.SeekerState
import dev.frost819.newbv.app.ui.state.player.SleepTimerState
import dev.frost819.newbv.app.ui.state.player.errorMessage
import dev.frost819.newbv.app.util.SponsorSkipPolicy
import dev.frost819.newbv.app.util.VideoShotImageCache
import dev.frost819.newbv.app.viewmodel.player.AiSummaryUiState
import dev.frost819.newbv.app.viewmodel.player.VideoPlayerMenuNavItem
import dev.frost819.newbv.biliapi.entity.video.Subtitle
import dev.frost819.newbv.bilisubtitle.entity.SubtitleItem
import dev.frost819.newbv.core.focus.PLAY_CONTROL_CONFIRM_KEYS
import dev.frost819.newbv.core.theme.BVTheme
import dev.frost819.newbv.core.theme.ThemeMode
import dev.frost819.newbv.data.datastore.Prefs
import dev.frost819.newbv.data.datastore.SleepTimerOption
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 播放器根控制器。
 *
 * 管理所有覆盖层的可见性和焦点路由，处理 D-pad 按键事件、seek 加速、
 * 自定义快捷键、以及视频列表/菜单/相关信息控制器之间的协调。
 *
 * 布局层次（从底到顶）：
 * 1. content() — 视频画面 + 弹幕层
 * 2. BottomSubtitle — 字幕文本
 * 3. SkipTips — 跳转提示
 * 4. PlayStateTips — 播放状态提示
 * 5. RelatedVideosController — 相关视频
 * 6. ControllerVideoInfo — 信息栏 + 进度条 + 按钮
 * 7. VideoListController — 分集列表
 * 8. MenuController — 设置菜单
 *
 * @param onExit 遥控器返回键回调（由调用方决定是否做二次确认）
 * @param onBackButton 底部返回按钮点击回调：直接退出播放器，供没有系统返回键可用的设备使用
 * @param onRetry 播放出错后的重试回调：错误层的「重试」按钮，以及出错时按下的确认键 / 播放键
 * @param danmakuHeatmap 弹幕热力（高能进度条），以 [State] 透传给进度条叶子节点；null 表示没有数据
 * @param sleepTimer 定时关闭的当前状态：顶部信息栏显示剩余时间，设置菜单里的定时面板标出选中项
 * @param onSleepTimerChange 设置菜单里选择了定时关闭档位
 * @param onPlaySpeedSelected 设置菜单里选定了倍速（与手势/快捷键的临时切换不同，调用方可据此记住档位）
 */
@Composable
@Suppress("LongParameterList", "CyclomaticComplexMethod")
fun VideoPlayerController(
    modifier: Modifier = Modifier,
    isPgc: Boolean,
    isLooping: Boolean,
    videoShotCache: VideoShotImageCache,
    uiState: PlayerUiState,
    seekerState: State<SeekerState>,
    danmakuHeatmap: State<DanmakuHeatmap?>? = null,
    sleepTimer: SleepTimerState = SleepTimerState.Off,
    onSleepTimerChange: (SleepTimerOption) -> Unit = {},
    aiSummary: AiSummaryUiState = AiSummaryUiState(),
    onAiSummaryRetry: () -> Unit = {},
    onAiSummarySeek: ((Long) -> Unit)? = null,
    onNavItemFocused: (VideoPlayerMenuNavItem) -> Unit = {},
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onExit: () -> Unit,
    onBackButton: () -> Unit,
    onRetry: () -> Unit,
    onGoTime: (time: Long) -> Unit,
    onBackToStart: () -> Unit,
    onSkipSponsorSegment: () -> Unit,
    onCancelSkipToNextEp: () -> Unit,
    onPlayNewVideo: (VideoListItem) -> Unit,
    onPlayPrevious: () -> Unit,
    onPlayNext: () -> Unit,
    onToggleLoop: () -> Unit,
    onToggleSubtitle: () -> Unit,
    onGoToUpPage: () -> Unit,
    onGoToVideoDetail: () -> Unit,
    onShowInteraction: () -> Unit,
    onShowComments: () -> Unit,
    onMediaProfileSettingChange: (MediaProfileSettingAction) -> Unit,
    onAspectRatioChange: (VideoAspectRatio) -> Unit,
    onPlaySpeedChange: (Float) -> Unit,
    onPlaySpeedSelected: (Float) -> Unit = onPlaySpeedChange,
    onDanmakuSettingChange: (DanmakuSettingAction) -> Unit,
    onSubtitleChange: (Subtitle) -> Unit,
    onSubtitleSettingChange: (SubtitleSettingAction) -> Unit,
    onRelatedVideoClicked: (dev.frost819.newbv.app.ui.component.videocard.VideoCardData) -> Unit,
    onToggleDanmaku: () -> Unit,
    onShowShortcutTip: (String) -> Unit,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()

    // 自定义快捷键映射只会在设置页修改，进入播放器时解析一次即可。
    // 按住方向键会以几十次/秒的频率触发按键事件，不能每次都做一遍 JSON 反序列化。
    val shortcutsByKey = remember { PlayerCustomShortcutsStore.getByKey() }

    // 覆盖层可见性
    var showListController by remember { mutableStateOf(false) }
    var showMenuController by remember { mutableStateOf(false) }
    var showInfoSeekController by remember { mutableStateOf(false) }
    var showRelatedVideosController by remember { mutableStateOf(false) }
    val showClickableControllers by remember {
        derivedStateOf {
            showListController ||
                showMenuController ||
                showInfoSeekController ||
                showRelatedVideosController
        }
    }

    // Seek 加速状态
    var goTime by remember { mutableLongStateOf(0L) }
    var isSeeking by remember { mutableStateOf(false) }
    var seekChangeCount by remember { mutableLongStateOf(0L) }
    var lastSeekChangeTime by remember { mutableLongStateOf(0L) }
    var seekCountdown: Job? by remember { mutableStateOf(null) }

    // 常显进度条
    var showPersistentSeek by remember { mutableStateOf(Prefs.showPersistentSeek) }

    // 手势状态：亮度/音量都是 0~1 的比例，-1 表示尚未接管（首次以系统值为起点）
    val gestureTipState = rememberGestureTipState()
    var currentBrightness by remember { mutableFloatStateOf(-1f) }
    var currentVolume by remember { mutableFloatStateOf(-1f) }

    // 长按倍速：记录按下前的倍速，抬手后恢复
    var speedBeforeLongPress by remember { mutableFloatStateOf(1f) }
    var isSpeedPressActive by remember { mutableStateOf(false) }

    fun calCoefficient(): Long =
        if (System.currentTimeMillis() - lastSeekChangeTime < 200) {
            seekChangeCount++
            seekChangeCount / 5
        } else {
            seekChangeCount = 0
            0
        }

    fun onTimeForward() {
        isSeeking = true
        val coefficient = calCoefficient()
        val step = 10_000L + coefficient * 5_000L
        goTime = (goTime + step).coerceAtMost(seekerState.value.totalDuration)
        lastSeekChangeTime = System.currentTimeMillis()
    }

    fun onTimeBack() {
        isSeeking = true
        val coefficient = calCoefficient()
        val step = 10_000L + coefficient * 5_000L
        goTime = (goTime - step).coerceAtLeast(0L)
        lastSeekChangeTime = System.currentTimeMillis()
    }

    /** 隐藏信息栏 + 进度条控制器。 */
    fun hideController() {
        showInfoSeekController = false
    }

    // 控制器自动隐藏：可见时 5 秒无交互自动收起，输入入口调用 onInteraction 续期
    val onInteraction =
        rememberControllerAutoHide(
            visible = showInfoSeekController,
            onHide = { hideController() },
        )

    /**
     * 拖动之后只在「用户暂停着」或「已播完」时恢复播放。
     *
     * 缓冲期间状态也不是 Playing，但那时 [onPlay] 是切换键，会把正在起播的视频按停；
     * 切集后的加载期间按左右键，正是这种情形。
     */
    fun resumeAfterSeek() {
        if (uiState.playerState == PlayerState.Paused || uiState.playerState == PlayerState.Ended) onPlay()
    }

    fun startSeekCountdown() {
        seekCountdown?.cancel()
        seekCountdown =
            scope.launch {
                delay(1000)
                onGoTime(goTime)
                resumeAfterSeek()
                isSeeking = false
                hideController()
            }
    }

    fun onDirectionLeft() {
        if (!isSeeking) goTime = seekerState.value.currentTime
        onTimeBack()
        startSeekCountdown()
    }

    fun onDirectionRight() {
        if (!isSeeking) goTime = seekerState.value.currentTime
        onTimeForward()
        startSeekCountdown()
    }

    fun onSeekGoTime() {
        seekCountdown?.cancel()
        onGoTime(goTime)
        resumeAfterSeek()
        isSeeking = false
        hideController()
    }

    fun onSeekToPosition(positionMs: Long) {
        isSeeking = true
        goTime = positionMs.coerceIn(0L, seekerState.value.totalDuration)
        lastSeekChangeTime = System.currentTimeMillis()
        startSeekCountdown()
    }

    fun closeAllControllers() {
        hideController()
        showListController = false
        showMenuController = false
        showRelatedVideosController = false
    }

    /**
     * 显示自定义快捷键触发提示浮层。
     *
     * 复用 [PlayerTip] 组件显示动作名称，定时结束后自动消失。
     * 快捷键提示始终显示，新的提示会覆盖旧提示。
     *
     * 对于开关类/参数类动作，[status] 会追加在动作名称后面（如"字幕：开"）。
     */
    fun showShortcutTip(
        action: PlayerCustomShortcutAction,
        status: String? = null,
    ) {
        val name = PlayerCustomShortcutCatalog.getActionDisplayName(action)
        val tip = if (status != null) "$name：$status" else name
        onShowShortcutTip(tip)
    }

    fun executeCustomShortcut(action: PlayerCustomShortcutAction) {
        // PGC 默认走详情页且无 UP/相关视频，对应的路由类快捷键直接禁用并提示
        if (isPgc && action in pgcUnsupportedShortcutActions) {
            showShortcutTip(action, "番剧不支持")
            return
        }
        var status: String? = null
        when (action) {
            PlayerCustomShortcutAction.OpenSettings -> showMenuController = true
            PlayerCustomShortcutAction.OpenRelatedVideos -> showRelatedVideosController = true
            PlayerCustomShortcutAction.PlayPrevious -> onPlayPrevious()
            PlayerCustomShortcutAction.PlayNext -> onPlayNext()
            PlayerCustomShortcutAction.OpenVideoDetail -> onGoToVideoDetail()
            PlayerCustomShortcutAction.OpenUpPage -> onGoToUpPage()
            PlayerCustomShortcutAction.OpenComments -> onShowComments()
            PlayerCustomShortcutAction.OpenInteraction -> onShowInteraction()
            PlayerCustomShortcutAction.ToggleLoop -> {
                status = if (!isLooping) "开" else "关"
                onToggleLoop()
            }
            PlayerCustomShortcutAction.ToggleDanmaku -> {
                status = if (uiState.danmakuState.enabledTypes.isEmpty()) "开" else "关"
                onToggleDanmaku()
            }
            PlayerCustomShortcutAction.ToggleSubtitle -> {
                status = if (uiState.subtitleId == -1L) "开" else "关"
                onToggleSubtitle()
            }
            PlayerCustomShortcutAction.TogglePersistentBottomProgress -> {
                showPersistentSeek = !showPersistentSeek
                Prefs.showPersistentSeek = showPersistentSeek
                status = if (showPersistentSeek) "开" else "关"
            }

            is PlayerCustomShortcutAction.TogglePlaybackSpeed -> {
                val targetSpeed = if (uiState.playSpeed == action.speed) 1f else action.speed
                status = "${targetSpeed}x"
                onPlaySpeedChange(targetSpeed)
            }

            is PlayerCustomShortcutAction.ToggleDanmakuMask -> {
                val newMaskEnabled = !uiState.danmakuState.maskEnabled
                status = if (newMaskEnabled) "开" else "关"
                onDanmakuSettingChange(
                    DanmakuSettingAction.SetMaskEnabled(newMaskEnabled),
                )
            }
        }
        showShortcutTip(action, status)
    }

    fun handleCustomShortcut(event: KeyEvent): Boolean {
        if (showClickableControllers) return false
        val shortcut =
            findShortcut(
                keyCode = event.nativeKeyEvent.keyCode,
                bindings = shortcutsByKey,
            ) ?: return false
        if (event.type == KeyEventType.KeyUp) return true
        if (event.type != KeyEventType.KeyDown) return false
        if (event.nativeKeyEvent.repeatCount != 0) return true
        executeCustomShortcut(shortcut.action)
        return true
    }

    /**
     * 播放类按键与双击的统一入口：出错时等同于「重试」。
     *
     * 确认键在预览阶段就被 [handleKeyEvent] 消费，错误提示层上聚焦的「重试」按钮收不到它；
     * 而出错后播放器是闲置的，[onPlay] 没有任何反应，遥控器用户就只剩退出重进一条路。
     */
    fun playOrRetry() {
        if (uiState.playerState is PlayerState.Error) onRetry() else onPlay()
    }

    fun handleKeyEvent(event: KeyEvent): Boolean {
        val confirmKeys = PLAY_CONTROL_CONFIRM_KEYS

        // 非 confirm 键的 KeyUp 事件消费掉
        if (event.type == KeyEventType.KeyUp && event.key !in confirmKeys) {
            return true
        }

        // 自定义快捷键
        if (handleCustomShortcut(event)) return true

        // 始终生效的按键（KeyUp 已被顶层过滤，此处均为 KeyDown）
        when (event.key) {
            Key.Back -> {
                if (showClickableControllers) {
                    closeAllControllers()
                    return true
                }
                onExit()
                return true
            }

            Key.Menu, Key(763) -> {
                hideController()
                showMenuController = !showMenuController
                return true
            }

            Key.MediaPlayPause -> {
                playOrRetry()
                return true
            }

            Key.MediaPlay -> {
                if (uiState.playerState != PlayerState.Playing) playOrRetry()
                return true
            }

            Key.MediaPause -> {
                if (uiState.playerState == PlayerState.Playing) onPause()
                return true
            }
        }

        // 覆盖层未打开时的按键（KeyUp 已被顶层过滤，此处均为 KeyDown）
        if (!showClickableControllers) {
            when (event.key) {
                in confirmKeys -> {
                    if (event.type == KeyEventType.KeyDown) {
                        if (event.nativeKeyEvent.isLongPress) {
                            showMenuController = true
                        }
                        return true
                    } else {
                        // 确认键同时是「跳过恰饭」：提示还在时先轮到它（用户正看着不想要的片段），
                        // 其次才是回到开头
                        when {
                            uiState.sponsorSkipPrompt != null -> onSkipSponsorSegment()
                            uiState.showBackToStart -> onBackToStart()
                            else -> playOrRetry()
                        }
                        return true
                    }
                }

                Key.DirectionUp -> {
                    showListController = true
                    return true
                }

                Key.DirectionDown -> {
                    showInfoSeekController = true
                    return true
                }

                Key.DirectionLeft, Key.MediaRewind -> {
                    if (uiState.showSkipToNextEp) {
                        onCancelSkipToNextEp()
                        return true
                    }
                    // 时间轴还没出来（刚切集、首帧未到，进度条是 0/0）：按键消费掉，不弹进度条，
                    // 更不能拿上一集的位置去 seek 新视频
                    if (seekerState.value.totalDuration <= 0L) return true
                    showInfoSeekController = true
                    onDirectionLeft()
                    return true
                }

                Key.DirectionRight, Key.MediaFastForward -> {
                    if (seekerState.value.totalDuration <= 0L) return true
                    showInfoSeekController = true
                    onDirectionRight()
                    return true
                }
            }
        }

        return false
    }

    Box(
        modifier =
            modifier
                .background(Color.Black)
                .focusable()
                .onPreviewKeyEvent { event ->
                    onInteraction()
                    handleKeyEvent(event)
                }.playerGestures(
                    totalDuration = { seekerState.value.totalDuration },
                    callbacks =
                        PlayerGestureCallbacks(
                            onSingleTap = {
                                if (!showClickableControllers) {
                                    if (showInfoSeekController) {
                                        hideController()
                                    } else {
                                        showInfoSeekController = true
                                    }
                                } else {
                                    closeAllControllers()
                                }
                            },
                            onDoubleTap = { playOrRetry() },
                            onSeekDelta = { deltaMs ->
                                if (!isSeeking) goTime = seekerState.value.currentTime
                                goTime = (goTime + deltaMs).coerceIn(0L, seekerState.value.totalDuration)
                                isSeeking = true
                                showInfoSeekController = true
                                // 拖动过程中持续续期，避免慢速拖动时控制器被自动隐藏
                                onInteraction()
                                startSeekCountdown()
                            },
                            onSeekCommit = {
                                // 手指松开即提交，不必再等 1 秒防抖
                                seekCountdown?.cancel()
                                seekCountdown = null
                                onGoTime(goTime)
                                isSeeking = false
                                onInteraction()
                            },
                            onBrightnessChange = { deltaFraction ->
                                if (activity != null) {
                                    currentBrightness = adjustBrightness(activity, deltaFraction, currentBrightness)
                                    gestureTipState.value =
                                        GestureTipState(
                                            isActive = true,
                                            type = GestureTipType.Brightness,
                                            value = currentBrightness,
                                        )
                                }
                            },
                            onVolumeChange = { deltaFraction ->
                                val audioManager =
                                    context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                                if (audioManager != null) {
                                    currentVolume = adjustVolume(audioManager, deltaFraction, currentVolume)
                                    gestureTipState.value =
                                        GestureTipState(
                                            isActive = true,
                                            type = GestureTipType.Volume,
                                            value = currentVolume * 100,
                                        )
                                }
                            },
                            onUserInteraction = onInteraction,
                            onSpeedPressStart = {
                                // 仅正常播放且无覆盖层时启用长按倍速，避免与菜单操作混淆
                                if (!showClickableControllers && uiState.playerState == PlayerState.Playing) {
                                    // 在当前倍速上翻倍，而不是固定切到 2x：平时看 1.5x 的人长按该到 3x
                                    val targetSpeed = longPressSpeed(uiState.playSpeed)
                                    speedBeforeLongPress = uiState.playSpeed
                                    isSpeedPressActive = true
                                    onPlaySpeedChange(targetSpeed)
                                    gestureTipState.value =
                                        GestureTipState(
                                            isActive = true,
                                            type = GestureTipType.Speed,
                                            value = targetSpeed,
                                        )
                                }
                            },
                            onSpeedPressEnd = {
                                if (isSpeedPressActive) {
                                    isSpeedPressActive = false
                                    onPlaySpeedChange(speedBeforeLongPress)
                                    // 倍速已还原，提示立刻收起（不沿用拖动提示的残留时间）
                                    gestureTipState.value = GestureTipState()
                                }
                            },
                        ),
                    gestureTipState = gestureTipState,
                ),
    ) {
        // 播放器画面与覆盖层始终基于黑色背景，固定使用深色主题，
        // 避免浅色应用下默认取色变成深色文字叠在黑底上不可见。
        // surfaceColor = Black：BVTheme 内部的 TvSurface 默认会用 colorScheme.surface
        // （深灰 #222222）铺满整屏，导致 4:3 视频在 16:9 屏上左右留白呈灰色。
        BVTheme(
            themeMode = ThemeMode.Dark,
            density = LocalDensity.current.density,
            surfaceColor = Color.Black,
        ) {
            // 视频画面 + 弹幕层
            content()

            // 调试信息
            // 以下三处都依赖 seekerState（播放中每 100ms 更新一次），各自封装成独立的 composable，
            // 把状态读取与重组限制在叶子节点，避免整个控制层随进度更新重组
            if (Prefs.showPlayerDebugInfo) {
                DebugInfoOverlay(
                    seekerState = seekerState,
                    modifier = Modifier.align(Alignment.TopStart),
                )
            }

            // 常显进度条
            if (showPersistentSeek && !showInfoSeekController) {
                PersistentProgressBar(
                    seekerState = seekerState,
                    heatmap = danmakuHeatmap,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }

            // 字幕
            if (uiState.subtitleId != -1L) {
                PlayerSubtitle(
                    seekerState = seekerState,
                    subtitleData = uiState.subtitleData,
                    fontSize =
                        TextUnit(
                            uiState.subtitleState.fontSize.toFloat(),
                            TextUnitType.Sp,
                        ),
                    opacity = uiState.subtitleState.opacity,
                    padding = Dp(uiState.subtitleState.bottomPadding.toFloat()),
                )
            }

            // 跳转提示
            SkipTips(
                showBackToStart = uiState.showBackToStart,
                showSkipToNextEp = uiState.showSkipToNextEp,
                showPreviewTip = uiState.showPreviewTip,
                sponsorSkipText = uiState.sponsorSkipPrompt?.let(SponsorSkipPolicy::promptText),
                shortcutTipText = uiState.shortcutTipText,
            )

            // 播放状态提示
            PlayStateTips(
                isPlaying = uiState.playerState == PlayerState.Playing,
                isBuffering = uiState.isBuffering,
                errorMessage = uiState.playerState.errorMessage,
                onRetry = onRetry,
            )

            // 手势提示（亮度/音量/倍速反馈）
            GestureTip(
                state = gestureTipState.value,
                modifier = Modifier.align(Alignment.Center),
            )

            // 相关视频
            RelatedVideosController(
                show = showRelatedVideosController,
                relatedVideos = uiState.relatedVideos,
                onVideoClicked = { video ->
                    // 选中即收起浮层；否则切视频后浮层仍停留在屏幕上，
                    // 焦点与旧列表会残留在新视频画面上
                    showRelatedVideosController = false
                    onRelatedVideoClicked(video)
                },
            )

            // 信息栏 + 进度条 + 按钮
            ControllerVideoInfo(
                modifier = Modifier.focusable(),
                show = showInfoSeekController,
                isSeeking = isSeeking,
                goTime = goTime,
                seekerState = seekerState,
                title = uiState.title,
                clock = uiState.clock,
                onlineWatching = uiState.onlineWatching,
                videoShot = uiState.videoShot,
                videoShotCache = videoShotCache,
                isPgc = isPgc,
                danmakuEnabled = uiState.danmakuState.enabledTypes.isNotEmpty(),
                isLooping = isLooping,
                viewPoints = uiState.viewPoints,
                skipRanges = uiState.skipRanges,
                sponsorSegments = uiState.sponsorSegments,
                heatmap = danmakuHeatmap,
                sleepTimer = sleepTimer,
                onDirectionLeft = ::onDirectionLeft,
                onDirectionRight = ::onDirectionRight,
                onSeekGoTime = ::onSeekGoTime,
                onSeekToPosition = ::onSeekToPosition,
                onPlayPause = { onPlay() },
                onDanmakuSwitchChange = { onToggleDanmaku() },
                onShowSettings = { showMenuController = true },
                onShowRelatedVideos = { showRelatedVideosController = true },
                onGoToVideoInfo = onGoToVideoDetail,
                onToggleLoop = { onToggleLoop() },
                onGoToUpPage = onGoToUpPage,
                onShowInteraction = onShowInteraction,
                onShowComments = onShowComments,
                onBackButton = onBackButton,
            )

            // 分集列表
            // 切换视频后保持列表展开，方便连续选集；按返回键收起
            VideoListController(
                show = showListController,
                currentCid = uiState.cid,
                videoList = uiState.videoList,
                onPlayNewVideo = onPlayNewVideo,
            )

            // 设置菜单
            MenuController(
                show = showMenuController,
                uiState = uiState,
                sleepTimer = sleepTimer,
                onSleepTimerChange = onSleepTimerChange,
                aiSummary = aiSummary,
                onAiSummaryRetry = onAiSummaryRetry,
                // 提纲跳转：直接 seek 并收起所有控制层，不用进度条那套 1 秒倒计时
                onAiSummarySeek = { seconds ->
                    onAiSummarySeek?.invoke(seconds) ?: onGoTime(seconds * 1000L)
                    closeAllControllers()
                },
                onNavItemFocused = onNavItemFocused,
                onResolutionChange = { onMediaProfileSettingChange(MediaProfileSettingAction.SetQuality(it)) },
                onCodecChange = { onMediaProfileSettingChange(MediaProfileSettingAction.SetVideoCodec(it)) },
                onAspectRatioChange = onAspectRatioChange,
                onPlaySpeedChange = onPlaySpeedSelected,
                onAudioChange = { onMediaProfileSettingChange(MediaProfileSettingAction.SetAudio(it)) },
                onDanmakuSwitchChange = { types ->
                    // data DanmakuType → danmaku entity DanmakuType
                    val entityTypes =
                        types.mapNotNull {
                            runCatching { dev.frost819.newbv.danmaku.entity.DanmakuType.entries[it.ordinal] }
                                .getOrNull()
                        }
                    onDanmakuSettingChange(DanmakuSettingAction.SetEnabledTypes(entityTypes))
                },
                onDanmakuSizeChange = { onDanmakuSettingChange(DanmakuSettingAction.SetScale(it)) },
                onDanmakuOpacityChange = { onDanmakuSettingChange(DanmakuSettingAction.SetOpacity(it)) },
                onDanmakuSpeedFactorChange = { onDanmakuSettingChange(DanmakuSettingAction.SetSpeedFactor(it)) },
                onDanmakuAreaChange = { onDanmakuSettingChange(DanmakuSettingAction.SetArea(it)) },
                onDanmakuMaskChange = { onDanmakuSettingChange(DanmakuSettingAction.SetMaskEnabled(it)) },
                onDanmakuBlockColorfulEnabledChange = {
                    onDanmakuSettingChange(DanmakuSettingAction.SetBlockColorfulEnabled(it))
                },
                onDanmakuBlockRepeatEnabledChange = {
                    onDanmakuSettingChange(DanmakuSettingAction.SetBlockRepeatEnabled(it))
                },
                onDanmakuBlockByUserFilterEnabledChange = {
                    onDanmakuSettingChange(DanmakuSettingAction.SetBlockByUserFilterEnabled(it))
                },
                onDanmakuAiCloudLevelChange = { onDanmakuSettingChange(DanmakuSettingAction.SetAiCloudLevel(it)) },
                onSubtitleChange = { subtitle -> onSubtitleChange(subtitle) },
                onSubtitleSizeChange = { onSubtitleSettingChange(SubtitleSettingAction.SetFontSize(it)) },
                onSubtitleBackgroundOpacityChange = { onSubtitleSettingChange(SubtitleSettingAction.SetOpacity(it)) },
                onSubtitleBottomPadding = { onSubtitleSettingChange(SubtitleSettingAction.SetBottomPadding(it)) },
            )
        }
    }
}

/**
 * 左上角调试信息浮层。
 *
 * 独立于 [VideoPlayerController] 的重组范围：[seekerState] 播放中每 100ms 更新一次，
 * 在这里读取才能把重组限制在浮层自身。
 *
 * @param seekerState 进度条状态
 * @param modifier 修饰符（对齐方式由调用方的 BoxScope 指定）
 */
@Composable
private fun DebugInfoOverlay(
    seekerState: State<SeekerState>,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .padding(8.dp)
                .clip(MaterialTheme.shapes.medium)
                .background(Color.Black.copy(alpha = 0.5f)),
    ) {
        Text(
            modifier = Modifier.padding(8.dp),
            text = seekerState.value.debugInfo,
            color = Color.White,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/**
 * 底部常驻迷你进度条。
 *
 * 独立于 [VideoPlayerController] 的重组范围，原因同 [DebugInfoOverlay]。
 *
 * @param seekerState 进度条状态
 * @param heatmap 弹幕热力，画在轨道上方；null 表示没有数据
 * @param modifier 修饰符（对齐方式由调用方的 BoxScope 指定）
 */
@Composable
private fun PersistentProgressBar(
    seekerState: State<SeekerState>,
    modifier: Modifier = Modifier,
    heatmap: State<DanmakuHeatmap?>? = null,
) {
    val state = seekerState.value
    VideoProgressSeek(
        modifier = modifier,
        duration = state.totalDuration,
        position = state.currentTime,
        bufferedPercentage = state.bufferedPercentage,
        isPersistentSeek = true,
        heatmap = heatmap?.value,
    )
}

/**
 * 字幕层：按当前播放位置查找并显示字幕。
 *
 * 独立于 [VideoPlayerController] 的重组范围，原因同 [DebugInfoOverlay]。
 *
 * @param seekerState 进度条状态，取其 currentTime 作为字幕查找时间
 * @param subtitleData 字幕数据列表
 * @param fontSize 字幕字号
 * @param opacity 字幕背景透明度
 * @param padding 字幕与屏幕底部的间距
 */
@Composable
private fun PlayerSubtitle(
    seekerState: State<SeekerState>,
    subtitleData: List<SubtitleItem>,
    fontSize: TextUnit,
    opacity: Float,
    padding: Dp,
) {
    BottomSubtitle(
        subtitleData = subtitleData,
        currentTime = seekerState.value.currentTime,
        fontSize = fontSize,
        opacity = opacity,
        padding = padding,
    )
}

/** 长按倍速的上限：再快就看不清了，2x 默认倍速长按也只到 4x。 */
private const val MAX_LONG_PRESS_SPEED = 4f

/**
 * 长按倍速手势的目标倍速：当前倍速翻倍，限制在 [1f, MAX_LONG_PRESS_SPEED]。
 *
 * @param currentSpeed 长按前的倍速
 */
internal fun longPressSpeed(currentSpeed: Float): Float = (currentSpeed * 2f).coerceIn(1f, MAX_LONG_PRESS_SPEED)
