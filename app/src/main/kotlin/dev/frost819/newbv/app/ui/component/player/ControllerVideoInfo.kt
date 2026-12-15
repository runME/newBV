package dev.frost819.newbv.app.ui.component.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import dev.frost819.newbv.R
import dev.frost819.newbv.app.entity.player.DanmakuHeatmap
import dev.frost819.newbv.app.ui.component.player.menu.formatRemaining
import dev.frost819.newbv.app.ui.state.player.SeekerState
import dev.frost819.newbv.app.ui.state.player.SleepTimerState
import dev.frost819.newbv.app.util.VideoShotImageCache
import dev.frost819.newbv.app.util.formatHourMinSec
import dev.frost819.newbv.biliapi.entity.video.VideoShot
import dev.frost819.newbv.biliapi.entity.video.VideoViewPoint
import dev.frost819.newbv.biliapi.entity.video.season.SkipRanges
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorSegment
import dev.frost819.newbv.core.focus.isConfirmOrSpace
import dev.frost819.newbv.core.focus.touchClickable
import dev.frost819.newbv.core.theme.BVTheme
import kotlinx.coroutines.delay

/**
 * 播放器控制器信息层。
 *
 * 包含顶部标题+时钟和底部进度条+操作按钮两部分。
 * 通过 [AnimatedVisibility] 控制进出场动画。
 *
 * @param modifier 修饰符
 * @param show 是否显示
 * @param isSeeking 是否正在 seek
 * @param goTime seek 预览位置（毫秒）
 * @param seekerState 进度条状态。播放中每 100ms 更新一次，因此以 [State] 透传给底部信息栏，
 *   由时间和进度条两个叶子节点读取：在更外层读取 `.value` 会让每次进度更新都重组整个播放器控制层
 * @param title 视频标题
 * @param clock 时钟（hour, minute）
 * @param onlineWatching 同时观看人数文案（空串时不显示）
 * @param videoShot 缩略图数据（为 null 时不显示预览）
 * @param videoShotCache 缩略图缓存
 * @param isPgc 是否来自番剧（为 true 时隐藏详情/UP/相关视频按钮）
 * @param danmakuEnabled 弹幕是否开启
 * @param isLooping 是否循环播放
 * @param viewPoints 视频分段看点（章节），进度条上画刻度、时间旁显示当前章节名
 * @param skipRanges 番剧本集的片头 / 片尾范围，进度条上压暗标出
 * @param sponsorSegments 空降助手给当前分 P 的跳过分段，进度条上绿色标出
 * @param heatmap 弹幕热力，进度条上方画热力带；为 null 时以 [State] 透传也只读一次
 * @param sleepTimer 定时关闭的当前状态，倒计时中在时钟旁显示剩余时间
 * @param onDirectionLeft seek 左移回调
 * @param onDirectionRight seek 右移回调
 * @param onSeekGoTime 确认 seek 回调
 * @param onSeekToPosition 触屏拖拽/点击进度条时 seek 到指定位置（毫秒）
 * @param onPlayPause 播放/暂停回调
 * @param onDanmakuSwitchChange 弹幕开关回调
 * @param onShowSettings 打开设置回调
 * @param onShowRelatedVideos 打开相关视频回调
 * @param onGoToVideoInfo 跳转视频详情回调
 * @param onToggleLoop 切换循环回调
 * @param onGoToUpPage 跳转 UP 主页面回调
 * @param onShowInteraction 打开视频交互弹窗回调
 * @param onShowComments 打开评论弹窗回调
 * @param onBackButton 底部返回按钮点击回调。供没有系统返回键可用的设备（如隐藏了虚拟导航栏的车机）
 *   直接退出播放器，不经过遥控器返回键的二次确认
 */
@Composable
fun ControllerVideoInfo(
    modifier: Modifier = Modifier,
    show: Boolean,
    isSeeking: Boolean,
    goTime: Long,
    seekerState: State<SeekerState>,
    title: String,
    clock: Pair<Int, Int>,
    onlineWatching: String,
    videoShot: VideoShot?,
    videoShotCache: VideoShotImageCache,
    isPgc: Boolean,
    danmakuEnabled: Boolean,
    isLooping: Boolean,
    viewPoints: List<VideoViewPoint> = emptyList(),
    skipRanges: SkipRanges = SkipRanges.EMPTY,
    sponsorSegments: List<SponsorSegment> = emptyList(),
    heatmap: State<DanmakuHeatmap?>? = null,
    sleepTimer: SleepTimerState = SleepTimerState.Off,
    onDirectionLeft: () -> Unit,
    onDirectionRight: () -> Unit,
    onSeekGoTime: () -> Unit,
    onSeekToPosition: (Long) -> Unit,
    onPlayPause: () -> Unit,
    onDanmakuSwitchChange: () -> Unit,
    onShowSettings: () -> Unit,
    onShowRelatedVideos: () -> Unit,
    onGoToVideoInfo: () -> Unit,
    onToggleLoop: () -> Unit,
    onGoToUpPage: () -> Unit,
    onShowInteraction: () -> Unit,
    onShowComments: () -> Unit,
    onBackButton: () -> Unit,
) {
    Box(modifier = modifier.fillMaxSize()) {
        AnimatedVisibility(
            modifier = Modifier.align(Alignment.TopCenter),
            visible = show,
            enter = expandVertically(),
            exit = shrinkVertically(),
            label = "ControllerTopVideoInfo",
        ) {
            ControllerVideoInfoTop(
                modifier = Modifier.align(Alignment.TopCenter),
                title = title,
                clock = clock,
                onlineWatching = onlineWatching,
                sleepTimer = sleepTimer,
            )
        }
        AnimatedVisibility(
            modifier = Modifier.align(Alignment.BottomCenter),
            visible = show,
            enter = expandVertically(),
            exit = shrinkVertically(),
            label = "ControllerBottomVideoInfo",
        ) {
            // 透传 State：在 AnimatedVisibility 的 content 里读 .value 只会让这段内容重组
            ControllerVideoInfoBottom(
                modifier = Modifier.align(Alignment.BottomCenter),
                isSeeking = isSeeking,
                goTime = goTime,
                seekerState = seekerState,
                videoShot = videoShot,
                videoShotCache = videoShotCache,
                isPgc = isPgc,
                danmakuEnabled = danmakuEnabled,
                isLooping = isLooping,
                viewPoints = viewPoints,
                skipRanges = skipRanges,
                sponsorSegments = sponsorSegments,
                heatmap = heatmap,
                onDirectionLeft = onDirectionLeft,
                onDirectionRight = onDirectionRight,
                onSeekGoTime = onSeekGoTime,
                onSeekToPosition = onSeekToPosition,
                onPlayPause = onPlayPause,
                onDanmakuSwitchChange = onDanmakuSwitchChange,
                onShowSettings = onShowSettings,
                onShowRelatedVideos = onShowRelatedVideos,
                onGoToVideoInfo = onGoToVideoInfo,
                onToggleLoop = onToggleLoop,
                onGoToUpPage = onGoToUpPage,
                onShowInteraction = onShowInteraction,
                onShowComments = onShowComments,
                onBackButton = onBackButton,
            )
        }
    }
}

/**
 * 控制器顶部信息（标题 + 同时观看人数 + 时钟）。
 *
 * @param onlineWatching 同时观看人数文案（服务端预格式化，如 "9.4万+"），空串时不显示
 * @param sleepTimer 定时关闭的当前状态：倒计时中在时钟左边显示剩余时间，播完本集时显示「播完本集停」
 */
@Composable
fun ControllerVideoInfoTop(
    modifier: Modifier = Modifier,
    title: String,
    clock: Pair<Int, Int>,
    onlineWatching: String,
    sleepTimer: SleepTimerState = SleepTimerState.Off,
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(
                    MaterialTheme.shapes.large.copy(
                        topStart = CornerSize(0.dp),
                        topEnd = CornerSize(0.dp),
                    ),
                ).background(
                    brush =
                        Brush.verticalGradient(
                            colors =
                                listOf(
                                    Color.Black.copy(alpha = 0.5f),
                                    Color.Black.copy(alpha = 0f),
                                ),
                        ),
                ).padding(horizontal = 32.dp, vertical = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                text = title,
                style =
                    MaterialTheme.typography.headlineSmall.copy(
                        shadow = Shadow(color = Color.Black, blurRadius = 1f),
                    ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            SleepTimerBadge(sleepTimer)
            Clock(hour = clock.first, minute = clock.second)
        }
        if (onlineWatching.isNotEmpty()) {
            // 同时观看人数 meta 行（标题下方小字，参考 Web 端样式）
            Row(
                modifier = Modifier.padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_player_watching),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "${onlineWatching}人正在看",
                    style =
                        MaterialTheme.typography.bodySmall.copy(
                            shadow = Shadow(color = Color.Black, blurRadius = 1f),
                        ),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                )
            }
        }
    }
}

/**
 * 控制器底部信息（缩略图预览 + 时间 + 进度条 + 操作按钮）。
 *
 * @param modifier 修饰符
 * @param isSeeking 是否正在 seek
 * @param goTime seek 预览位置（毫秒）
 * @param seekerState 进度条状态。播放中每 100ms 更新一次，因此以 [State] 传入并只由
 *   [SeekTimeText]、[ControllerSeekBar] 两个叶子节点读取，操作按钮行不随进度更新重组
 * @param videoShot 缩略图数据（为 null 时不显示预览）
 * @param videoShotCache 缩略图缓存
 * @param isPgc 是否来自番剧（为 true 时隐藏详情/UP/相关视频按钮）
 * @param danmakuEnabled 弹幕是否开启
 * @param isLooping 是否循环播放
 * @param viewPoints 视频分段看点（章节）
 * @param skipRanges 番剧本集的片头 / 片尾范围
 * @param sponsorSegments 空降助手给当前分 P 的跳过分段
 * @param heatmap 弹幕热力；只在进度条这个叶子节点读取
 * @param onDirectionLeft seek 左移回调
 * @param onDirectionRight seek 右移回调
 * @param onSeekGoTime 确认 seek 回调
 * @param onSeekToPosition 触屏拖拽/点击进度条时 seek 到指定位置（毫秒）
 * @param onPlayPause 播放/暂停回调
 * @param onDanmakuSwitchChange 弹幕开关回调
 * @param onShowSettings 打开设置回调
 * @param onShowRelatedVideos 打开相关视频回调
 * @param onGoToVideoInfo 跳转视频详情回调
 * @param onToggleLoop 切换循环回调
 * @param onGoToUpPage 跳转 UP 主页面回调
 * @param onShowInteraction 打开视频交互弹窗回调
 * @param onShowComments 打开评论弹窗回调
 * @param onBackButton 返回按钮点击回调
 */
@Composable
fun ControllerVideoInfoBottom(
    modifier: Modifier = Modifier,
    isSeeking: Boolean,
    goTime: Long,
    seekerState: State<SeekerState>,
    videoShot: VideoShot?,
    videoShotCache: VideoShotImageCache,
    isPgc: Boolean,
    danmakuEnabled: Boolean,
    isLooping: Boolean,
    viewPoints: List<VideoViewPoint> = emptyList(),
    skipRanges: SkipRanges = SkipRanges.EMPTY,
    sponsorSegments: List<SponsorSegment> = emptyList(),
    heatmap: State<DanmakuHeatmap?>? = null,
    onDirectionLeft: () -> Unit,
    onDirectionRight: () -> Unit,
    onSeekGoTime: () -> Unit,
    onSeekToPosition: (Long) -> Unit,
    onPlayPause: () -> Unit,
    onDanmakuSwitchChange: () -> Unit,
    onShowSettings: () -> Unit,
    onShowRelatedVideos: () -> Unit,
    onGoToVideoInfo: () -> Unit,
    onToggleLoop: () -> Unit,
    onGoToUpPage: () -> Unit,
    onShowInteraction: () -> Unit,
    onShowComments: () -> Unit,
    onBackButton: () -> Unit,
) {
    val seekFocusRequester = remember { FocusRequester() }
    val buttonsFocusRequester = remember { FocusRequester() }

    // 只订阅总时长：直接读 seekerState.value 会让本层跟着每 100ms 一次的进度更新重组
    val totalDuration by remember { derivedStateOf { seekerState.value.totalDuration } }

    LaunchedEffect(Unit) {
        delay(50)
        runCatching { seekFocusRequester.requestFocus() }
    }

    Column(
        modifier =
            modifier.clip(
                MaterialTheme.shapes.large.copy(
                    bottomStart = CornerSize(0.dp),
                    bottomEnd = CornerSize(0.dp),
                ),
            ),
        verticalArrangement = Arrangement.Bottom,
    ) {
        // Seek 缩略图预览
        if (isSeeking && videoShot != null) {
            VideoShot(
                modifier = Modifier.padding(horizontal = 48.dp),
                videoShot = videoShot,
                imageCache = videoShotCache,
                position = goTime,
                duration = totalDuration,
                coercedOffset = (-24).dp,
            )
        }

        // 时间显示 + 当前章节名（拖动时显示预览位置所在的章节）
        Row(modifier = Modifier.fillMaxWidth()) {
            SeekTimeText(seekerState = seekerState, isSeeking = isSeeking, goTime = goTime)
            ChapterLabel(
                viewPoints = viewPoints,
                seekerState = seekerState,
                isSeeking = isSeeking,
                goTime = goTime,
            )
        }

        // Seek bar（可聚焦，处理方向键 + 触屏拖拽）
        ControllerSeekBar(
            seekerState = seekerState,
            isSeeking = isSeeking,
            goTime = goTime,
            seekFocusRequester = seekFocusRequester,
            buttonsFocusRequester = buttonsFocusRequester,
            viewPoints = viewPoints,
            skipRanges = skipRanges,
            sponsorSegments = sponsorSegments,
            heatmap = heatmap,
            onSeekGoTime = onSeekGoTime,
            onPlayPause = onPlayPause,
            onDirectionLeft = onDirectionLeft,
            onDirectionRight = onDirectionRight,
            onSeekToPosition = onSeekToPosition,
        )

        // 操作按钮行
        val icons =
            buildList {
                add(ControllerIcon(R.drawable.play_pause_24px, "播放/暂停", onPlayPause))
                add(
                    ControllerIcon(
                        if (danmakuEnabled) R.drawable.danmaku_on_24px else R.drawable.danmaku_off_24px,
                        "弹幕开关",
                        onDanmakuSwitchChange,
                    ),
                )
                add(ControllerIcon(R.drawable.settings_24px, "打开设置", onShowSettings))
                if (!isPgc) {
                    add(ControllerIcon(R.drawable.info_24px, "视频信息", onGoToVideoInfo))
                    add(ControllerIcon(R.drawable.contact_page_24px, "up主页", onGoToUpPage))
                    add(ControllerIcon(R.drawable.related_videos_24px, "相关视频", onShowRelatedVideos))
                }
                add(
                    ControllerIcon(
                        if (isLooping) R.drawable.repeat_one_on_24px else R.drawable.repeat_one_24px,
                        "循环播放",
                        onToggleLoop,
                    ),
                )
                add(
                    ControllerIcon(
                        icon = R.drawable.interaction_24px,
                        description = "交互",
                        action = onShowInteraction,
                    ),
                )
                add(
                    ControllerIcon(
                        icon = R.drawable.comment,
                        description = "评论",
                        action = onShowComments,
                    ),
                )
                // 放在最后：不改变既有按钮的位置，遥控器用户的按键习惯不受影响
                add(
                    ControllerIcon(
                        icon = R.drawable.baseline_arrow_back_24,
                        description = "返回",
                        action = onBackButton,
                    ),
                )
            }

        // 非 PGC 共 10 个按钮，窄屏（车机横屏、手机）一行放不下时自动换行，保证每个按钮都可见可点
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .focusRequester(buttonsFocusRequester)
                    .onKeyEvent {
                        if (it.key == Key.DirectionUp) {
                            if (it.type == KeyEventType.KeyUp) return@onKeyEvent true
                            seekFocusRequester.requestFocus()
                            return@onKeyEvent true
                        }
                        false
                    }.padding(horizontal = 24.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            icons.forEach { item ->
                key(item.description) {
                    Surface(
                        modifier =
                            Modifier.touchClickable(
                                onClick = item.action,
                            ),
                        onClick = item.action,
                        shape = ClickableSurfaceDefaults.shape(shape = MaterialTheme.shapes.small),
                    ) {
                        Icon(
                            painter = painterResource(id = item.icon),
                            contentDescription = item.description,
                            modifier = Modifier.padding(5.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 进度时间文本（"当前时间 / 总时长"）。
 *
 * 叶子节点：在这里读取进度状态，重组范围只限本文本。进度每 100ms 更新一次，
 * 但显示精度只到秒，因此经 [derivedStateOf] 过滤，文本每秒才重组一次。
 *
 * @param seekerState 进度条状态
 * @param isSeeking 是否正在 seek（seek 时显示预览位置而非实际播放位置）
 * @param goTime seek 预览位置（毫秒）
 */
@Composable
private fun SeekTimeText(
    seekerState: State<SeekerState>,
    isSeeking: Boolean,
    goTime: Long,
) {
    val timeText =
        remember(isSeeking, goTime) {
            derivedStateOf {
                val state = seekerState.value
                val current = if (isSeeking) goTime else state.currentTime
                "${current.formatHourMinSec()} / ${state.totalDuration.formatHourMinSec()}"
            }
        }
    Text(
        modifier = Modifier.padding(bottom = 2.dp, start = 24.dp),
        text = timeText.value,
        color = MaterialTheme.colorScheme.onSurface,
        style = TextStyle(shadow = Shadow(color = Color.Black, blurRadius = 1f)),
    )
}

/**
 * 当前章节名（紧随时间文本之后）。
 *
 * 叶子节点：按秒级位置找所在分段，进度每 100ms 更新一次但章节名最多每秒重算一次。
 * 视频没有分段看点时什么都不画。
 *
 * @param viewPoints 视频分段看点
 * @param seekerState 进度条状态
 * @param isSeeking 是否正在 seek（拖动时显示预览位置所在的章节）
 * @param goTime seek 预览位置（毫秒）
 */
@Composable
private fun ChapterLabel(
    viewPoints: List<VideoViewPoint>,
    seekerState: State<SeekerState>,
    isSeeking: Boolean,
    goTime: Long,
) {
    if (viewPoints.isEmpty()) return
    val positionMs = if (isSeeking) goTime else seekerState.value.currentTime
    // 以秒为键：同一秒内的进度更新不会重算、也不会重组
    val chapter = remember(viewPoints, positionMs / 1000L) { chapterAt(viewPoints, positionMs) }
    if (chapter.isNullOrEmpty()) return
    Text(
        modifier = Modifier.padding(bottom = 2.dp, start = 12.dp),
        text = chapter,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
        style =
            MaterialTheme.typography.bodyMedium.copy(
                shadow = Shadow(color = Color.Black, blurRadius = 1f),
            ),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** 播放位置所在的章节名；没有分段或不在任何分段内时为 null。 */
internal fun chapterAt(
    viewPoints: List<VideoViewPoint>,
    positionMs: Long,
): String? =
    viewPoints
        .lastOrNull { it.fromMs <= positionMs }
        ?.content
        ?.takeIf { it.isNotBlank() }

/**
 * 底部进度条：可聚焦，处理方向键 seek 与触屏拖拽。
 *
 * 叶子节点：在这里读取进度状态，重组范围只限进度条自身。
 *
 * @param modifier 修饰符
 * @param seekerState 进度条状态
 * @param isSeeking 是否正在 seek
 * @param goTime seek 预览位置（毫秒）
 * @param seekFocusRequester 进度条自身的焦点请求器
 * @param buttonsFocusRequester 下方操作按钮行的焦点请求器（按方向键下时跳转）
 * @param viewPoints 视频分段看点（章节），画成刻度
 * @param skipRanges 番剧本集的片头 / 片尾范围，压暗标出
 * @param sponsorSegments 空降助手分段，绿色标出
 * @param heatmap 弹幕热力，画在轨道上方
 * @param onSeekGoTime 确认 seek 回调
 * @param onPlayPause 播放/暂停回调
 * @param onDirectionLeft seek 左移回调
 * @param onDirectionRight seek 右移回调
 * @param onSeekToPosition 触屏拖拽/点击进度条时 seek 到指定位置（毫秒）
 */
@Composable
private fun ControllerSeekBar(
    modifier: Modifier = Modifier,
    seekerState: State<SeekerState>,
    isSeeking: Boolean,
    goTime: Long,
    seekFocusRequester: FocusRequester,
    buttonsFocusRequester: FocusRequester,
    viewPoints: List<VideoViewPoint>,
    skipRanges: SkipRanges,
    sponsorSegments: List<SponsorSegment>,
    heatmap: State<DanmakuHeatmap?>?,
    onSeekGoTime: () -> Unit,
    onPlayPause: () -> Unit,
    onDirectionLeft: () -> Unit,
    onDirectionRight: () -> Unit,
    onSeekToPosition: (Long) -> Unit,
) {
    var isSeekFocused by remember { mutableStateOf(false) }
    val totalDuration = seekerState.value.totalDuration
    Row(
        modifier =
            modifier
                .padding(horizontal = 24.dp)
                .border(
                    width = 1.dp,
                    color =
                        MaterialTheme.colorScheme.border.copy(
                            alpha = if (isSeekFocused) 1f else 0f,
                        ),
                    shape =
                        androidx.compose.foundation.shape
                            .RoundedCornerShape(8.dp),
                ).focusable()
                .focusRequester(seekFocusRequester)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val firstDown =
                            awaitFirstDown(
                                requireUnconsumed = false,
                                pass = PointerEventPass.Initial,
                            )
                        firstDown.consume()

                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull() ?: break
                            val w = this.size.width.toFloat()
                            // 手势回调里现读总时长：playerInput 不随状态重组，不能用 key 重启的方式刷新
                            val duration = seekerState.value.totalDuration

                            if (!change.pressed) {
                                // 手指抬起：seek 到最终位置
                                if (w > 0 && duration > 0) {
                                    val ratio = (change.position.x / w).coerceIn(0f, 1f)
                                    val targetTime = (ratio * duration).toLong()
                                    onSeekToPosition(targetTime)
                                }
                                change.consume()
                                break
                            }

                            if (change.positionChanged()) {
                                // 拖拽中：持续 seek 到触摸位置
                                if (w > 0 && duration > 0) {
                                    val ratio = (change.position.x / w).coerceIn(0f, 1f)
                                    val targetTime = (ratio * duration).toLong()
                                    onSeekToPosition(targetTime)
                                }
                                change.consume()
                            }
                        }
                    }
                }.onKeyEvent {
                    when {
                        it.isConfirmOrSpace() -> {
                            if (it.type == KeyEventType.KeyUp) return@onKeyEvent true
                            if (isSeeking) onSeekGoTime() else onPlayPause()
                            true
                        }

                        it.key == Key.DirectionLeft || it.key == Key.MediaRewind -> {
                            if (it.type == KeyEventType.KeyUp) return@onKeyEvent true
                            onDirectionLeft()
                            true
                        }

                        it.key == Key.DirectionRight || it.key == Key.MediaFastForward -> {
                            if (it.type == KeyEventType.KeyUp) return@onKeyEvent true
                            onDirectionRight()
                            true
                        }

                        it.key == Key.DirectionDown -> {
                            if (it.type == KeyEventType.KeyUp) return@onKeyEvent true
                            buttonsFocusRequester.requestFocus()
                            true
                        }

                        else -> false
                    }
                }.onFocusChanged { isSeekFocused = it.isFocused },
    ) {
        VideoProgressSeek(
            modifier = Modifier.focusable().fillMaxWidth(),
            duration = totalDuration,
            position = if (isSeeking) goTime else seekerState.value.currentTime,
            bufferedPercentage = seekerState.value.bufferedPercentage,
            isPersistentSeek = false,
            segments = viewPoints,
            skipRanges = skipRanges,
            sponsorSegments = sponsorSegments,
            heatmap = heatmap?.value,
        )
    }
}

/**
 * 时钟左边的定时关闭标记：倒计时中显示剩余时间，播完本集时显示一句话，关闭时什么都不画。
 *
 * @param sleepTimer 定时关闭的当前状态
 */
@Composable
private fun SleepTimerBadge(sleepTimer: SleepTimerState) {
    val text =
        when (sleepTimer) {
            SleepTimerState.Off -> return
            is SleepTimerState.Countdown -> "定时 ${formatRemaining(sleepTimer.remainingMs)}"
            SleepTimerState.EndOfEpisode -> "播完本集停"
        }
    Text(
        modifier = Modifier.padding(end = 16.dp),
        text = text,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
        style =
            MaterialTheme.typography.titleMedium.copy(
                shadow = Shadow(color = Color.Black, blurRadius = 1f),
            ),
    )
}

/**
 * 操作按钮数据三元组。
 */
private data class ControllerIcon(
    val icon: Int,
    val description: String,
    val action: () -> Unit,
)

/**
 * 时钟组件。
 */
@Composable
private fun Clock(
    modifier: Modifier = Modifier,
    hour: Int,
    minute: Int,
) {
    Text(
        modifier = modifier,
        color = MaterialTheme.colorScheme.onSurface,
        fontWeight = FontWeight.Bold,
        style = TextStyle(shadow = Shadow(color = Color.Black, blurRadius = 1f)),
        text =
            buildAnnotatedString {
                withStyle(SpanStyle(fontSize = 32.sp)) {
                    append("$hour".padStart(2, '0'))
                    append(":")
                    append("$minute".padStart(2, '0'))
                }
            },
    )
}

// region Previews

@Preview(showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun ControllerVideoInfoPreview() {
    BVTheme {
        ControllerVideoInfo(
            show = true,
            isSeeking = false,
            goTime = 0L,
            seekerState =
                mutableStateOf(
                    SeekerState(
                        totalDuration = 600_000L,
                        currentTime = 120_000L,
                        bufferedPercentage = 50,
                    ),
                ),
            title = "示例视频标题",
            clock = Pair(14, 30),
            onlineWatching = "9.4万+",
            videoShot = null,
            videoShotCache = VideoShotImageCache(),
            isPgc = false,
            danmakuEnabled = true,
            isLooping = false,
            onDirectionLeft = {},
            onDirectionRight = {},
            onSeekGoTime = {},
            onSeekToPosition = {},
            onPlayPause = {},
            onDanmakuSwitchChange = {},
            onShowSettings = {},
            onShowRelatedVideos = {},
            onGoToVideoInfo = {},
            onToggleLoop = {},
            onGoToUpPage = {},
            onShowInteraction = {},
            onShowComments = {},
            onBackButton = {},
        )
    }
}

// endregion
