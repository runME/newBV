package dev.frost819.newbv.app.viewmodel.player

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.frost819.newbv.app.data.VideoInfoRepository
import dev.frost819.newbv.app.entity.player.VideoAspectRatio
import dev.frost819.newbv.app.entity.player.VideoListItem
import dev.frost819.newbv.app.network.cast.CastCommand
import dev.frost819.newbv.app.network.cast.CastCommandBus
import dev.frost819.newbv.app.network.cast.CastPlayState
import dev.frost819.newbv.app.network.cast.CastReport
import dev.frost819.newbv.app.ui.action.player.MediaProfileSettingAction
import dev.frost819.newbv.app.ui.component.settings.displayName
import dev.frost819.newbv.app.ui.component.settings.qualityDisplayName
import dev.frost819.newbv.app.ui.state.player.MediaProfileState
import dev.frost819.newbv.app.ui.state.player.PlayerState
import dev.frost819.newbv.app.ui.state.player.PlayerUiEffect
import dev.frost819.newbv.app.ui.state.player.PlayerUiState
import dev.frost819.newbv.app.ui.state.player.SeekerState
import dev.frost819.newbv.app.ui.state.player.SleepTimerState
import dev.frost819.newbv.app.util.PlaybackCandidate
import dev.frost819.newbv.app.util.PlayerConstants
import dev.frost819.newbv.app.util.SkipRangesPolicy
import dev.frost819.newbv.app.util.SkipSegment
import dev.frost819.newbv.app.util.SponsorSkipPolicy
import dev.frost819.newbv.app.util.VideoCapabilityProvider
import dev.frost819.newbv.app.util.VideoDecodeProfile
import dev.frost819.newbv.app.util.collectCodecs
import dev.frost819.newbv.app.util.defaultFavoriteFolder
import dev.frost819.newbv.app.util.findTrack
import dev.frost819.newbv.app.util.orderQualities
import dev.frost819.newbv.app.util.pickDecodableProfile
import dev.frost819.newbv.app.util.resolveVideoEnhanceOptions
import dev.frost819.newbv.app.util.shouldPreferRemaster
import dev.frost819.newbv.app.util.toPlaybackLoadErrorMessage
import dev.frost819.newbv.app.util.trackMatchesCodec
import dev.frost819.newbv.app.util.videoEnhanceToast
import dev.frost819.newbv.app.viewmodel.common.SingleFlightGuard
import dev.frost819.newbv.app.viewmodel.common.launchSingleFlight
import dev.frost819.newbv.biliapi.entity.ApiType
import dev.frost819.newbv.biliapi.entity.DashVideo
import dev.frost819.newbv.biliapi.entity.PlayData
import dev.frost819.newbv.biliapi.entity.PlayUrlFlags
import dev.frost819.newbv.biliapi.entity.video.HeartbeatVideoType
import dev.frost819.newbv.biliapi.entity.video.VideoDetail
import dev.frost819.newbv.biliapi.entity.video.VideoPage
import dev.frost819.newbv.biliapi.entity.video.season.SkipRanges
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorCategory
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorSegment
import dev.frost819.newbv.biliapi.repositories.AuthRepository
import dev.frost819.newbv.biliapi.repositories.CoinRepository
import dev.frost819.newbv.biliapi.repositories.FavoriteRepository
import dev.frost819.newbv.biliapi.repositories.LikeRepository
import dev.frost819.newbv.biliapi.repositories.OneClickTripleActionRepository
import dev.frost819.newbv.biliapi.repositories.VideoPlayRepository
import dev.frost819.newbv.biliapi.util.toBv
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.core.util.onFailureExceptCancellation
import dev.frost819.newbv.data.datastore.Audio
import dev.frost819.newbv.data.datastore.PlaySpeed
import dev.frost819.newbv.data.datastore.Prefs
import dev.frost819.newbv.data.datastore.Resolution
import dev.frost819.newbv.data.datastore.SleepTimerOption
import dev.frost819.newbv.data.datastore.SponsorBlockMode
import dev.frost819.newbv.data.datastore.VideoCodec
import dev.frost819.newbv.player.AbstractVideoPlayer
import dev.frost819.newbv.player.CdnSelector
import dev.frost819.newbv.player.VideoEnhanceOptions
import dev.frost819.newbv.player.VideoEnhanceState
import dev.frost819.newbv.player.VideoPlayerListener
import dev.frost819.newbv.player.VideoPlayerOptions
import dev.frost819.newbv.player.impl.exo.ExoPlayerFactory
import dev.frost819.newbv.player.impl.exo.MediaRequestHeaders
import dev.frost819.newbv.player.isNetworkError
import dev.frost819.newbv.player.toPlaybackErrorMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.Calendar
import javax.inject.Inject
import dev.frost819.newbv.data.datastore.ApiType as DataApiType

private const val PLAYER_ACTION_TIMEOUT_MS = 10_000L

/** 详情页刚加载过的视频，进播放器时在这个时限内直接复用详情，不再请求。 */
private const val DETAIL_REUSE_MS = 2 * 60_000L

/** 历史进度晚于首帧到达时，观众已经看了超过这么久就不再跳回续播点。 */
private const val LATE_RESUME_MAX_PLAYED_MS = 5_000L

/** 同时观看人数刷新间隔（cid 就绪后周期轮询）。 */
private const val ONLINE_WATCH_REFRESH_MS = 60_000L

/** 播放报错后换线的提示。 */
private const val CDN_ERROR_SWITCH_TOAST = "当前播放线路异常，已切换到备用线路"

/** 播放中因持续或反复缓冲而换线的提示。 */
private const val CDN_BUFFERING_SWITCH_TOAST = "当前线路缓冲缓慢，已切换到备用线路"

/** 定时关闭剩余时间的发布间隔（毫秒）。 */
private const val SLEEP_TIMER_TICK_MS = 1_000L

/** 定时关闭到点时正在播放的提示。 */
private const val SLEEP_TIMER_EXPIRED_TOAST = "定时关闭时间到，已暂停播放"

/** 定时关闭到点时用户已经暂停了的提示。 */
private const val SLEEP_TIMER_EXPIRED_WHILE_PAUSED_TOAST = "定时关闭时间到"

/** 「播完本集就停」生效时的提示。 */
private const val SLEEP_TIMER_EPISODE_END_TOAST = "定时关闭：本集播放结束，不再连播"

/** 位置往回跳超过这么多（毫秒）才算「从头再播一遍」，见 [PlayerViewModel.sponsorLastPositionMs]。 */
private const val SPONSOR_REWIND_MS = 5_000L

/**
 * 音频解码失败时的回退顺序。
 *
 * 只回退 AAC 三档：Dolby Atmos / Hi-Res 的高码率压缩帧才是设备解码器输入缓冲
 * 溢出的来源（实测 32KB），换画质或视频编码都无效。
 */
private val AUDIO_FALLBACK_ORDER = listOf(Audio.A192K, Audio.A132K, Audio.A64K)

/**
 * 播放器主 ViewModel。
 *
 * 管理视频播放器生命周期、URL 解析与播放、进度同步、心跳上报、
 * 播放结束动作、上下集切换。
 *
 * 不管理弹幕播放器（由 [DanmakuViewModel] 管理）和字幕（由 [SubtitleViewModel] 管理），
 * 但会通过 UI 层协调与它们同步。
 *
 * @param videoPlayRepository 播放数据仓库（URL、弹幕、字幕、蒙版、心跳、缩略图）
 * @param videoInfoRepository 视频信息共享仓库（分集列表、详情、片头片尾范围、空降助手分段）
 * @param authRepository 鉴权仓库（会话凭证）
 * @param likeRepository 视频点赞仓库
 * @param coinRepository 视频投币仓库
 * @param favoriteRepository 视频收藏仓库
 * @param oneClickTripleActionRepository 一键三连仓库
 * @param exoPlayerFactory ExoPlayer 工厂
 * @param videoCapabilityProvider 设备视频解码能力查询器（选流时过滤超能力组合）
 * @param cdnSelector CDN 测速选择器（开启自动选源时用于排序候选地址）
 */
@HiltViewModel
class PlayerViewModel
    @Inject
    constructor(
        private val videoPlayRepository: VideoPlayRepository,
        private val videoInfoRepository: VideoInfoRepository,
        private val authRepository: AuthRepository,
        private val exoPlayerFactory: ExoPlayerFactory,
        private val videoCapabilityProvider: VideoCapabilityProvider,
        private val likeRepository: LikeRepository,
        private val coinRepository: CoinRepository,
        private val favoriteRepository: FavoriteRepository,
        private val oneClickTripleActionRepository: OneClickTripleActionRepository,
        private val cdnSelector: CdnSelector,
        private val castCommandBus: CastCommandBus,
    ) : ViewModel() {
        private val logger = Loggers.get("PlayerViewModel")

        /** 写操作的单飞守卫：同一个操作还在进行时忽略新的点击（连按、长按重复触发）。 */
        private val actionGuard = SingleFlightGuard()

        /** 受单飞保护的操作。 */
        private enum class Action {
            SendCoin,
            Like,
            Favorite,
            Triple,
        }

        /** 视频播放器实例，供 Compose `AndroidView` 绑定。 */
        var videoPlayer: AbstractVideoPlayer? by mutableStateOf(null)
            private set

        /**
         * 本播放会话是否已完成首次加载（视频详情、弹幕、播放地址）。
         *
         * 播放页被详情/UP 主空间覆盖后再返回时，页面会重新组合，但 ViewModel 与播放器仍然存活，
         * 据此跳过重复加载，避免从头播放。
         */
        var isSessionStarted: Boolean = false
            private set

        /** 标记播放会话已完成首次加载，见 [isSessionStarted]。 */
        fun markSessionStarted() {
            isSessionStarted = true
        }

        private var playData: PlayData? = null

        /** 本次播放已尝试过的「画质|编码」组合，用于解码回退去重与终止。 */
        private val attemptedDecodeProfiles = mutableSetOf<String>()

        /** 本次播放已尝试过的音轨，用于音频解码回退去重与终止。 */
        private val attemptedAudioFallbacks = mutableSetOf<Audio>()

        /**
         * 进行中的解码 / 音轨回退（[handleDecodeUnsupported]、[handleAudioUnsupported]）。
         *
         * 回退要先解析新地址，开着自动选源时还会测速挂起；这段时间里用户切了集的话，它回来就会拿
         * 旧视频的地址重播。换片、重试、手动换档时在 [resetFallbackState] 里取消。
         */
        private var fallbackJob: Job? = null

        /** 当前视频轨道按推荐顺序排列的 CDN 候选（开启自动选源时按测速排序）。 */
        private var videoCdnCandidates: List<String> = emptyList()

        /** 当前音频轨道按推荐顺序排列的 CDN 候选。 */
        private var audioCdnCandidates: List<String> = emptyList()

        /** 当前视频轨道的画质增强配置；null 表示不做增强。换 CDN 时沿用。 */
        private var currentVideoEnhance: VideoEnhanceOptions? = null

        /** 运行时 CDN 回退已尝试到的候选下标。 */
        private var cdnFallbackIndex = 0

        /**
         * 用户是否要求播放（ExoPlayer 的 playWhenReady 语义）。
         *
         * 不能用 `isPlaying` 代替：重新缓冲时它恒为 false，会被当成「已暂停」，
         * 于是缓冲期间按暂停没有效果，换线重播还会把用户暂停的视频拉起来。
         */
        private var playbackWanted = false

        /**
         * 播放器当前装载的视频（aid 与 cid）。
         *
         * 播放器的位置只对它有意义。切换视频后、新地址解析出来之前，播放器里还是上一个视频，
         * 这时上报进度会把旧视频的位置记到新视频名下：上一个视频刚好播完的话，位置不小于总时长，
         * 新视频没播过就被记成「已看完」。进度上报（见 [syncProgress]）都先核对它。
         */
        private var loadedVideo: Pair<Long, Long>? = null

        /** 当前媒体源是否已经出过画面。起播阶段的缓冲不算线路问题，见 [evaluateBuffering]。 */
        private var playbackStarted = false

        /** 进行中的换画质 / 换编码 / 换音轨解析，以及它的代次，见 [updateMediaProfile]。 */
        private var profileJob: Job? = null
        private var profileGeneration = 0

        /** 倒计时期间为下一集预取的播放数据，见 [prefetchNextPlayData]。 */
        private var prefetchedPlayData: PrefetchedPlayData? = null

        /** 出错的瞬间用户是否要播放，见 [failPlayback]。 */
        private var playbackWantedBeforeFailure = false

        /** 本次换源（新视频 / 换画质）以来，因为缓冲主动换线的次数。 */
        private var bufferingSwitchCount = 0

        /** 「单次缓冲持续过久」的计时任务。 */
        private var bufferingSwitchJob: Job? = null

        /** 用户刚拖动过进度：紧接着的那次缓冲是拖动造成的。 */
        private var seekRebufferExpected = false
        private var seekRebufferGraceJob: Job? = null

        /** 已经加载过缩略图与分 P 的视频（aid 与 cid），见 [loadAuxiliaryResourcesOnce]。 */
        private var auxiliaryLoadedFor: Pair<Long, Long>? = null

        /** 「反复缓冲」滑动窗口内的标记，每个标记在 [PlayerConstants.REBUFFER_WINDOW_MS] 后过期。 */
        private val recentRebuffers = mutableListOf<Any>()

        /**
         * 取流、地址解析与进度上报所在的调度器。
         *
         * 默认是 [Dispatchers.IO]：解析可能要等 CDN 测速，不该占着主线程。写成属性是为了让测试换成
         * 测试调度器——真实 IO 线程不受测试调度器控制，用例只能轮询等它，时好时坏（AGENTS.md §11.5.18）。
         */
        internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

        private val detachedWorkScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private val _uiState = MutableStateFlow(PlayerUiState())
        val uiState = _uiState.asStateFlow()

        private val _seekerState = MutableStateFlow(SeekerState())
        val seekerState = _seekerState.asStateFlow()

        /** 当前视频共享状态（交互 + 历史）。 */
        val videoSharedState = videoInfoRepository.videoSharedState

        private val _uiEffect = MutableSharedFlow<PlayerUiEffect>()
        val uiEffect = _uiEffect.asSharedFlow()

        /**
         * 切换视频时发出的事件流。
         *
         * UI 层（[VideoPlayerScreen]）收集此流，在切换视频时协调
         * [DanmakuViewModel] 和 [SubtitleViewModel] 的重载。
         */
        private val _videoSwitchEvent = MutableSharedFlow<VideoSwitchEvent>(extraBufferCapacity = 1)
        val videoSwitchEvent = _videoSwitchEvent.asSharedFlow()

        private var seekerUpdateJob: Job? = null
        private var debugInfoUpdateJob: Job? = null
        private var clockUpdateJob: Job? = null
        private var heartbeatJob: Job? = null
        private var loadVideoJob: Job? = null
        private var backToStartCountdownJob: Job? = null
        private var playNextCountdownJob: Job? = null
        private var shortcutTipJob: Job? = null
        private var previewTipCountdownJob: Job? = null
        private var onlineWatchJob: Job? = null

        /** 当前这一轮详情加载，见 [startVideoDetailLoad]；新一轮开始时取消上一轮。 */
        private var detailJob: Deferred<Result<Unit>>? = null

        /** 整季分集的加载任务与它在取的分集 ID，见 [loadPgcEpisodes]；切换视频时取消上一轮。 */
        private var pgcEpisodesJob: Job? = null
        private var pgcEpisodesEpid: Int? = null

        /** 片头 / 片尾范围的加载任务与它在取的 (分集 ID, season ID)，见 [loadSkipRanges]。 */
        private var skipRangesJob: Job? = null
        private var skipRangesKey: Pair<Int, Int>? = null

        /**
         * 「已跳过」标记所属的分集 (分集 ID, season ID)。
         *
         * 标记按集算：同一集内范围重取不重置（用户拖回片头后不能又跳一次），换集才重置。
         */
        private var skipFlagsFor: Pair<Int, Int>? = null

        /** 本集片头已经自动跳过，或用户自己拖回去过；见 [evaluateSkipRanges]。 */
        private var introSkipDone = false

        /** 本集片尾已经自动跳过，或用户自己拖回去过。 */
        private var outroSkipDone = false

        /** 空降助手分段的加载任务与它在取的 (视频 AV 号, 分 P CID)，见 [loadSponsorSegments]。 */
        private var sponsorSegmentsJob: Job? = null
        private var sponsorSegmentsKey: Pair<Long, Long>? = null

        /**
         * 已经跳过、或用户自己拖进去过的空降助手分段 ID，归属当前这一集（[sponsorSegmentsKey]）。
         *
         * 同一集内重取分段不清空（拖回去看恰饭是明确的意图，不能再跳一次），换视频才清。
         */
        private val sponsorSegmentsDone = mutableSetOf<String>()

        /**
         * 最近一次自动跳过（片头 / 片尾 / 空降助手）落到的位置（毫秒）。
         *
         * seek 之后播放器可能还报一两拍旧位置：这时旧位置落在另一段里，再跳一次就退回到刚跳过的地方里面
         * （片头已经记成跳过，剩下的部分再也跳不掉）。之后的自动跳过只能落到它后面；用户自己 seek、
         * 换视频时清零，见 [seekToTime]、[playNewVideo]。
         */
        private var autoSkipTargetMs = 0L

        /**
         * 上一次判定空降助手时的播放位置（毫秒），-1 表示下一次判定不比较。
         *
         * 位置往回跳了一大截说明是「从头再播一遍」（循环播放、播完重播）：上一遍跳过的分段这一遍照常跳。
         * 用户自己拖动走 [seekToTime]，那里已经把落点的分段记下、并把它置回 -1，不会被当成重播。
         */
        private var sponsorLastPositionMs = -1L

        /** 定时关闭的倒计时任务（含每秒发布剩余时间），见 [setSleepTimer]。 */
        private var sleepTimerJob: Job? = null

        /** 「播完当前这一集就停」：下一次播放结束不再连播、不循环，见 [onPlaybackEnded]。 */
        private var stopAfterCurrentEpisode = false

        /** 定时关闭的当前状态，界面据此显示剩余时间。 */
        private val _sleepTimer = MutableStateFlow<SleepTimerState>(SleepTimerState.Off)
        val sleepTimer: StateFlow<SleepTimerState> = _sleepTimer.asStateFlow()

        /** 投屏桥接是否已启动（[init] 只能挂一次收集，重复调用直接跳过）。 */
        private var castBridgeStarted = false

        /** 上一次报给手机的整秒位置：进度轮询 100ms 一次，秒数没变就不重复报。 */
        private var lastCastPositionSec = -1L

        /** 当前时刻（毫秒），定时关闭按它算剩余时间；测试里换成虚拟时钟。 */
        internal var now: () -> Long = System::currentTimeMillis

        /**
         * 切换视频事件。
         *
         * @param aid 新视频 AV 号
         * @param cid 新视频 CID
         */
        data class VideoSwitchEvent(
            val aid: Long,
            val cid: Long,
        )

        private val videoPlayerListener =
            object : VideoPlayerListener {
                override fun onError(error: Exception) {
                    logger.info { "onError: $error" }
                    // 仅网络与源数据类错误换 CDN 有意义：解码 / 音频管线错误换源地址不会改善，
                    // 直接进入错误态（音频回退由 onAudioDecodeUnsupported 单独处理）
                    if (error.isNetworkError() && tryNextCdnFallback()) return
                    // 其余错误进入错误态
                    failPlayback(error.toPlaybackErrorMessage())
                }

                override fun onVideoDecodeUnsupported() {
                    logger.info {
                        "onVideoDecodeUnsupported: qn=${_uiState.value.mediaProfileState.qualityId}, " +
                            "codec=${_uiState.value.mediaProfileState.videoCodec}"
                    }
                    // 同一视频可能连报几次（多段流每段都解不了），只跟最新这一次
                    fallbackJob?.cancel()
                    fallbackJob = viewModelScope.launch { handleDecodeUnsupported() }
                }

                override fun onAudioDecodeUnsupported() {
                    logger.info {
                        "onAudioDecodeUnsupported: audio=${_uiState.value.mediaProfileState.audio}, " +
                            "codec=${_uiState.value.mediaProfileState.videoCodec}"
                    }
                    fallbackJob?.cancel()
                    fallbackJob = viewModelScope.launch { handleAudioUnsupported() }
                }

                override fun onVideoEnhanceStateChanged(state: VideoEnhanceState) {
                    logger.info { "onVideoEnhanceStateChanged: $state" }
                    _uiState.update { it.copy(videoEnhanceState = state) }
                    // 播放器自己放弃或降级时画面会突然变了样，提示一句；正常开关与「用不上」不打扰
                    val message = videoEnhanceToast(state) ?: return
                    viewModelScope.launch { _uiEffect.emit(PlayerUiEffect.ShowToast(message)) }
                }

                override fun onReady() {
                    logger.info { "onReady" }
                    _uiState.update {
                        when {
                            playbackWanted -> it.copy(playerState = PlayerState.Ready)
                            // 用户在缓冲期间按了暂停：数据就绪后播放器不会起播、也没有 onPlay 回调，
                            // 转圈要在这里收起，状态保持暂停
                            it.playerState == PlayerState.Paused -> it.copy(isBuffering = false)
                            else -> it
                        }
                    }
                    updatePlaySpeed(forceUpdate = true)
                    startSeekerUpdater()
                    startDebugInfoUpdater()
                }

                override fun onPlay() {
                    logger.info { "onPlay" }
                    playbackWanted = true
                    playbackStarted = true
                    loadAuxiliaryResourcesOnce()
                    cancelBufferingSwitch()
                    _uiState.update { it.copy(playerState = PlayerState.Playing, isBuffering = false) }
                    if (_uiState.value.lastPlayed > 0) {
                        seekToLastPlayed()
                        _uiState.update { it.copy(lastPlayed = 0) }
                    }
                }

                override fun onPause() {
                    logger.info { "onPause" }
                    // 出错后 ExoPlayer 会紧跟着回调 isPlaying=false，不能把错误态覆盖成暂停态
                    if (_uiState.value.playerState is PlayerState.Error) return
                    // 重新缓冲、换源重播时 isPlaying 也会变 false，但用户并没有暂停：
                    // 只有用户主动暂停（[playbackWanted] 为 false）才进入暂停态，否则缓冲结束会接着播
                    if (playbackWanted) return
                    _uiState.update { it.copy(playerState = PlayerState.Paused) }
                }

                override fun onBuffering() {
                    logger.info { "onBuffering" }
                    _uiState.update { it.copy(isBuffering = true) }
                    if (playbackWanted && playbackStarted) evaluateBuffering()
                }

                override fun onEnd() {
                    logger.info { "onEnd" }
                    playbackWanted = false
                    cancelBufferingSwitch()
                    stopSeekerUpdater()
                    stopDebugInfoUpdater()
                    _uiState.update { it.copy(playerState = PlayerState.Ended) }
                    viewModelScope.launch { _uiEffect.emit(PlayerUiEffect.PlayEnded) }
                }

                override fun onSeekBack(seekBackIncrementMs: Long) {}

                override fun onSeekForward(seekForwardIncrementMs: Long) {}
            }

        /**
         * 初始化播放器状态。
         *
         * @param aid 视频 AV 号
         * @param cid 视频 CID
         * @param epid 番剧分集 ID（UGC 为 null）
         * @param title 视频标题
         * @param lastPlayed 上次播放位置（秒）
         * @param fromSeason 是否为番剧播放
         * @param subType 番剧子类型
         * @param seasonId 番剧 season ID
         * @param authorMid UP 主 mid
         * @param authorName UP 主名称
         */
        fun init(
            aid: Long,
            cid: Long,
            epid: Int?,
            title: String,
            lastPlayed: Int,
            fromSeason: Boolean,
            subType: Int,
            seasonId: Int,
            authorMid: Long = 0,
            authorName: String,
        ) {
            _uiState.update {
                it.copy(
                    aid = aid,
                    cid = cid,
                    epid = epid.takeIf { it != null && it != 0 },
                    seasonId = seasonId,
                    title = title,
                    lastPlayed = lastPlayed,
                    fromSeason = fromSeason,
                    subType = subType,
                    authorMid = authorMid,
                    authorName = authorName,
                    // 按用户偏好重置媒体格式，避免沿用上一个视频的画质/编码
                    mediaProfileState =
                        MediaProfileState(
                            qualityId = Prefs.defaultQuality.code,
                            videoCodec = Prefs.defaultVideoCodec,
                            audio = Prefs.defaultAudio,
                        ),
                )
            }

            startClockUpdater()
            // 同时观看人数观察者：监听 cid 变化即时拉取，就绪后周期刷新
            startOnlineWatchingObserver()
            // 投屏指令（暂停 / 继续 / 跳转 / 停止）与状态回报
            startCastBridge()
            // 设置页里的定时关闭是「每次打开播放器时的默认值」：进播放器就按它计时
            val defaultSleepTimer = SleepTimerOption.fromMinutes(Prefs.sleepTimerMinutes)
            if (defaultSleepTimer != SleepTimerOption.OFF) setSleepTimer(defaultSleepTimer)
        }

        /**
         * 加载视频详情（分 P、历史进度、作者、番剧分集身份）。
         *
         * 视频列表优先使用详情页在导航前通过 [VideoInfoRepository] 填充的数据；
         * 若播放器直接打开（无详情页上下文）则由 [ensureVideoList] 以详情兜底填充，
         * 保证播放器内选集列表可用。
         *
         * 详情页刚加载过的同一个视频直接复用，不再请求：从详情页点「播放」时，这些请求几秒前刚发过
         * 一遍，而它们排在取播放地址之前，等于每看一个视频都白等一个网络往返。
         *
         * 分 P 目标解析（与原版 BV 直进逻辑一致）：
         * - 进入时已指定分 P（cid != 0）→ 严格保留，避免把其它分 P 的进度套到所选分 P；
         * - 未指定分 P（cid == 0，如首页/推荐封面直进）→ 采用历史分 P，无历史时回退默认第一个分 P。
         * 当最终目标正是历史分 P 时才应用断点进度（[PlayerUiState.lastPlayed]）。
         *
         * @param aid 视频 AV 号
         * @param bvid 视频 BV 号（可选）
         * @param playbackAlreadyRequested 已经按当前的分 P 发出取流请求（路由带着 cid 进来、
         *   播放器内切集都是这样，取流不等详情）。此时已指定的分 P 不再改变，只在本集就是历史分 P 时
         *   补上断点进度。详情补出了影响取流的身份（番剧的分集 ID，或者列表项没带的分 P）时按新的
         *   身份重取一次
         */
        suspend fun loadVideoDetail(
            aid: Long,
            bvid: String = "",
            playbackAlreadyRequested: Boolean = false,
        ) {
            if (!videoInfoRepository.isDetailFresh(aid, DETAIL_REUSE_MS)) {
                videoInfoRepository.loadVideoDetail(aid, getApiType(), bvid)
            }
            // 加载期间切换了视频：这份详情属于上一个视频，不写进当前状态
            if (_uiState.value.aid != aid) return

            // 只采纳属于当前视频的详情与历史：当前视频的详情没加载出来时，共享仓库里留着的是上一个视频的
            val detail = videoInfoRepository.videoDetail.value?.takeIf { it.aid == aid }
            val matched = videoInfoRepository.videoSharedState.value?.takeIf { it.aid == aid }
            val historyCid = matched?.lastPlayedCid ?: 0L
            val historyTime = matched?.lastPlayedTime ?: 0
            val redirectedEpid = episodeIdRevealedByDetail(detail)
            var streamIdentityChanged = false

            _uiState.update { state ->
                val targetCid =
                    when {
                        // 进入时指定了分 P：保留（点击指定分 P 进入时必须播放所选分 P）
                        state.cid != 0L -> state.cid
                        // 未指定且存在历史：恢复到上次看的分 P
                        historyCid != 0L -> historyCid
                        // 无历史：使用详情默认（第一个）分 P
                        else -> detail?.cid ?: state.cid
                    }
                // 取流已经按普通视频发出去了。番剧分集在普通视频接口上拿不到完整清晰度
                // （DRM 番剧在 Web 接口上直接报错），稍后要按番剧接口重新取一次
                streamIdentityChanged =
                    playbackAlreadyRequested &&
                    ((redirectedEpid != null && state.epid == null) || (state.cid == 0L && targetCid != 0L))
                state.copy(
                    cid = targetCid,
                    // 仅当目标就是历史分 P（且未看完）时才应用断点进度
                    lastPlayed = if (targetCid == historyCid && historyTime > 0) historyTime else 0,
                    authorMid = detail?.author?.mid ?: state.authorMid,
                    authorName = detail?.author?.name ?: state.authorName,
                    // 经普通视频入口打开的番剧分集（视频详情页、搜索、历史）路由里没有分集 ID。
                    // 详情的重定向地址指向番剧页，分集 ID 从那里补上，取流才会走番剧接口
                    epid = state.epid ?: redirectedEpid,
                    // 分段看点（章节）随详情一起来；App 接口不带它，没拿到就保持为空
                    viewPoints = detail?.viewPoints ?: state.viewPoints,
                )
            }

            // 详情就绪后再兜底播放列表，保证直进播放时方向键上的分集面板可用
            ensureVideoList(detail = detail)

            if (streamIdentityChanged) {
                // 按旧身份取的那一次可能已经失败，并顺手收起了播放意图（见 failPlayback）。
                // 那不是用户暂停：重取时把意图接回来，否则新地址到了也只是停在首帧
                val failed = _uiState.value.playerState is PlayerState.Error
                // 画面已经出来了一会儿、又没有历史进度可续：按当前位置重取，不退回开头。
                // 进度以秒保存，不足 1 秒的换算下来是 0，等于没播过（不会为了一两秒弹「回到开头」）
                if (!failed && playbackStarted && _uiState.value.lastPlayed == 0) {
                    val playedMs = videoPlayer?.currentPosition?.coerceAtLeast(0L) ?: 0L
                    if (playedMs > 0L) {
                        _uiState.update { it.copy(lastPlayed = (playedMs / 1000L).toInt()) }
                    }
                }
                // 续播位置由重取后的 executePlayback 在起播前应用，这里不能再按迟到续播处理
                // （它会先把位置用掉）
                loadVideoWithResources(userInitiated = failed && playbackWantedBeforeFailure)
            } else {
                // 画面可能已经出来了：历史进度到得晚，要在这里补上续播
                applyLateResume()
            }

            // 分集 ID 此时就位（路由给的，或从详情的重定向地址补的），选集列表可以补整季分集了，
            // 番剧的片头 / 片尾范围也可以取了
            loadPgcEpisodes()
            loadSkipRanges()
            // 分 P 号此时才确定（首页直进时路由不带它），空降助手的分段也可以查了
            loadSponsorSegments()
        }

        /**
         * 确保当前播放视频存在于播放列表中。
         *
         * 从详情页进入时，列表已由详情页在跳转前写入（单视频或所选合集分集），
         * 此处不得覆盖。直进播放（`showVideoInfo` 关闭时从首页、推荐、搜索等卡片
         * 直接进入）没有详情页上下文，列表为空，导致方向键上打开的分集面板空白，
         * 且因找不到当前 cid 无法定位焦点。
         *
         * 兜底策略：标题取详情标题，分 P 直接取详情已返回的 pages（无需再等
         * `updateUgcPages` 额外请求）；详情加载失败时也至少以当前播放状态生成单项，
         * 保证选集入口始终可用。
         *
         * @param detail 属于当前视频的详情，null 表示详情未加载成功
         */
        private fun ensureVideoList(detail: VideoDetail?) {
            val state = _uiState.value
            if (state.aid <= 0L) return
            // 列表已包含当前视频（详情页已准备）时保持原样
            if (videoInfoRepository.videoList.value.any { it.aid == state.aid }) return

            videoInfoRepository.updateVideoList(
                listOf(
                    VideoListItem(
                        aid = state.aid,
                        cid = state.cid,
                        title = detail?.title?.takeIf { it.isNotBlank() } ?: state.title,
                        ugcPages = detail?.pages?.takeIf { it.size > 1 },
                    ),
                ),
            )
            logger.info { "Seed video list for direct play: aid=${state.aid}, cid=${state.cid}" }
        }

        /**
         * 开始加载视频详情，不等它返回；上一轮还没回来的加载会被取消。
         *
         * 取流不必等详情：路由带着分 P 进来时先取流，让详情在路上，见 [loadVideoDetail]。
         * 迟到的旧详情由 [loadVideoDetail] 自己核对当前视频后丢弃——取消拦不住已经发出去的请求。
         *
         * @param aid 视频 AV 号
         * @param bvid 视频 BV 号（可选）
         * @param playbackAlreadyRequested 是否已经按当前的分 P 发出取流请求
         * @return 这一轮详情加载，需要等它时 [Deferred.await]
         */
        fun startVideoDetailLoad(
            aid: Long,
            bvid: String = "",
            playbackAlreadyRequested: Boolean,
        ): Deferred<Result<Unit>> {
            detailJob?.cancel()
            // 详情加载失败只影响历史进度与选集列表，不能让它作为一个未捕获异常冒到界面上
            return viewModelScope
                .async {
                    runCatching { loadVideoDetail(aid, bvid, playbackAlreadyRequested) }
                        .onFailureExceptCancellation { logger.error(it) { "Failed to load video detail: aid=$aid" } }
                }.also { detailJob = it }
        }

        /**
         * 历史进度在画面出来之后才到时补上断点续播。
         *
         * 取流不等详情（见 [loadVideoDetail]）之后，详情可能比首帧晚到。[videoPlayerListener.onPlay]
         * 里的兜底那时已经过去了，不补的话这类视频永远从头播。观众已经看了一段就不再往回跳。
         */
        private fun applyLateResume() {
            val player = videoPlayer ?: return
            val resumeMs = _uiState.value.lastPlayed.toLong() * 1000L
            if (resumeMs <= 0L || !playbackStarted) return
            if (player.currentPosition > LATE_RESUME_MAX_PLAYED_MS) {
                _uiState.update { it.copy(lastPlayed = 0) }
                return
            }
            player.seekTo(resumeMs)
            _uiState.update { it.copy(lastPlayed = 0) }
            showBackToStart()
        }

        /**
         * 详情的重定向地址里带着的分集 ID：这个稿件本身是番剧的一集时才有。
         *
         * 经普通视频入口打开的番剧分集，路由和列表项里都没有分集 ID，只有详情能认出它的身份——
         * 取流要靠它改走番剧接口（[fetchPlayData]），选集列表也要等它才能补整季分集（[loadPgcEpisodes]）。
         *
         * @param detail 当前视频的详情；不是番剧分集或还没加载时为 null
         */
        private fun episodeIdRevealedByDetail(detail: VideoDetail?): Int? = detail?.takeIf { it.redirectToEp }?.epid

        /**
         * 给番剧分集补整季分集，作为播放器的选集列表。
         *
         * 经普通视频入口打开的番剧分集只带着 aid，播放列表里只有它自己，选集面板里看不到
         * 同季的其他集，自动连播也接不上下一集。按分集 ID 取整季分集替换播放列表后，
         * 不论从历史、稍后再看、收藏、搜索还是视频详情页进来，选集与连播都和从番剧详情页进入一样。
         *
         * 当前视频在列表里带着 season ID，说明列表是番剧详情页填的整季分集，不重复请求。
         * 取不到就保持原有列表，不影响播放；加载期间切换了视频，迟到的列表直接丢弃。
         *
         * 「播放全部」进行中例外：选集列表就是队列本身，换成整季分集会把队列顶掉，
         * 播完这一集就接不回收藏夹 / 稍后再看的下一项。
         */
        private fun loadPgcEpisodes() {
            val state = _uiState.value
            val epid = state.epid ?: return
            if (videoInfoRepository.playQueue.value != null) return
            val alreadyListed =
                videoInfoRepository.videoList.value.any {
                    it.aid == state.aid && it.epid != null && it.seasonId != null
                }
            if (alreadyListed) return
            // 同一个分集已经在取了
            if (pgcEpisodesJob?.isActive == true && pgcEpisodesEpid == epid) return

            pgcEpisodesJob?.cancel()
            pgcEpisodesEpid = epid
            pgcEpisodesJob =
                viewModelScope.launch {
                    val items =
                        videoInfoRepository.getPgcEpisodes(epid = epid, preferApiType = getApiType())
                            ?: return@launch
                    val current = _uiState.value
                    if (current.epid != epid || current.aid != state.aid) return@launch
                    videoInfoRepository.updateVideoList(items)
                }
        }

        /**
         * 给番剧分集取片头 / 片尾范围，供 [evaluateSkipRanges] 自动跳过。
         *
         * 同一集已经在取就不重复请求；换集时取消上一轮并重置「已跳过」标记。
         * 取不到（未登录、超时、不是番剧）保持空范围，只是不跳，不影响播放。
         * 加载期间切换了视频，迟到的范围直接丢弃。
         */
        private fun loadSkipRanges() {
            val state = _uiState.value
            val epid = state.epid ?: return
            val key = epid to state.seasonId
            if (skipRangesJob?.isActive == true && skipRangesKey == key) return

            skipRangesJob?.cancel()
            skipRangesKey = key
            if (skipFlagsFor != key) {
                skipFlagsFor = key
                introSkipDone = false
                outroSkipDone = false
            }
            _uiState.update { it.copy(skipRanges = SkipRanges.EMPTY) }
            skipRangesJob =
                viewModelScope.launch {
                    val ranges = videoInfoRepository.getPgcSkipRanges(epid = epid, seasonId = state.seasonId)
                    val current = _uiState.value
                    if (current.epid != epid || current.seasonId != state.seasonId || current.aid != state.aid) {
                        return@launch
                    }
                    if (ranges.isEmpty) return@launch
                    _uiState.update { it.copy(skipRanges = ranges) }
                    logger.info { "Skip ranges loaded: epid=$epid, intro=${ranges.intro}, outro=${ranges.outro}" }
                }
        }

        /**
         * 播放位置进入片头 / 片尾范围时自动跳到范围终点，由进度轮询驱动（见 [updateSeekerState]）。
         *
         * 判定规则在 [SkipRangesPolicy]；这里只负责记「本集已跳过」、执行 seek 并提示一句。
         * 跳转也是一次 seek，先登记 [expectSeekRebuffer]，不让紧随其后的缓冲被当成线路卡顿。
         *
         * @param positionMs 当前播放位置（毫秒）
         * @return 这次跳了为 true；没有范围、已经跳过或不该跳时为 false
         */
        private fun evaluateSkipRanges(positionMs: Long): Boolean {
            val state = _uiState.value
            val decision =
                SkipRangesPolicy.evaluate(
                    positionMs = positionMs,
                    ranges = state.skipRanges,
                    skipIntroEnabled = Prefs.skipIntro,
                    skipOutroEnabled = Prefs.skipOutro,
                    introDone = introSkipDone,
                    outroDone = outroSkipDone,
                ) ?: return false
            when (decision.segment) {
                SkipSegment.Intro -> {
                    introSkipDone = true
                    showShortcutTip("已跳过片头")
                }

                SkipSegment.Outro -> {
                    outroSkipDone = true
                    showShortcutTip("已跳过片尾")
                }
            }
            logger.info {
                "Auto skip ${decision.segment}: position=${positionMs}ms, target=${decision.targetMs}ms"
            }
            expectSeekRebuffer()
            videoPlayer?.seekTo(decision.targetMs)
            _seekerState.update { it.copy(currentTime = decision.targetMs) }
            autoSkipTargetMs = decision.targetMs
            return true
        }

        /**
         * 用户自己拖到了片头 / 片尾里：本集的这一段不再自动跳。
         *
         * 只看拖动落点在哪一段：拖到正文中不代表对片尾有意见，之后播到片尾照样跳。
         * 标记归属当前这一集（[skipFlagsFor]）：同一集随后重取范围时不能把它们当成换集清掉。
         *
         * @param targetMs 用户 seek 的目标位置（毫秒）
         */
        private fun suppressSkipAt(targetMs: Long) {
            val state = _uiState.value
            val ranges = state.skipRanges
            if (ranges.intro?.contains(targetMs) == true) introSkipDone = true
            if (ranges.outro?.contains(targetMs) == true) outroSkipDone = true
            val epid = state.epid ?: return
            skipFlagsFor = epid to state.seasonId
        }

        /**
         * 向空降助手的社区节点查当前分 P 的跳过分段，供 [evaluateSponsorSegments] 跳过或提示。
         *
         * 只在设置里开着（[SponsorBlockMode] 不是 [SponsorBlockMode.Off]）时才联网；关闭时一次请求都不发。
         * 同一个 (视频, 分 P) 只查一次：重试、换画质、换线都会重新经过 [loadVideoWithResources]，
         * 不能每次都去问节点。查不到（超时、节点故障、没有分段）就是没有，只是不跳，不影响播放。
         * 加载期间换了视频或分 P，迟到的分段直接丢弃。
         */
        private fun loadSponsorSegments() {
            val state = _uiState.value
            val aid = state.aid
            val cid = state.cid
            if (aid <= 0L || cid <= 0L) return
            if (Prefs.sponsorBlockMode == SponsorBlockMode.Off) return
            val key = aid to cid
            if (sponsorSegmentsKey == key) return

            sponsorSegmentsJob?.cancel()
            sponsorSegmentsKey = key
            sponsorSegmentsDone.clear()
            sponsorLastPositionMs = -1L
            _uiState.update { it.copy(sponsorSegments = emptyList(), sponsorSkipPrompt = null) }
            sponsorSegmentsJob =
                viewModelScope.launch {
                    val segments =
                        videoInfoRepository.getSponsorSegments(
                            bvid = aid.toBv(),
                            cid = cid,
                            categories = SponsorCategory.fromMask(Prefs.sponsorBlockCategoryMask),
                            server = Prefs.sponsorBlockServer,
                        )
                    if (sponsorSegmentsKey != key || _uiState.value.cid != cid) return@launch
                    if (segments.isEmpty()) return@launch
                    _uiState.update { it.copy(sponsorSegments = segments) }
                    logger.info { "Sponsor segments loaded: cid=$cid, count=${segments.size}" }
                }
        }

        /**
         * 播放位置落进空降助手的某个分段时，自动跳过或给出提示，由进度轮询驱动（见 [updateSeekerState]）。
         *
         * 哪一段命中、落点在哪由 [SponsorSkipPolicy] 决定；这里只负责按设置分流：
         * 自动跳过时记「已处理」、seek 并提示一句；手动提示时只把命中的分段写进 [PlayerUiState.sponsorSkipPrompt]，
         * 等用户按确认键（见 [skipSponsorSegment]）。提示只在命中或不命中发生变化时才写，轮询本身不产生新状态。
         *
         * @param positionMs 当前播放位置（毫秒）
         * @param durationMs 播放器给出的总时长（毫秒），未知时为 0
         */
        private fun evaluateSponsorSegments(
            positionMs: Long,
            durationMs: Long,
        ) {
            val state = _uiState.value
            // 没有分段也没有提示要收：每一拍都会走到这里，别去读偏好
            if (state.sponsorSegments.isEmpty() && state.sponsorSkipPrompt == null) return
            // 位置往回跳了一大截：从头再播一遍，上一遍的「已处理」不算数了（见 [sponsorLastPositionMs]）
            if (sponsorLastPositionMs >= 0L && positionMs < sponsorLastPositionMs - SPONSOR_REWIND_MS) {
                sponsorSegmentsDone.clear()
                autoSkipTargetMs = 0L
            }
            sponsorLastPositionMs = positionMs
            val mode = Prefs.sponsorBlockMode
            // 分段是按加载当时勾选的类别查的；用户中途关掉某一类，剩下的那几段也不能再跳
            val mask = Prefs.sponsorBlockCategoryMask
            val segments = state.sponsorSegments.filter { it.category.mask and mask != 0 }
            val segment =
                SponsorSkipPolicy
                    .segmentAt(positionMs, segments, sponsorSegmentsDone, durationMs)
                    .takeIf { mode != SponsorBlockMode.Off }
            // 自动跳过与关闭都不留提示；手动提示跟着命中的分段走，没变就不写状态
            val prompt = segment.takeIf { mode == SponsorBlockMode.Manual }
            if (mode == SponsorBlockMode.Auto) {
                if (segment != null) skipSponsorSegment(segment, positionMs, durationMs)
            } else if (prompt?.id != state.sponsorSkipPrompt?.id) {
                _uiState.update { it.copy(sponsorSkipPrompt = prompt) }
            }
        }

        /**
         * 跳过提示里的那个空降助手分段（用户按了确认键）。没有提示时什么也不做。
         */
        fun skipSponsorSegment() {
            val segment = _uiState.value.sponsorSkipPrompt ?: return
            val positionMs = videoPlayer?.currentPosition?.coerceAtLeast(0L) ?: 0L
            val durationMs = videoPlayer?.duration?.coerceAtLeast(0L) ?: 0L
            skipSponsorSegment(segment, positionMs, durationMs)
        }

        /**
         * 跳过一个空降助手分段：记为已处理、seek 到它的终点并提示一句。
         *
         * 这不是用户的 seek，不走 [seekToTime]（那样会把这一段记成「用户想看」）。跳转同样先登记
         * [expectSeekRebuffer]，不让紧随其后的缓冲被当成线路卡顿。
         *
         * @param segment 要跳过的分段
         * @param positionMs 当前播放位置（毫秒）
         * @param durationMs 播放器给出的总时长（毫秒），未知时为 0
         */
        private fun skipSponsorSegment(
            segment: SponsorSegment,
            positionMs: Long,
            durationMs: Long,
        ) {
            sponsorSegmentsDone += segment.id
            _uiState.update { it.copy(sponsorSkipPrompt = null) }
            val targetMs = SponsorSkipPolicy.skipTarget(segment, durationMs)
            // 整段都落在视频最后一秒里时没有可跳的余地（落点并不比当前位置晚）；落点会退到上一次
            // 自动跳过的位置之前（片头刚跳过、播放器还报着旧位置）时同样只记为处理过
            if (targetMs <= positionMs || targetMs <= autoSkipTargetMs) return
            autoSkipTargetMs = targetMs
            logger.info {
                "Skip sponsor segment: category=${segment.category}, position=${positionMs}ms, target=${targetMs}ms"
            }
            expectSeekRebuffer()
            videoPlayer?.seekTo(targetMs)
            _seekerState.update { it.copy(currentTime = targetMs) }
            showShortcutTip(SponsorSkipPolicy.skippedTipText(segment))
        }

        /**
         * 用户自己拖进了空降助手的某个分段：这一段不再跳，提示也收起。
         *
         * @param targetMs 用户 seek 的目标位置（毫秒）
         */
        private fun suppressSponsorAt(targetMs: Long) {
            val state = _uiState.value
            val durationMs = videoPlayer?.duration?.coerceAtLeast(0L) ?: 0L
            val hit = SponsorSkipPolicy.segmentsAt(targetMs, state.sponsorSegments, durationMs)
            if (hit.isEmpty()) return
            sponsorSegmentsDone.addAll(hit.map { it.id })
            if (state.sponsorSkipPrompt != null) _uiState.update { it.copy(sponsorSkipPrompt = null) }
        }

        /**
         * 投屏指令与回报（手机端 → [CastCommandBus] → 这里 → 手机端）。
         *
         * 指令在主线程上执行：暂停 / 继续 / 跳转都要碰播放器，和遥控器的按键走同一套函数。
         * 回报只在状态变化时发；进度跟着进度轮询走（见 [updateSeekerState]）。
         * 点播 / 直播的播放指令不在这里处理：它们由导航层打开播放器（见 [dev.frost819.newbv.app.ui.navigation.AppNavHost]）。
         */
        private fun startCastBridge() {
            if (castBridgeStarted) return
            castBridgeStarted = true
            viewModelScope.launch {
                castCommandBus.commands.collect { command -> handleCastCommand(command) }
            }
            viewModelScope.launch {
                _uiState.map { it.playerState }.distinctUntilChanged().collect { state ->
                    castCommandBus.report(CastReport.PlayState(state.toCastPlayState()))
                }
            }
        }

        private fun handleCastCommand(command: CastCommand) {
            logger.info { "Cast command: $command" }
            when (command) {
                CastCommand.Pause -> pausePlayback()
                CastCommand.Resume -> resumePlayback()
                is CastCommand.Seek -> seekToTime(command.positionSec * 1000L)
                CastCommand.Stop -> viewModelScope.launch { _uiEffect.emit(PlayerUiEffect.FinishActivity) }
                // 播放指令归导航层，弹幕开关归 DanmakuViewModel
                is CastCommand.PlayVideo,
                is CastCommand.PlayLive,
                is CastCommand.SetDanmaku,
                -> Unit
            }
        }

        /** 播放器状态对应的投屏状态码：出错了按「已停止」报，手机端不会一直转圈等播放。 */
        private fun PlayerState.toCastPlayState(): CastPlayState =
            when (this) {
                PlayerState.Ready -> CastPlayState.Loading
                PlayerState.Playing -> CastPlayState.Playing
                PlayerState.Paused -> CastPlayState.Paused
                PlayerState.Ended -> CastPlayState.Ended
                is PlayerState.Error -> CastPlayState.Stopped
            }

        /**
         * 启动同时观看人数观察者（[init] 时启动，随播放器会话存续）。
         *
         * 响应式监听 uiState 的 cid 变化：cid 就绪（直进时详情返回、
         * init 携带有效 cid、播放器内切集）时立即拉取，之后按
         * [ONLINE_WATCH_REFRESH_MS] 周期刷新。
         * [collectLatest] 保证切集瞬间取消旧 cid 的在途请求与等待。
         * 每轮循环读取实时 uiState，防御 cid 中途失效的边界情况。
         * 请求失败静默忽略（保留现有文案），绝不影响播放（参考 blbl 降级策略）。
         */
        private fun startOnlineWatchingObserver() {
            onlineWatchJob?.cancel()
            onlineWatchJob =
                viewModelScope.launch {
                    _uiState
                        .map { it.cid }
                        .filter { it > 0L }
                        .distinctUntilChanged()
                        .collectLatest {
                            while (isActive) {
                                val state = _uiState.value
                                if (state.cid > 0L && state.aid > 0L) {
                                    fetchOnlineWatching(state)
                                }
                                delay(ONLINE_WATCH_REFRESH_MS)
                            }
                        }
                }
        }

        /**
         * 拉取一次同时观看人数并更新 uiState。
         *
         * @param state 当前 UI 状态（提供 aid/cid）
         */
        private suspend fun fetchOnlineWatching(state: PlayerUiState) {
            runCatching {
                withTimeout(PLAYER_ACTION_TIMEOUT_MS) {
                    videoInfoRepository.getOnlineWatchingText(
                        aid = state.aid,
                        cid = state.cid,
                        preferApiType = getApiType(),
                    )
                }
            }.onSuccess { text ->
                if (text != null) _uiState.update { it.copy(onlineWatching = text) }
            }.onFailureExceptCancellation { error ->
                // 只是个展示项，拿不到不影响播放；它每分钟轮询一次，带堆栈的 error 会把日志刷满
                logger.warn { "Failed to fetch online watching count: $error" }
            }
        }

        /** 停止同时观看人数观察者。 */
        private fun stopOnlineWatchingPolling() {
            onlineWatchJob?.cancel()
            onlineWatchJob = null
        }

        /**
         * 初始化视频播放器实例。
         *
         * 根据 Prefs 中的 API 类型设置 User-Agent 和 Referer 的初值，
         * 创建 ExoPlayer 并绑定事件监听器。点播每次起播前会按地址来源重新下发 Referer，
         * 见 [applyMediaHeaders]。
         */
        fun initVideoPlayer(context: Context) {
            if (videoPlayer != null) return
            val apiType = Prefs.apiType
            val options =
                VideoPlayerOptions(
                    userAgent =
                        PlayerConstants.getUserAgent(
                            if (apiType == DataApiType.App) ApiType.App else ApiType.Web,
                        ),
                    referer =
                        PlayerConstants.getReferer(
                            if (apiType == DataApiType.App) ApiType.App else ApiType.Web,
                        ),
                    enableSoftwareVideoDecoder = Prefs.enableSoftwareVideoDecoder,
                )

            val newPlayer = exoPlayerFactory.create(context.applicationContext, options)
            newPlayer.setPlayerEventListener(videoPlayerListener)
            videoPlayer = newPlayer

            val initialSpeed = Prefs.defaultPlaySpeed.speed
            _uiState.update { it.copy(playSpeed = initialSpeed) }
            newPlayer.speed = initialSpeed
        }

        /** 释放播放器资源，同步进度到 B 站。 */
        fun detachPlayer() {
            syncProgress(scope = detachedWorkScope, isDetaching = true)
            cancelBufferingSwitch()
            videoPlayer?.release()
            videoPlayer = null
            stopSeekerUpdater()
            stopDebugInfoUpdater()
            stopOnlineWatchingPolling()
            clockUpdateJob?.cancel()
        }

        /**
         * 用户是否要播放（播放意图）。
         *
         * 不能用 [PlayerUiState.playerState] 是否为 [PlayerState.Playing] 代替：重新缓冲期间状态不是
         * Playing，但用户并没有暂停。界面层「先暂停、关闭面板后再恢复」的逻辑要以它为准，
         * 否则缓冲时打开评论面板，关掉之后播放器就一直停在那里。
         */
        val wantsPlayback: Boolean
            get() = playbackWanted

        /** 播放/暂停切换。 */
        fun togglePlayPause() {
            if (videoPlayer == null) return
            // 不能看 isPlaying：重新缓冲时它恒为 false，会被当成「已暂停」，结果缓冲期间暂停键无效
            if (playbackWanted) pausePlayback() else resumePlayback()
        }

        /**
         * 暂停视频，不改变其它播放器设置。
         *
         * 无论是正在播放还是正在缓冲都会暂停；缓冲期间 `isPlaying` 本来就是 false，
         * 只在那里判断会让「打开评论面板」「切到后台」时的暂停失效，缓冲一结束就在后台出声。
         */
        fun pausePlayback() {
            // 先落意图再暂停：播放器的 onPause 回调靠它区分「用户暂停」和「缓冲导致的 isPlaying=false」
            playbackWanted = false
            cancelBufferingSwitch()
            videoPlayer?.pause()
            // 缓冲期间 pause() 不会再触发 onPause 回调（isPlaying 没有变化），状态在这里直接落定
            if (_uiState.value.playerState !is PlayerState.Error) {
                _uiState.update { it.copy(playerState = PlayerState.Paused) }
            }
        }

        /**
         * 播放页离开（被详情页/UP 主页覆盖，或退到后台）时调用。
         *
         * 除暂停播放外，还必须取消待执行的自动连播：倒计时任务挂在 [viewModelScope] 上，
         * 不会随播放页销毁而结束，到点后会调用 [playNewVideo] 无条件启动播放器，
         * 表现为「详情页/UP 主页无画面却有声」（issue #346）。
         */
        fun onPlayerPageInactive() {
            cancelPlayNext()
            // 先同步进度再暂停：之后可能不会再回到这个页面，最多 15 秒的观看记录不该丢
            syncProgress(viewModelScope)
            pausePlayback()
        }

        /** 恢复视频播放。播放已结束时从头重播。 */
        fun resumePlayback() {
            playbackWanted = true
            videoPlayer?.let { player ->
                // 播完的播放器停在末尾，直接 start() 不会有任何反应（ActionAfterPlay.Pause、取消连播后
                // 按播放键就卡在这里）：先回到开头再起播，随后的缓冲也别算到线路上
                if (_uiState.value.playerState == PlayerState.Ended) {
                    expectSeekRebuffer()
                    player.seekTo(0)
                }
                if (player.isPlaying != true) player.start()
            }
            // 暂停时取消了换线计时；恢复时如果还在缓冲，播放器不会重发 onBuffering，这里把计时接上
            if (_uiState.value.isBuffering) scheduleBufferingCdnSwitch()
        }

        /** 切换当前视频点赞状态，并同步详情页。 */
        fun toggleVideoLike() {
            val aid = _uiState.value.aid.takeIf { it > 0L } ?: return
            val current =
                videoInfoRepository.videoSharedState.value
                    ?.takeIf { it.aid == aid }
                    ?.liked ?: false
            // 连按两下会发出两次请求：第二次读到的是旧状态，提示与共享状态都会乱
            viewModelScope.launchSingleFlight(actionGuard, Action.Like) {
                runCatching {
                    withTimeout(PLAYER_ACTION_TIMEOUT_MS) {
                        likeRepository.updateVideoLiked(aid = aid, like = !current, preferApiType = getApiType())
                    }
                }.onSuccess {
                    videoInfoRepository.updateVideoActionState(aid = aid, liked = !current)
                }.onFailureExceptCancellation { error ->
                    logger.error(error) { "Failed to toggle video like: aid=$aid" }
                    _uiEffect.emit(PlayerUiEffect.ShowToast("点赞失败: ${error.message ?: "未知错误"}"))
                }
            }
        }

        /** 为当前视频投一枚硬币，并同步详情页。 */
        fun sendVideoCoin() {
            val aid = _uiState.value.aid.takeIf { it > 0L } ?: return
            // 连按两下会多扣一枚硬币：请求返回前忽略再次点击
            viewModelScope.launchSingleFlight(actionGuard, Action.SendCoin) {
                runCatching {
                    withTimeout(PLAYER_ACTION_TIMEOUT_MS) {
                        coinRepository.sendVideoCoin(aid = aid, preferApiType = getApiType())
                    }
                }.onSuccess {
                    videoInfoRepository.updateVideoActionState(aid = aid, coined = true)
                }.onFailureExceptCancellation { error ->
                    logger.error(error) { "Failed to send video coin: aid=$aid" }
                    _uiEffect.emit(PlayerUiEffect.ShowToast("投币失败: ${error.message ?: "未知错误"}"))
                }
            }
        }

        /** 收藏当前视频到默认收藏夹，并同步详情页。 */
        fun toggleVideoFavorite() {
            val aid = _uiState.value.aid.takeIf { it > 0L } ?: return
            val current =
                videoInfoRepository.videoSharedState.value
                    ?.takeIf { it.aid == aid }
                    ?.favorited ?: false
            viewModelScope.launchSingleFlight(actionGuard, Action.Favorite) {
                runCatching {
                    withTimeout(PLAYER_ACTION_TIMEOUT_MS) {
                        val folders =
                            favoriteRepository.getAllFavoriteFolderMetadataList(
                                mid = authRepository.mid ?: error("未登录"),
                                rid = aid,
                                preferApiType = getApiType(),
                            )
                        val selected = folders.filter { it.videoInThisFav }.map { it.id }
                        val defaultFolder = folders.defaultFavoriteFolder()?.id
                        if (current) {
                            favoriteRepository.updateVideoToFavoriteFolder(
                                aid = aid,
                                addMediaIds = emptyList(),
                                delMediaIds = selected,
                                preferApiType = getApiType(),
                            )
                        } else {
                            favoriteRepository.updateVideoToFavoriteFolder(
                                aid = aid,
                                addMediaIds = listOfNotNull(defaultFolder),
                                delMediaIds = emptyList(),
                                preferApiType = getApiType(),
                            )
                        }
                    }
                }.onSuccess {
                    videoInfoRepository.updateVideoActionState(aid = aid, favorited = !current)
                }.onFailureExceptCancellation { error ->
                    logger.error(error) { "Failed to toggle video favorite: aid=$aid" }
                    _uiEffect.emit(PlayerUiEffect.ShowToast("收藏失败: ${error.message ?: "未知错误"}"))
                }
            }
        }

        /** 执行当前视频一键三连，并同步详情页。 */
        fun oneClickTripleAction() {
            val aid = _uiState.value.aid.takeIf { it > 0L } ?: return
            // 共享的详情可能还属于上一个视频：aid 与 bvid 必须出自同一个稿件
            val bvid =
                videoInfoRepository.videoDetail.value
                    ?.takeIf { it.aid == aid }
                    ?.bvid
            // 连按、长按被按键重复触发都会多投一枚硬币：请求返回前忽略再次点击
            viewModelScope.launchSingleFlight(actionGuard, Action.Triple) {
                runCatching {
                    withTimeout(PLAYER_ACTION_TIMEOUT_MS) {
                        oneClickTripleActionRepository.sendVideoOneClickTripleAction(
                            aid = aid,
                            bvid = bvid,
                            preferApiType = getApiType(),
                        )
                    }
                }.onSuccess { result ->
                    if (result != null) {
                        videoInfoRepository.updateVideoActionState(
                            aid = aid,
                            liked = result.like,
                            coined = result.coin,
                            favorited = result.fav,
                        )
                    }
                    _uiEffect.emit(PlayerUiEffect.ShowToast("一键三连"))
                }.onFailureExceptCancellation { error ->
                    logger.error(error) { "Failed to send one-click triple action: aid=$aid" }
                    _uiEffect.emit(PlayerUiEffect.ShowToast("一键三连失败: ${error.message ?: "未知错误"}"))
                }
            }
        }

        /** 跳转到指定位置（毫秒）。用户主动 seek：落在片头 / 片尾或恰饭片段里就不再自动跳那一段。 */
        fun seekToTime(time: Long) {
            suppressSkipAt(time)
            suppressSponsorAt(time)
            autoSkipTargetMs = 0L
            sponsorLastPositionMs = -1L
            expectSeekRebuffer()
            videoPlayer?.seekTo(time)
            _seekerState.update { it.copy(currentTime = time) }
        }

        /** 回到开头。从片头开始看是明确的意图，本集不再跳片头，也不再跳开头的恰饭片段。 */
        fun backToStart() {
            backToStartCountdownJob?.cancel()
            _uiState.update { it.copy(showBackToStart = false) }
            suppressSkipAt(0L)
            suppressSponsorAt(0L)
            autoSkipTargetMs = 0L
            sponsorLastPositionMs = -1L
            expectSeekRebuffer()
            videoPlayer?.seekTo(0)
        }

        /** 立即播放下一集。 */
        fun playNextNow() {
            cancelPlayNext()
            val target = findNextPlayTarget()
            if (target != null) {
                playNextTarget(target)
            } else {
                showShortcutTip("没有下一集")
            }
        }

        /** 立即播放上一集。 */
        fun playPreviousNow() {
            cancelPlayNext()
            val target = findPreviousPlayTarget()
            if (target != null) {
                playNextTarget(target)
            } else {
                showShortcutTip("没有上一集")
            }
        }

        /** 显示快捷键提示；新的提示会覆盖旧提示并重新计时。 */
        fun showShortcutTip(text: String) {
            shortcutTipJob?.cancel()
            _uiState.update { it.copy(shortcutTipText = text) }
            shortcutTipJob =
                viewModelScope.launch {
                    delay(PlayerConstants.PLAYER_TIP_DURATION_MS)
                    _uiState.update { it.copy(shortcutTipText = null) }
                }
        }

        /** 取消自动播放下一集。 */
        fun cancelPlayNext() {
            playNextCountdownJob?.cancel()
            _uiState.update { it.copy(showSkipToNextEp = false) }
        }

        /**
         * 播放结束后的统一入口。
         *
         * 「播完本集就停」的定时关闭优先于一切：循环与连播都不再继续。
         * 循环模式回到开头，否则根据 [Prefs.actionAfterPlay] 决定后续动作。
         */
        fun onPlaybackEnded() {
            if (stopAfterCurrentEpisode) {
                stopAfterCurrentEpisode = false
                _sleepTimer.update { SleepTimerState.Off }
                viewModelScope.launch { _uiEffect.emit(PlayerUiEffect.ShowToast(SLEEP_TIMER_EPISODE_END_TOAST)) }
                logger.info { "Sleep timer: stop after current episode" }
                return
            }
            if (_uiState.value.isLooping) {
                backToStart()
            } else {
                checkAndPlayNext()
            }
        }

        /**
         * 设置定时关闭。
         *
         * - 倒计时档位：从现在起计时，期间每秒发布剩余时间（界面显示），到点后暂停播放并提示；
         *   已经由用户暂停着时只提示。计时按墙钟走，暂停、切集都不中断——睡前场景里暂停一会儿
         *   不该让定时失效。定时随播放器会话存续，离开播放器即作废
         * - [SleepTimerOption.END_OF_EPISODE]：本集播完不再连播、不循环（见 [onPlaybackEnded]）
         * - [SleepTimerOption.OFF]：取消
         *
         * 选中的档位同时写回 [Prefs.sleepTimerMinutes]，作为下次打开播放器的默认值。
         *
         * @param option 定时关闭档位
         */
        fun setSleepTimer(option: SleepTimerOption) {
            Prefs.sleepTimerMinutes = option.minutes
            sleepTimerJob?.cancel()
            sleepTimerJob = null
            stopAfterCurrentEpisode = false
            when {
                option == SleepTimerOption.END_OF_EPISODE -> {
                    stopAfterCurrentEpisode = true
                    _sleepTimer.update { SleepTimerState.EndOfEpisode }
                    logger.info { "Sleep timer: stop after current episode" }
                }

                option.isCountdown -> {
                    val durationMs = option.minutes * 60_000L
                    val deadline = now() + durationMs
                    _sleepTimer.update { SleepTimerState.Countdown(option, durationMs) }
                    logger.info { "Sleep timer: countdown ${option.minutes} min" }
                    sleepTimerJob =
                        viewModelScope.launch {
                            while (true) {
                                val remaining = deadline - now()
                                if (remaining <= 0L) break
                                _sleepTimer.update { SleepTimerState.Countdown(option, remaining) }
                                // 睡到下一秒或到点，以先到者为准：发布频率 1Hz，到点不迟于 1 秒
                                delay(minOf(remaining, SLEEP_TIMER_TICK_MS))
                            }
                            onSleepTimerExpired()
                        }
                }

                else -> {
                    _sleepTimer.update { SleepTimerState.Off }
                    logger.info { "Sleep timer: off" }
                }
            }
        }

        /** 倒计时到点：关掉定时，在播就暂停，并提示一句。 */
        private fun onSleepTimerExpired() {
            sleepTimerJob = null
            _sleepTimer.update { SleepTimerState.Off }
            if (playbackWanted) {
                pausePlayback()
                viewModelScope.launch { _uiEffect.emit(PlayerUiEffect.ShowToast(SLEEP_TIMER_EXPIRED_TOAST)) }
            } else {
                viewModelScope.launch {
                    _uiEffect.emit(
                        PlayerUiEffect.ShowToast(SLEEP_TIMER_EXPIRED_WHILE_PAUSED_TOAST),
                    )
                }
            }
            logger.info { "Sleep timer expired, wasPlaying=$playbackWanted" }
        }

        /**
         * 播放结束后的检查逻辑。
         *
         * 「播放全部」的队列进行中时只认队列：不看「播放结束动作」，连到队列末尾再退出播放器
         * （见 [continuePlayQueue]）。
         *
         * 否则根据 Prefs.actionAfterPlay 决定：暂停 / 播放下一集 / 退出 / 播放相关视频。
         */
        fun checkAndPlayNext() {
            if (videoInfoRepository.playQueue.value != null) {
                viewModelScope.launch { continuePlayQueue() }
                return
            }
            when (Prefs.actionAfterPlay) {
                dev.frost819.newbv.data.datastore.ActionAfterPlay.Pause -> return
                dev.frost819.newbv.data.datastore.ActionAfterPlay.Exit -> {
                    viewModelScope.launch { _uiEffect.emit(PlayerUiEffect.FinishActivity) }
                    return
                }
                dev.frost819.newbv.data.datastore.ActionAfterPlay.PlayRelated -> {
                    val firstRelated = videoInfoRepository.relatedVideos.value.firstOrNull()
                    if (firstRelated != null) {
                        startNextEpisodeCountdown(
                            NextPlayTarget.VideoItem(
                                VideoListItem(
                                    aid = firstRelated.aid,
                                    cid = firstRelated.cid,
                                    title = firstRelated.title,
                                ),
                            ),
                        )
                        return
                    }
                }
                dev.frost819.newbv.data.datastore.ActionAfterPlay.PlayNext -> { /* 继续执行 */ }
            }

            val nextTarget = findNextPlayTarget()
            if (nextTarget != null) {
                startNextEpisodeCountdown(nextTarget)
            } else {
                viewModelScope.launch { _uiEffect.emit(PlayerUiEffect.FinishActivity) }
            }
        }

        /**
         * 「播放全部」队列的连播：接列表里的后一项，队列末尾就是这次播放的末尾。
         *
         * 分页的收藏夹是边播边补的，找后一项之前先补一次：万一播得比补得快，别把还没补进来的下一页
         * 当成队列播完了。[VideoInfoRepository.extendPlayQueue] 只在快到底时才真的去取。
         */
        private suspend fun continuePlayQueue() {
            videoInfoRepository.extendPlayQueue(currentAid = _uiState.value.aid)
            val nextTarget = findNextPlayTarget()
            if (nextTarget != null) {
                startNextEpisodeCountdown(nextTarget)
            } else {
                _uiEffect.emit(PlayerUiEffect.FinishActivity)
            }
        }

        /**
         * 切换播放视频。
         *
         * 同步旧视频进度，更新 UI 状态，重新加载资源。
         * 通过 [videoSwitchEvent] 通知 UI 层协调弹幕/字幕重载。
         *
         * 播放列表项不一定带分集 ID（UGC 合集里的番剧分集就没有）。这类视频先按普通视频取流，
         * 详情回来后若发现是番剧分集，再按番剧接口重新取一次（见 [fetchPlayData]）。
         */
        fun playNewVideo(newVideo: VideoListItem) {
            // 旧视频的缓冲计时不能带到新视频上：新地址解析出来之前到点的话，会用旧候选去重播
            playbackWanted = false
            enterStartupPhase()
            videoPlayer?.pause()
            // 新视频未必还是番剧分集，上一个视频没取完的整季分集与片头片尾范围不再需要
            pgcEpisodesJob?.cancel()
            skipRangesJob?.cancel()
            skipRangesJob = null
            skipFlagsFor = null
            skipRangesKey = null
            introSkipDone = false
            outroSkipDone = false
            // 上一个视频的空降助手分段同理
            sponsorSegmentsJob?.cancel()
            sponsorSegmentsJob = null
            sponsorSegmentsKey = null
            sponsorSegmentsDone.clear()
            autoSkipTargetMs = 0L
            sponsorLastPositionMs = -1L

            val state = _uiState.value
            val shouldUpdateDetail = state.aid != newVideo.aid
            val shouldUpdateList = videoInfoRepository.videoList.value.none { it.aid == newVideo.aid }

            syncProgress(viewModelScope)

            // 清空旧视频状态，防止新视频加载失败时残留旧数据
            playData = null
            stopSeekerUpdater()
            stopDebugInfoUpdater()
            // 进度条也归零：新地址解析出来之前它显示的还是上一集的位置与时长，
            // 这时按左右键会拿上一集的时间轴去 seek 新视频
            _seekerState.value = SeekerState()

            _uiState.update {
                it.copy(
                    aid = newVideo.aid,
                    cid = newVideo.cid,
                    // 同一个视频内换分 P 时分集 ID 不变：分 P 列表项不带它，沿用当前值
                    epid = newVideo.epid ?: state.epid.takeIf { state.aid == newVideo.aid },
                    seasonId = newVideo.seasonId ?: 0,
                    title = newVideo.title,
                    // 作者信息立即取列表项携带值（相关视频卡片已有），详情加载完成后以详情为准覆盖；
                    // 缺失时置空而不是沿用，避免 UP 主页仍指向上一个视频的 UP 主
                    authorMid = newVideo.authorMid ?: 0L,
                    authorName = newVideo.authorName.orEmpty(),
                    lastPlayed = 0,
                    isBuffering = true,
                    playerState = PlayerState.Ready,
                    videoShot = null,
                    danmakuMask = null,
                    subtitleList = emptyList(),
                    subtitleData = emptyList(),
                    subtitleId = -1L,
                    availableQuality = emptyMap(),
                    availableVideoCodec = emptyList(),
                    availableAudio = emptyList(),
                    onlineWatching = "",
                    showPreviewTip = false,
                    showSkipToNextEp = false,
                    showBackToStart = false,
                    shortcutTipText = null,
                    // 章节与片头片尾范围属于上一集，等新视频的详情回来再填
                    viewPoints = emptyList(),
                    skipRanges = SkipRanges.EMPTY,
                    sponsorSegments = emptyList(),
                    sponsorSkipPrompt = null,
                    mediaProfileState =
                        MediaProfileState(
                            qualityId = Prefs.defaultQuality.code,
                            videoCodec = Prefs.defaultVideoCodec,
                            audio = Prefs.defaultAudio,
                        ),
                )
            }
            resetFallbackState()

            // 通知 UI 层重载弹幕/字幕（非阻塞，避免卡住 playNewVideo）
            viewModelScope.launch { _videoSwitchEvent.emit(VideoSwitchEvent(newVideo.aid, newVideo.cid)) }

            // 异步加载详情 + 历史进度（不阻塞取流）
            if (shouldUpdateDetail) {
                startVideoDetailLoad(newVideo.aid, playbackAlreadyRequested = true)
            }
            if (shouldUpdateList) {
                videoInfoRepository.updateVideoList(listOf(newVideo))
            }

            // 列表项自带分集 ID（或同一视频换分 P 时沿用当前的）时，现在就能取整季分集；
            // 身份要等详情才确定的，由上面的详情协程再触发
            loadPgcEpisodes()

            loadVideoWithResources()
        }

        /** 发送心跳（进度上报）。 */
        fun trySendHeartbeat() {
            syncProgress(scope = viewModelScope, updateLocal = false)
        }

        /**
         * 加载视频资源并开始播放。
         *
         * 弹幕、字幕、蒙版由界面层各自加载；进度条缩略图与分 P 等画面出来之后再取
         * （见 [loadAuxiliaryResourcesOnce]），不和首帧抢带宽。
         *
         * @param userInitiated 这次加载是否代表用户要播放。用户看不到的透明重载（取流途中补上了
         * 分集 ID，见 [playNewVideo]）传 `false`：沿用当前的播放意图，加载期间用户按过暂停的话，
         * 重载后仍停在首帧
         */
        fun loadVideoWithResources(userInitiated: Boolean = true) {
            // 发起加载即代表用户要播放；加载期间按了暂停（见 pausePlayback）则起播时停在首帧
            if (userInitiated) playbackWanted = true
            cancelBufferingSwitch()
            invalidatePendingProfileChange()
            // 上一次加载可能以错误收场（点了重试，或者番剧分集改走番剧接口重取）：
            // 错误框要换成缓冲态，否则画面在重新加载、界面上还挂着上一次的错误
            if (_uiState.value.playerState is PlayerState.Error) {
                _uiState.update { it.copy(playerState = PlayerState.Ready, isBuffering = true) }
            }

            val state = _uiState.value
            val aid = state.aid
            val cid = state.cid
            val epid = state.epid

            // 分段要赶在正片开始前到手（片头里的恰饭从第一秒就要跳），和取流同时发出；分 P 号还不知道时
            // 由 [loadVideoDetail] 在确定之后补上
            loadSponsorSegments()

            loadVideoJob?.cancel()
            loadVideoJob =
                viewModelScope.launch(ioDispatcher) {
                    try {
                        resolveUrlsAndPlay(aid, cid, epid ?: 0)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger.error(e) { "Loading video data error: $e" }
                        failPlayback(e.toPlaybackLoadErrorMessage())
                    }
                }
        }

        /**
         * 播放出错后重试：重新取播放地址，从出错时的位置续播。
         *
         * 出错的原因多数是暂时的（线路异常、网络抖动、风控），地址也可能已经过期，所以不沿用上次的
         * 播放数据。回退记录一并清空：解码回退把候选试遍之后报的错，重试时重新获得全部候选。
         * 还没出过画面时从头播。
         *
         * 播放器里装着别的视频时（切集后新地址还没解析出来就失败了），它的位置与进度条记录的都是
         * 上一个视频的，不能拿来当续播点：那样会把新视频定位到上一集的进度、甚至直接播完。
         * 这时沿用详情加载写进来的历史进度（还没被消费过），没有就从头播。
         */
        fun retryPlayback() {
            if (loadedVideo == _uiState.value.aid to _uiState.value.cid) {
                // 播放器出错后位置可能已不可靠，以进度条记录的为准（拖动时它会立即更新）
                val positionMs =
                    maxOf(videoPlayer?.currentPosition?.coerceAtLeast(0L) ?: 0L, _seekerState.value.currentTime)
                // 历史接口和 UiState 以秒保存进度，播放器 seek API 使用毫秒
                _uiState.update { it.copy(lastPlayed = (positionMs / 1000L).toInt()) }
            }
            resetFallbackState()
            loadVideoWithResources()
        }

        /**
         * 首帧出来之后再加载进度条缩略图与分 P 信息，同一个视频只加载一次。
         *
         * 这两样都不影响起播，却要和首帧抢带宽：缩略图是雪碧图，分 P 要给播放列表里每个视频各发一次
         * 请求。换画质、换线会重新经过 onPlay，按视频核对后才不会重复加载。
         */
        private fun loadAuxiliaryResourcesOnce() {
            val state = _uiState.value
            val video = state.aid to state.cid
            if (auxiliaryLoadedFor == video) return
            auxiliaryLoadedFor = video
            viewModelScope.launch { updateVideoShot() }
            viewModelScope.launch { updateVideoPages() }
            // 「播放全部」快播到已加载的末尾时，趁这一集还在播先把下一页补进来
            viewModelScope.launch { videoInfoRepository.extendPlayQueue(currentAid = state.aid) }
        }

        /** 更新播放速度。 */
        fun updatePlaySpeed(
            speed: Float? = null,
            forceUpdate: Boolean = false,
        ) {
            val currentSpeed = _uiState.value.playSpeed
            val targetSpeed = speed ?: currentSpeed
            if (!forceUpdate && currentSpeed == targetSpeed) return
            _uiState.update { it.copy(playSpeed = targetSpeed) }
            videoPlayer?.speed = targetSpeed
        }

        /**
         * 用户在菜单里选定倍速：立即应用，并记住它作为下次打开播放器的默认倍速。
         *
         * 只认预设档位：长按倍速这类临时值（如 3x）不改默认值。手势与快捷键走 [updatePlaySpeed]，不记。
         *
         * @param speed 选定的倍速
         */
        fun selectPlaySpeed(speed: Float) {
            updatePlaySpeed(speed)
            PlaySpeed.entries.find { it.speed == speed }?.let { Prefs.defaultPlaySpeed = it }
        }

        /** 更新宽高比。 */
        fun updateVideoAspectRatio(ratio: VideoAspectRatio) {
            _uiState.update { it.copy(aspectRatio = ratio) }
        }

        /** 切换循环播放。 */
        fun toggleLoop() {
            _uiState.update { it.copy(isLooping = !it.isLooping) }
        }

        /**
         * 更新媒体格式（画质/编码/音轨）。
         *
         * 如果当前正在播放，会暂停、重新解析 URL、恢复进度后继续播放。
         */
        fun updateMediaProfile(action: MediaProfileSettingAction) {
            val old = _uiState.value.mediaProfileState
            val new =
                when (action) {
                    is MediaProfileSettingAction.SetQuality ->
                        old.copy(
                            qualityId = action.qualityId,
                            videoCodec = codecForQuality(action.qualityId, old.videoCodec),
                        )
                    is MediaProfileSettingAction.SetVideoCodec -> old.copy(videoCodec = action.codec)
                    is MediaProfileSettingAction.SetAudio -> old.copy(audio = action.audio)
                }
            if (old == new) return

            // 用户手动切换，重置回退状态，避免误判为「已尝试」
            resetFallbackState()

            // 同步刷新该画质下的可用编码列表（编码菜单随画质联动）
            _uiState.update {
                it.copy(
                    mediaProfileState = new,
                    availableVideoCodec = codecsFor(new.qualityId),
                )
            }

            videoPlayer?.let { player ->
                // 解析地址在开启自动选源时要测速（挂起）：连选两档时慢的那一档可能后到，
                // 把用户后选的那一档盖掉。取消上一轮之外还要核对代次——被取消的请求仍可能返回
                val generation = ++profileGeneration
                profileJob?.cancel()
                profileJob =
                    viewModelScope.launch {
                        // 先解析地址（可能测速）再切换：解析期间旧流照常播放，不出现暂停空档
                        val mediaUrls = resolveMediaUrls(new.qualityId, new.videoCodec, new.audio, generation)
                        if (generation != profileGeneration) return@launch
                        if (mediaUrls == null) {
                            player.pause()
                            failPlayback("视频源解析失败，请稍后重试")
                            return@launch
                        }
                        // 暂停着换档，换完还停在暂停：沿用当前的播放意图
                        replayMedia(mediaUrls, player.currentPosition, startPlayback = playbackWanted)
                    }
            }
        }

        // ── 解码回退 ──────────────────────────────────────────────

        /**
         * 换到 [qualityId] 后应使用的编码。
         *
         * 原编码在新档位可用就保留；不可用时取本机可解码的首选编码——否则状态里会记着一个
         * 实际没在播的编码（典型场景：切到只有 AVC 的智能修复流时，原编码是 HEVC）。
         */
        private fun codecForQuality(
            qualityId: Int,
            current: VideoCodec,
        ): VideoCodec {
            if (current in codecsFor(qualityId)) return current
            val data = playData ?: return current
            return pickDecodableProfile(
                data = data.videosOnly(remaster = isRemaster(qualityId)),
                requestedQualityId = qualityId,
                preferredCodec = current,
                capabilityProvider = videoCapabilityProvider,
            )?.codec ?: current
        }

        /**
         * 清除回退状态（切集 / 手动切换媒体格式 / 重试时调用）。
         *
         * 视频编码回退与音轨回退都按「一次播放意图」计数，换片或换档后应重新获得机会。
         * 还在路上的回退一并作废：它解析完地址会拿旧视频的地址去重播，把刚切过去的新视频顶掉。
         */
        private fun resetFallbackState() {
            fallbackJob?.cancel()
            fallbackJob = null
            attemptedDecodeProfiles.clear()
            attemptedAudioFallbacks.clear()
        }

        /**
         * 用新的媒体地址在指定位置续播。
         *
         * 手动换档、编码/音轨回退、CDN 回退都走这里：进入缓冲态、清掉旧错误态都在此处完成，
         * 调用方不必再自己维护 `isBuffering`。
         *
         * @param urls 重新解析出的视频 / 音频地址
         * @param position 续播位置（毫秒），0 表示从头播放
         * @param startPlayback 重播后是否起播。自动回退（出错换线、解码回退）传当前的播放意图：
         * 用户暂停着的视频不能因为换了一条线路就被拉起来
         */
        private fun replayMedia(
            urls: MediaUrls,
            position: Long,
            startPlayback: Boolean = true,
        ) {
            val player = videoPlayer ?: return
            if (startPlayback) playbackWanted = true
            enterStartupPhase()
            // 不起播的重播直接落成暂停态：数据就绪后不会有 onPlay 来收转圈，暂停态才收得掉
            _uiState.update {
                it.copy(
                    playerState = if (startPlayback) PlayerState.Ready else PlayerState.Paused,
                    isBuffering = true,
                )
            }
            player.pause()
            player.setVideoEnhance(urls.videoEnhance)
            applyMediaHeaders(player)
            player.playUrl(urls.videoUrl, urls.audioUrl)
            player.prepare()
            if (position > 0) player.seekTo(position)
            if (startPlayback) player.start() else player.pause()
        }

        /**
         * 按地址来源下发拉流请求头，须在每次 [AbstractVideoPlayer.playUrl] 之前调用。
         *
         * Web 接口签发的地址必须带 Referer，App 接口签发的不能带（见 [MediaRequestHeaders]）。
         * 以地址实际的签发接口为准，而不是设置里的接口类型：App 接口模式下遇到 DRM 番剧会借用
         * Web 接口取流。还没拿到播放数据时按设置里的接口类型。
         */
        private fun applyMediaHeaders(player: AbstractVideoPlayer) {
            val signedBy = playData?.urlSignedBy ?: getApiType()
            player.setHeader(MediaRequestHeaders.of(PlayerConstants.getReferer(signedBy)))
        }

        /**
         * 处理「当前编码本机解码不了」：按候选顺序回退到下一个未尝试的组合并重播。
         *
         * 每次回退 toast 提示用户；候选组合（画质 × 编码）被穷尽后上报播放错误。
         * 由于每个组合只会被尝试一次（[attemptedDecodeProfiles] 去重），
         * 而候选空间有限，循环必然终止，无需额外次数上限。
         */
        private suspend fun handleDecodeUnsupported() {
            invalidatePendingProfileChange()
            val state = _uiState.value
            val current = state.mediaProfileState
            attemptedDecodeProfiles.add(profileKey(current.qualityId, current.videoCodec))

            val next = nextDecodeCandidate(current)
            if (next == null) {
                failPlayback("解码器不支持该视频")
                return
            }

            val qualityName = qualityDisplayName(next.quality)
            val codecName = next.codec.displayName
            _uiEffect.emit(PlayerUiEffect.ShowToast("当前编码不受支持，正在回退到 $qualityName · $codecName"))

            // 解析地址可能挂起（自动选源要测速）：期间切集、重试或手动换档都会让代次变化，
            // 过期的回退不能再拿旧视频的地址重播
            val generation = profileGeneration
            val urls = resolveMediaUrls(next.quality, next.codec, current.audio)
            val player =
                videoPlayer ?: run {
                    failPlayback("播放器未初始化")
                    return
                }
            if (generation != profileGeneration) return
            if (urls == null) {
                failPlayback("视频源解析失败")
                return
            }

            val position = player.currentPosition
            _uiState.update {
                it.copy(
                    mediaProfileState =
                        it.mediaProfileState.copy(
                            qualityId = next.quality,
                            videoCodec = next.codec,
                        ),
                    availableVideoCodec = codecsFor(next.quality),
                )
            }
            replayMedia(urls, position, startPlayback = playbackWanted)
        }

        /**
         * 处理「当前音轨本机解码不了」：回退到下一档未尝试的 AAC 音轨并从原位置续播。
         *
         * 触发来源是 [VideoPlayerListener.onAudioDecodeUnsupported]，典型场景是
         * Dolby Atmos / Hi-Res 的压缩帧超出设备解码器输入缓冲。每个音轨只会被尝试一次
         * （[attemptedAudioFallbacks] 去重），候选穷尽后上报播放错误。
         */
        private suspend fun handleAudioUnsupported() {
            invalidatePendingProfileChange()
            val current = _uiState.value.mediaProfileState
            attemptedAudioFallbacks.add(current.audio)

            val next =
                nextAudioCandidate(current.audio) ?: run {
                    failPlayback("音频解码失败，请在播放器菜单中切换音轨")
                    return
                }
            val player =
                videoPlayer ?: run {
                    failPlayback("播放器未初始化")
                    return
                }
            // 同 [handleDecodeUnsupported]：解析期间切集或换档，过期的回退作废
            val generation = profileGeneration
            val urls = resolveMediaUrls(current.qualityId, current.videoCodec, next)
            if (generation != profileGeneration) return
            if (urls == null) {
                failPlayback("视频源解析失败")
                return
            }

            _uiEffect.emit(PlayerUiEffect.ShowToast("当前音轨解码失败，已切换到 ${next.displayName}"))
            val position = player.currentPosition
            _uiState.update {
                it.copy(
                    mediaProfileState = it.mediaProfileState.copy(audio = next),
                )
            }
            replayMedia(urls, position, startPlayback = playbackWanted)
        }

        /**
         * 计算下一个可回退的音轨。
         *
         * 按 [AUDIO_FALLBACK_ORDER] 取第一个「未尝试过且服务端确实提供」的音轨；
         * `availableAudio` 尚未填充时（早期状态）退化为按编码顺序尝试。
         */
        private fun nextAudioCandidate(current: Audio): Audio? {
            val available = _uiState.value.availableAudio
            return AUDIO_FALLBACK_ORDER.firstOrNull { candidate ->
                candidate != current &&
                    candidate !in attemptedAudioFallbacks &&
                    (available.isEmpty() || candidate in available)
            }
        }

        /**
         * 计算下一个可回退的「画质 + 编码」组合。
         *
         * 优先返回本机判定可解码且未尝试过的组合；若能力判定认为全部不可解码，
         * 则退而求其次返回任意未尝试过的组合（能力判定可能因厂商实现而偏差）。
         */
        private fun nextDecodeCandidate(current: MediaProfileState): PlaybackCandidate? {
            val data = playData ?: return null
            // 解码回退一律回到普通流：修复流解不了时换它的另一个编码意义不大，普通档位更稳
            val qualities = orderQualities(data.regularVideos.map { it.quality }, Prefs.defaultQuality.code)
            val codecOrder =
                listOf(
                    Prefs.defaultVideoCodec,
                    VideoCodec.HEVC,
                    VideoCodec.AV1,
                    VideoCodec.AVC,
                    VideoCodec.DVH1,
                ).distinct()

            // 按画质序 × 编码序生成候选，排除当前项与已尝试项；
            // requireDecodable=true 时再排除本机判定不可解码的项
            fun filteredCandidates(requireDecodable: Boolean): List<PlaybackCandidate> =
                qualities.flatMap { quality ->
                    val available = codecsFor(quality).toSet()
                    codecOrder
                        .filter { it in available }
                        .mapNotNull { codec ->
                            if (quality == current.qualityId && codec == current.videoCodec) return@mapNotNull null
                            if (profileKey(quality, codec) in attemptedDecodeProfiles) return@mapNotNull null
                            if (requireDecodable) {
                                val track = trackFor(quality, codec) ?: return@mapNotNull null
                                val decodable =
                                    videoCapabilityProvider.isDecodable(
                                        VideoDecodeProfile(
                                            codec = codec,
                                            width = track.width,
                                            height = track.height,
                                            frameRate = track.frameRate.toFloatOrNull(),
                                            codecs = track.codecs,
                                        ),
                                    )
                                if (!decodable) return@mapNotNull null
                            }
                            PlaybackCandidate(quality, codec)
                        }
                }

            return filteredCandidates(requireDecodable = true).firstOrNull()
                ?: filteredCandidates(requireDecodable = false).firstOrNull()
        }

        /** 置播放错误状态。 */
        private fun failPlayback(message: String) {
            // 记下出错瞬间用户是否要播放：系统发起的重载（番剧分集改走番剧接口）靠它接回播放意图
            playbackWantedBeforeFailure = playbackWanted
            playbackWanted = false
            cancelBufferingSwitch()
            _uiState.update {
                it.copy(
                    playerState = PlayerState.Error(message),
                    isBuffering = false,
                )
            }
        }

        /**
         * 作废还没回来的换画质 / 换编码 / 换音轨。
         *
         * 换了视频，或者在它解析地址的途中走了另一条重播路径（解码回退、重新加载），
         * 它回来后再重播就把旧的档位盖到新的视频上。
         */
        private fun invalidatePendingProfileChange() {
            profileGeneration++
            profileJob?.cancel()
            profileJob = null
        }

        /** 「画质|编码」组合键。 */
        private fun profileKey(
            quality: Int,
            codec: VideoCodec,
        ): String = "$quality|${codec.name}"

        // ── 私有方法 ──────────────────────────────────────────────

        private suspend fun resolveUrlsAndPlay(
            aid: Long,
            cid: Long,
            epid: Int = 0,
        ) {
            try {
                val mediaUrls = fetchMediaUrls(aid, cid, epid)
                withContext(Dispatchers.Main) { executePlayback(mediaUrls) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.error(e) { "Failed to load media: ${e.message}" }
                throw IllegalStateException(e.message, e)
            }
        }

        private suspend fun fetchMediaUrls(
            aid: Long,
            cid: Long,
            epid: Int,
        ): MediaUrls {
            val config = loadPlaybackConfig(aid, cid, epid)
            return resolveMediaUrls(config.qn, config.codec, config.audio)
                ?: throw IllegalStateException("视频源解析失败")
        }

        private suspend fun loadPlaybackConfig(
            aid: Long,
            cid: Long,
            epid: Int = 0,
        ): PlaybackConfig {
            val apiType = getApiType()
            // 关掉「HDR 画质」：在取流结果入口就把 HDR / 杜比视界档去掉，后面的分辨率列表、
            // 默认选流、手动切换、解码回退拿到的都是同一份没有 HDR 的列表
            val playData =
                fetchPlayData(aid, cid, epid, apiType).let {
                    if (Prefs.hdrQualityEnabled) it else it.withoutHdr()
                }
            this.playData = playData

            // 智能修复流（qn=100）单列：它不是分辨率档位，混进画质表会被当成 1080P~1080P+ 之间的档位
            val hasRemaster = playData.remasterVideos.isNotEmpty()
            val resolutionMap =
                playData.regularVideos.associate { video ->
                    video.quality to Resolution.fromCode(video.quality).name
                } +
                    if (hasRemaster) {
                        mapOf(PlayUrlFlags.REMASTER_QUALITY to PlayUrlFlags.REMASTER_LABEL)
                    } else {
                        emptyMap<Int, String>()
                    }

            val availableAudioList =
                buildList {
                    addAll(playData.dashAudios.map { Audio.fromCode(it.codecId) })
                    playData.dolby?.let { add(Audio.fromCode(it.codecId)) }
                    playData.flac?.let { add(Audio.fromCode(it.codecId)) }
                }.distinct()

            val requestedQualityId =
                calculateTargetQuality(
                    resolutionMap.keys - PlayUrlFlags.REMASTER_QUALITY,
                    Prefs.defaultQuality.code,
                )
            // 能力感知选流：目标画质优先、逐档降级；同档按编码偏好，取第一个本机可解码的组合。
            // 智能修复优先：用户开启且修复流不超过「默认分辨率」时，在修复流里选可解码的组合
            val remasterCandidate = pickRemasterProfile(playData)
            val regularCandidate = pickProfile(requestedQualityId)
            val candidate = remasterCandidate ?: regularCandidate
            val targetQualityId = candidate?.quality ?: requestedQualityId
            val availableCodecs = codecsFor(targetQualityId)
            val targetCodec =
                candidate?.codec
                    ?: Prefs.defaultVideoCodec.takeIf { it in availableCodecs }
                    ?: availableCodecs.minByOrNull { it.ordinal }
            val targetAudio = calculateTargetAudio(availableAudioList, Prefs.defaultAudio)

            // 因设备解码能力而降档时提示用户实际使用的组合（服务端缺档不提示）。
            // 一律按普通档位计算：修复流的 qn 不是分辨率，拿来比大小没有意义
            decodeFallbackNotice(
                requestedQualityId = requestedQualityId,
                selected = regularCandidate,
                preferredCodec = Prefs.defaultVideoCodec,
                targetQualityCodecs = codecsFor(regularCandidate?.quality ?: requestedQualityId),
            )?.let { message ->
                viewModelScope.launch { _uiEffect.emit(PlayerUiEffect.ShowToast(message)) }
            }

            _uiState.update {
                it.copy(
                    availableQuality = resolutionMap,
                    availableVideoCodec = availableCodecs,
                    availableAudio = availableAudioList,
                    mediaProfileState =
                        it.mediaProfileState.copy(
                            qualityId = targetQualityId,
                            videoCodec = targetCodec ?: VideoCodec.AVC,
                            audio = targetAudio,
                        ),
                )
            }

            if (playData.needPay) startShowPreviewTipCountdown()

            return PlaybackConfig(qn = targetQualityId, codec = targetCodec, audio = targetAudio)
        }

        /**
         * 拉取播放数据。
         *
         * 有分集 ID（[epid]）就是番剧分集，取流走番剧接口。普通视频接口对 DRM 番剧不提供可用的流：
         * Web 端点返回 -404「啥都木有」，App 端点只给到 720P（见 [PlayUrlFlags.DRM_TECH_TYPE_WIDEVINE]）。
         * 非 DRM 番剧在普通视频接口上也能播，所以这个问题只在 DRM 番剧上暴露。
         *
         * 是不是番剧看 [epid]，不看 [PlayerUiState.fromSeason]：后者目前恒为 false，
         * 只决定进度上报的类型（番剧沿用按 aid / cid 上报，进度能正确记录）。
         *
         * 智能修复流按接口各走各的，都由 [VideoPlayRepository] 处理：番剧取流时请求它，普通视频取流
         * 不带标志位（见 [requestPlayData]）。拿到的修复流只影响分辨率列表里有没有「智能修复」
         * 这一项，不会被自动选中（见 [pickRemasterProfile]）。
         */
        private suspend fun fetchPlayData(
            aid: Long,
            cid: Long,
            epid: Int,
            apiType: ApiType,
        ): PlayData {
            // 倒计时里预取的那一份正好就是这个请求：直接用，不再打一次取流接口
            val prefetched = prefetchedPlayData
            prefetchedPlayData = null
            if (prefetched != null &&
                prefetched.request == PlayDataRequest(aid, cid, epid) &&
                prefetched.apiType == apiType
            ) {
                logger.info { "Use prefetched play data: [aid=$aid, cid=$cid, epid=$epid]" }
                return prefetched.data
            }
            return requestPlayData(PlayDataRequest(aid, cid, epid), apiType)
        }

        /**
         * 取流：有分集 ID 就是番剧分集，走番剧接口；否则走普通视频接口。
         *
         * 番剧分集在普通视频接口上拿不到完整清晰度（DRM 番剧在 Web 接口上直接 -404，
         * App 接口只给到 720P，见 [PlayUrlFlags.DRM_TECH_TYPE_WIDEVINE]）。
         *
         * 番剧取流始终请求智能修复流：要不要带标志位、被服务端拒绝后如何回退、App 接口下怎么补，
         * 都由 [VideoPlayRepository] 决定。普通视频取流不带标志位：App 接口在默认请求下就下发
         * 修复流，Web 接口则一律拒绝带标志位的请求（见 [VideoPlayRepository.getPlayData]）。
         */
        private suspend fun requestPlayData(
            request: PlayDataRequest,
            apiType: ApiType,
        ): PlayData =
            if (request.epid != 0) {
                videoPlayRepository.getPgcPlayData(
                    aid = request.aid,
                    cid = request.cid,
                    epid = request.epid,
                    preferCodec =
                        Prefs.defaultVideoCodec.let {
                            when (it) {
                                VideoCodec.AVC -> dev.frost819.newbv.biliapi.entity.CodeType.Code264
                                VideoCodec.HEVC -> dev.frost819.newbv.biliapi.entity.CodeType.Code265
                                VideoCodec.AV1 -> dev.frost819.newbv.biliapi.entity.CodeType.CodeAv1
                                else -> dev.frost819.newbv.biliapi.entity.CodeType.NoCode
                            }
                        },
                    preferApiType = apiType,
                    requestRemaster = true,
                )
            } else {
                videoPlayRepository.getPlayData(
                    aid = request.aid,
                    cid = request.cid,
                    preferApiType = apiType,
                )
            }

        private fun calculateTargetQuality(
            available: Set<Int>,
            default: Int,
        ): Int {
            if (available.contains(default)) return default
            val sorted = available.sorted()
            return sorted.findLast { it <= default } ?: sorted.firstOrNull() ?: 0
        }

        private fun calculateTargetAudio(
            available: List<Audio>,
            default: Audio,
        ): Audio {
            if (available.contains(default)) return default
            return when {
                default == Audio.ADolbyAtoms && available.contains(Audio.AHiRes) -> Audio.AHiRes
                default == Audio.AHiRes && available.contains(Audio.ADolbyAtoms) -> Audio.ADolbyAtoms
                available.contains(Audio.A192K) -> Audio.A192K
                available.contains(Audio.A132K) -> Audio.A132K
                available.contains(Audio.A64K) -> Audio.A64K
                else -> available.firstOrNull() ?: Audio.A132K
            }
        }

        /** 指定画质下的可用编码（对当前 [playData] 取，空播放数据返回空）。 */
        private fun codecsFor(qualityId: Int): List<VideoCodec> =
            playData?.let { collectCodecs(it, qualityId) } ?: emptyList()

        /** 查找指定画质 + 编码的 DASH 流（对当前 [playData] 取）。 */
        private fun trackFor(
            quality: Int,
            codec: VideoCodec,
        ): DashVideo? = playData?.let { findTrack(it, quality, codec) }

        /** 能力感知选流，只在普通流里选（对当前 [playData] 取）。 */
        private fun pickProfile(requestedQualityId: Int): PlaybackCandidate? =
            playData?.let {
                pickDecodableProfile(
                    data = it.videosOnly(remaster = false),
                    requestedQualityId = requestedQualityId,
                    preferredCodec = Prefs.defaultVideoCodec,
                    capabilityProvider = videoCapabilityProvider,
                )
            }

        /**
         * 在智能修复流里选本机可解码的组合，不满足条件时返回 null。
         *
         * 返回 null 的情况：视频没有当前账号可播放的修复流；用户没有开启「优先智能修复」；
         * 修复流分辨率超过用户的默认分辨率（见 [shouldPreferRemaster]）；修复流本机都解不了。
         */
        private fun pickRemasterProfile(data: PlayData): PlaybackCandidate? {
            val remaster = data.videosOnly(remaster = true)
            val tallest = remaster.dashVideos.maxByOrNull { it.height } ?: return null
            if (!shouldPreferRemaster(Prefs.preferRemaster, tallest.height, Prefs.defaultQuality.code)) {
                return null
            }
            return pickDecodableProfile(
                data = remaster,
                requestedQualityId = PlayUrlFlags.REMASTER_QUALITY,
                preferredCodec = Prefs.defaultVideoCodec,
                capabilityProvider = videoCapabilityProvider,
            )
        }

        /** 是否处于智能修复档位（qn 固定为 [PlayUrlFlags.REMASTER_QUALITY]）。 */
        private fun isRemaster(qualityId: Int): Boolean = qualityId == PlayUrlFlags.REMASTER_QUALITY

        private suspend fun resolveMediaUrls(
            qn: Int? = null,
            codec: VideoCodec? = null,
            audio: Audio? = null,
            generation: Int? = null,
        ): MediaUrls? {
            val data = playData ?: return null
            val state = _uiState.value
            val targetQn = qn ?: state.mediaProfileState.qualityId
            val targetCodec = codec ?: state.mediaProfileState.videoCodec
            val targetAudio = audio ?: state.mediaProfileState.audio

            // 智能修复流与普通流分属两个池子，兜底也不能串：否则选普通档位失败时会
            // 落到修复流上（按 qn 排序它排在 1080P 前面），选修复流失败时会落到普通流上
            val pool = data.videosOnly(remaster = isRemaster(targetQn)).dashVideos

            // 优先按目标画质 + 目标编码匹配（Web 用 codecs 串，App 退用 codecId），
            // 再退到同画质任意流，最后才在池内全局兜底。
            val foundVideo =
                pool.firstOrNull { it.quality == targetQn && trackMatchesCodec(it, targetCodec) }
                    ?: pool.firstOrNull { it.quality == targetQn }
                    ?: pool.firstOrNull()
                    ?: return null

            val videoUrls = mutableListOf<String?>()
            videoUrls.add(foundVideo.baseUrl)
            videoUrls.addAll(foundVideo.backUrl)

            val audioItem =
                data.dashAudios.find { it.codecId == targetAudio.code }
                    ?: data.dolby.takeIf { it?.codecId == targetAudio.code }
                    ?: data.flac.takeIf { it?.codecId == targetAudio.code }
                    ?: data.dashAudios.minByOrNull { it.codecId }

            val audioUrls = mutableListOf<String>()
            audioItem?.baseUrl?.let { audioUrls.add(it) }
            audioUrls.addAll(audioItem?.backUrl ?: emptyList())

            val videoCandidates = officialCdnCandidates(videoUrls.filterNotNull())
            val audioCandidates = officialCdnCandidates(audioUrls)

            // 开启自动选源时对候选测速排序（结果按 host 缓存），否则沿用原有顺序。
            // 视频与音频两路并发测速：先后各测一遍只是白等
            val (rankedVideo, rankedAudio) =
                if (Prefs.autoSelectCdn) {
                    coroutineScope {
                        val video = async { cdnSelector.rank(videoCandidates) }
                        val audio =
                            async {
                                if (audioCandidates.isEmpty()) audioCandidates else cdnSelector.rank(audioCandidates)
                            }
                        video.await() to audio.await()
                    }
                } else {
                    videoCandidates to audioCandidates
                }
            // 测速期间可能已经被更新的一轮换档取代：过期的结果一个字段都不能落，
            // 否则之后换线兜底会拿旧的候选去重播
            if (generation != null && generation != profileGeneration) return null

            videoCdnCandidates = rankedVideo
            audioCdnCandidates = rankedAudio
            cdnFallbackIndex = 0
            bufferingSwitchCount = 0

            val videoUrl = videoCdnCandidates.firstOrNull() ?: return null
            val audioUrl = audioCdnCandidates.firstOrNull()

            _uiState.update { it.copy(videoHeight = foundVideo.height, videoWidth = foundVideo.width) }
            // 这里可能跑在 IO 线程上（首次加载时），碰不得播放器：ExoPlayer 只允许在主线程访问。
            // 增强配置随地址一起带回去，由 [replayMedia] / [executePlayback] 在主线程下发
            currentVideoEnhance =
                resolveVideoEnhanceOptions(
                    Prefs.videoEnhanceMode,
                    foundVideo.width,
                    foundVideo.height,
                    foundVideo.codecs,
                )
            return MediaUrls(videoUrl, audioUrl, currentVideoEnhance)
        }

        /**
         * 用解析出的地址开始播放。
         *
         * 有断点续播进度时，在 `prepare()` 之后、起播之前就 seek 到续播点：
         * 播放器直接从续播点开始缓冲。原先要等第一帧渲染完（播放器的 onPlay 回调）才 seek，
         * 观众会先看到片头闪一下再跳走，还要多缓冲一遍开头。
         *
         * 加载期间用户按了暂停或离开了播放页（[playbackWanted] 为 false）时停在首帧、不起播：
         * 否则人已经不在播放页，缓冲一完成就在后台出声。
         *
         * @param mediaUrls 解析出的视频 / 音频地址。
         */
        internal fun executePlayback(mediaUrls: MediaUrls) {
            val player =
                videoPlayer ?: run {
                    logger.error { "VideoPlayer is not initialized!" }
                    return
                }
            enterStartupPhase()
            // 效果管线必须在 prepare() 之前建立，所以赶在 playUrl / prepare 之前下发
            player.setVideoEnhance(mediaUrls.videoEnhance)
            applyMediaHeaders(player)
            player.playUrl(mediaUrls.videoUrl, mediaUrls.audioUrl)
            player.prepare()
            loadedVideo = _uiState.value.aid to _uiState.value.cid
            // 历史接口和 UiState 以秒保存进度，播放器 seek API 使用毫秒
            val resumePositionMs = _uiState.value.lastPlayed.toLong() * 1000L
            if (resumePositionMs > 0) {
                player.seekTo(resumePositionMs)
                // 续播位置已经生效，onPlay 里不必再 seek 一次
                _uiState.update { it.copy(lastPlayed = 0) }
                showBackToStart()
            }
            if (playbackWanted) player.start() else player.pause()
        }

        private suspend fun updateVideoShot() {
            val state = _uiState.value
            runCatching {
                val shot =
                    videoPlayRepository.getVideoShot(
                        aid = state.aid,
                        cid = state.cid,
                        preferApiType = getApiType(),
                    )
                _uiState.update { it.copy(videoShot = shot) }
            }.onFailureExceptCancellation { logger.warn { "Load video shot failed: $it" } }
        }

        private suspend fun updateVideoPages() {
            // 队列进行中只给当前视频及其后几项补分 P，窗口随当前视频往后走
            videoInfoRepository.updateUgcPages(getApiType(), currentAid = _uiState.value.aid)
        }

        private fun syncProgress(
            scope: CoroutineScope,
            updateLocal: Boolean = true,
            isDetaching: Boolean = false,
        ) {
            val player = videoPlayer ?: return
            val state = _uiState.value
            // 新视频还没装进播放器：此刻的位置属于上一个视频，不能记到它名下
            if (loadedVideo != state.aid to state.cid) return
            val currentTime = (player.currentPosition.coerceAtLeast(0) / 1000).toInt()
            val totalTime = (player.duration.coerceAtLeast(0) / 1000).toInt()
            val reportTime =
                if (totalTime > 0 && currentTime >= totalTime) {
                    -1
                } else {
                    currentTime
                }

            if (updateLocal) {
                videoInfoRepository.updateHistory(reportTime, state.cid)
            }

            if (!Prefs.incognitoMode) {
                heartbeatJob?.cancel()
                heartbeatJob =
                    scope.launch(ioDispatcher) {
                        try {
                            if (isDetaching) {
                                withTimeout(PlayerConstants.HEARTBEAT_DETACH_TIMEOUT_MS) {
                                    uploadHistory(state, reportTime)
                                }
                            } else {
                                uploadHistory(state, reportTime)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            logger.warn { "Failed to upload history: $e" }
                        }
                    }
            }
        }

        private suspend fun uploadHistory(
            state: PlayerUiState,
            time: Int,
        ) {
            try {
                val apiType = getApiType()
                if (!state.fromSeason) {
                    videoPlayRepository.sendHeartbeat(
                        aid = state.aid,
                        cid = state.cid,
                        time = time,
                        preferApiType = apiType,
                    )
                } else {
                    videoPlayRepository.sendHeartbeat(
                        aid = state.aid,
                        cid = state.cid,
                        time = time,
                        type = HeartbeatVideoType.Season,
                        subType = state.subType,
                        epid = state.epid,
                        seasonId = state.seasonId,
                        preferApiType = apiType,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn { "Send heartbeat failed: $e" }
            }
        }

        /** 兜底：起播时没能提前 seek（比如 [executePlayback] 之外的起播路径）的话，在这里补上。 */
        private fun seekToLastPlayed() {
            // 历史接口和 UiState 以秒保存进度，播放器 seek API 使用毫秒。
            val time = _uiState.value.lastPlayed.toLong() * 1000L
            videoPlayer?.seekTo(time)
            showBackToStart()
        }

        /** 弹出「回到开头」提示，并在倒计时结束后自动收起。 */
        private fun showBackToStart() {
            _uiState.update { it.copy(showBackToStart = true) }
            backToStartCountdownJob?.cancel()
            backToStartCountdownJob =
                viewModelScope.launch {
                    delay(PlayerConstants.COUNTDOWN_DURATION_MS)
                    _uiState.update { it.copy(showBackToStart = false) }
                }
        }

        private fun startSeekerUpdater() {
            if (seekerUpdateJob?.isActive == true) return
            seekerUpdateJob =
                viewModelScope.launch(Dispatchers.Main) {
                    while (isActive) {
                        updateSeekerState()
                        delay(PlayerConstants.SEEKER_UPDATE_INTERVAL_MS)
                    }
                }
        }

        private fun stopSeekerUpdater() {
            seekerUpdateJob?.cancel()
            seekerUpdateJob = null
        }

        /**
         * 启动调试信息轮询（仅 [Prefs.showPlayerDebugInfo] 开启时）。
         *
         * 独立于 seekerUpdater，以 500ms 间隔运行，避免无谓开销。
         */
        private fun startDebugInfoUpdater() {
            if (!Prefs.showPlayerDebugInfo) return
            if (debugInfoUpdateJob?.isActive == true) return
            debugInfoUpdateJob =
                viewModelScope.launch(Dispatchers.Main) {
                    while (isActive) {
                        val player = videoPlayer ?: break
                        _seekerState.update { it.copy(debugInfo = player.debugInfo) }
                        delay(500)
                    }
                }
        }

        private fun stopDebugInfoUpdater() {
            debugInfoUpdateJob?.cancel()
            debugInfoUpdateJob = null
        }

        private fun updateSeekerState() {
            val player = videoPlayer ?: return
            val position = player.currentPosition.coerceAtLeast(0L)
            val duration = player.duration.coerceAtLeast(0L)
            _seekerState.update {
                it.copy(
                    totalDuration = duration,
                    currentTime = position,
                    bufferedPercentage = player.bufferedPercentage,
                )
            }
            // 跳过片头片尾跟着进度走：断点续播、换线重播等任何改变位置的路径都会经过这里
            val introOutroSkipped = evaluateSkipRanges(position)
            // 空降助手同理。片头片尾刚跳过的话位置马上要变，这一次不判：它的落点可能反而在片头里面，
            // 而片头已经记成「跳过」，剩下的部分就再也跳不掉了
            if (!introOutroSkipped) evaluateSponsorSegments(position, duration)
            // 投屏进度条按整秒跟着走（轮询是 100ms 一次，秒数没变就不发）；没有手机连着时不白拼 JSON
            val positionSec = position / 1000L
            if (castCommandBus.hasReportSubscribers && positionSec != lastCastPositionSec) {
                lastCastPositionSec = positionSec
                castCommandBus.report(CastReport.Progress(durationSec = duration / 1000L, positionSec = positionSec))
            }
        }

        /**
         * 启动播放页时钟。
         *
         * 时钟只精确到分钟，因此对齐到分钟边界唤醒：每分钟更新一次、到点立即翻牌，
         * 而不是每秒轮询。
         */
        private fun startClockUpdater() {
            clockUpdateJob?.cancel()
            clockUpdateJob =
                viewModelScope.launch(Dispatchers.Main) {
                    while (isActive) {
                        val now = Calendar.getInstance()
                        val clock = now.get(Calendar.HOUR_OF_DAY) to now.get(Calendar.MINUTE)
                        if (_uiState.value.clock != clock) {
                            _uiState.update { it.copy(clock = clock) }
                        }
                        delay(
                            PlayerConstants.clockRefreshDelayMs(
                                secondOfMinute = now.get(Calendar.SECOND),
                                millisecondOfSecond = now.get(Calendar.MILLISECOND),
                            ),
                        )
                    }
                }
        }

        /**
         * 过滤出官方 CDN 候选地址。
         *
         * 过滤掉 mcdn/szbdyd/IP 地址的 URL，优先使用官方 CDN；若全部被过滤则回退原列表。
         */
        private fun officialCdnCandidates(urls: List<String>): List<String> {
            val filtered =
                urls
                    .filter { !it.contains(".mcdn.bilivideo.") }
                    .filter { !it.contains(".szbdyd.com") }
                    .filter {
                        !Regex(
                            "^(https?://)?(\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}(:\\d{1,5})?)(/.*)?(\\?.*)?$",
                        ).matches(it)
                    }
            return filtered.ifEmpty { urls }
        }

        /**
         * 尝试切换到下一个候选 CDN 地址重播。
         *
         * 不受「自动选源」开关限制：开关只管候选的先后顺序，兜底始终可用。
         * 仅在仍有未尝试的候选时生效（已试过的下标不会再回来）。保留当前播放位置，
         * 切换成功返回 `true`，无候选可用返回 `false`（由调用方上报错误）。
         *
         * @param message 换线成功后的提示，报错回退与缓冲换线各自的措辞不同
         */
        private fun tryNextCdnFallback(message: String = CDN_ERROR_SWITCH_TOAST): Boolean {
            val player = videoPlayer ?: return false
            val nextIndex = cdnFallbackIndex + 1
            val videoUrl = videoCdnCandidates.getOrNull(nextIndex) ?: return false
            cdnFallbackIndex = nextIndex
            // 音频跟着换线：出错的也可能是音频那一路，一直停在第一个候选就永远换不掉它。
            // 音频候选通常比视频少，用完了就停在最后一个
            val audioUrl = audioCdnCandidates.getOrNull(minOf(nextIndex, audioCdnCandidates.lastIndex))
            val position = player.currentPosition
            logger.info { "CDN fallback #$nextIndex -> $videoUrl" }
            viewModelScope.launch {
                _uiEffect.emit(PlayerUiEffect.ShowToast(message))
            }
            // 换线不换轨道：沿用当前轨道的画质增强配置；暂停着的也不因为换线被拉起来
            replayMedia(
                MediaUrls(videoUrl = videoUrl, audioUrl = audioUrl, videoEnhance = currentVideoEnhance),
                position,
                startPlayback = playbackWanted,
            )
            return true
        }

        /** 是否还有没试过的候选 CDN。 */
        private fun hasRemainingCdnCandidate(): Boolean = cdnFallbackIndex + 1 < videoCdnCandidates.size

        /**
         * 起播后进入缓冲时，判断当前线路是不是不行、要不要换到下一个候选 CDN。
         *
         * 起播测速只取文件开头，之后吞吐掉下来时不会报错，只会表现为持续或反复缓冲（issue #339），
         * 所以除了报错回退之外还要看缓冲本身。换线兜底不看「自动选源」开关：那个开关只决定候选的
         * 先后顺序（测速排序），备用地址是取流接口一直会给的，线路出问题时换一条永远比直接报错强。
         * 两类正常缓冲不计入：起播阶段（还没出过画面）
         * 和用户拖动进度紧接着的那次。其余缓冲命中任一信号就换线：
         * - **持续缓冲**：单次缓冲超过 [PlayerConstants.BUFFERING_CDN_SWITCH_DELAY_MS] 仍未恢复；
         * - **反复缓冲**：[PlayerConstants.REBUFFER_WINDOW_MS] 内重新缓冲达到
         *   [PlayerConstants.REBUFFER_SWITCH_THRESHOLD] 次。
         *
         * 卡顿恢复要先缓冲 3 秒媒体，按此估算两个信号正好接上：吞吐掉到码率的四成以下时
         * 单次缓冲就超过 8 秒，走持续缓冲；四成到七成之间是十几秒一次的频繁卡顿，走反复缓冲；
         * 七成以上只是偶尔卡一下，不值得为换线重播付出重新起播的代价。
         */
        private fun evaluateBuffering() {
            if (bufferingSwitchCount >= PlayerConstants.MAX_BUFFERING_CDN_SWITCHES) return
            if (!hasRemainingCdnCandidate()) return

            if (seekRebufferExpected) {
                seekRebufferExpected = false
                seekRebufferGraceJob?.cancel()
            } else {
                val marker = Any()
                recentRebuffers += marker
                viewModelScope.launch {
                    delay(PlayerConstants.REBUFFER_WINDOW_MS)
                    recentRebuffers.remove(marker)
                }
                if (recentRebuffers.size >= PlayerConstants.REBUFFER_SWITCH_THRESHOLD) {
                    switchCdnForBuffering()
                    return
                }
            }
            scheduleBufferingCdnSwitch()
        }

        /**
         * 缓冲持续过久时换线。期间恢复播放（onPlay）、用户暂停、换源重播都会取消这个计时。
         *
         * 起播阶段的缓冲不计时：建连、拉首帧本来就慢，不算线路问题。
         */
        private fun scheduleBufferingCdnSwitch() {
            if (!playbackStarted) return
            if (bufferingSwitchJob?.isActive == true) return
            bufferingSwitchJob =
                viewModelScope.launch {
                    delay(PlayerConstants.BUFFERING_CDN_SWITCH_DELAY_MS)
                    // 接下来的换线重播会取消「上一个计时任务」，先把自己摘掉，别把自己取消了
                    bufferingSwitchJob = null
                    switchCdnForBuffering()
                }
        }

        /** 因为缓冲换线：此刻仍在缓冲、用户仍要播放才换，并计入本次换源的换线次数。 */
        private fun switchCdnForBuffering() {
            if (!playbackWanted || !_uiState.value.isBuffering) return
            if (tryNextCdnFallback(CDN_BUFFERING_SWITCH_TOAST)) bufferingSwitchCount++
        }

        /** 进入新一轮起播：换源后的缓冲从零开始观察，出画面之前的缓冲不计入换线判定。 */
        private fun enterStartupPhase() {
            cancelBufferingSwitch()
            recentRebuffers.clear()
            playbackStarted = false
        }

        private fun cancelBufferingSwitch() {
            bufferingSwitchJob?.cancel()
            bufferingSwitchJob = null
        }

        /**
         * 记录一次用户拖动进度：紧接着的那次缓冲是拖动造成的，不计入换线判定。
         *
         * 连续拖动几次会在几秒内制造多次缓冲，不排除的话会被误判成「反复缓冲」。
         * 拖到已缓冲的位置不会产生缓冲，所以标记只保留 [PlayerConstants.SEEK_REBUFFER_GRACE_MS]，
         * 过期作废，不会吞掉之后真正的卡顿。
         */
        private fun expectSeekRebuffer() {
            seekRebufferExpected = true
            seekRebufferGraceJob?.cancel()
            seekRebufferGraceJob =
                viewModelScope.launch {
                    delay(PlayerConstants.SEEK_REBUFFER_GRACE_MS)
                    seekRebufferExpected = false
                }
        }

        /**
         * 「下一集」的播放目标：播的是视频的分 P 且后面还有分 P 时是下一个分 P，否则是列表里的后一项。
         * 当前视频不在列表里、或它已经是最后一项时为 null。
         */
        private fun findNextPlayTarget(): NextPlayTarget? {
            val videoList = videoInfoRepository.videoList.value
            val position =
                playingPosition(videoList, aid = _uiState.value.aid, cid = _uiState.value.cid)
                    ?: return null

            val current = videoList[position.itemIndex]
            // pageIndex 为 -1 表示播的是视频本身而不是它的某个分 P：下一个是列表里的后一项，不是第一个分 P
            val nextPageIndex = position.pageIndex + 1
            if (position.pageIndex >= 0 && nextPageIndex < current.ugcPages.orEmpty().size) {
                return NextPlayTarget.UgcPage(current, current.ugcPages.orEmpty()[nextPageIndex])
            }
            val next = videoList.getOrNull(position.itemIndex + 1) ?: return null
            return NextPlayTarget.VideoItem(next)
        }

        /**
         * 「上一集」的播放目标：播的不是第一个分 P 时是同一个视频的上一个分 P，否则是列表里的前一项
         * （它带分 P 时落在最后一个分 P 上）。当前视频不在列表里、或它是第一项的第一个分 P 时为 null。
         */
        private fun findPreviousPlayTarget(): NextPlayTarget? {
            val videoList = videoInfoRepository.videoList.value
            val position =
                playingPosition(videoList, aid = _uiState.value.aid, cid = _uiState.value.cid)
                    ?: return null

            val current = videoList[position.itemIndex]
            if (position.pageIndex > 0) {
                return NextPlayTarget.UgcPage(current, current.ugcPages.orEmpty()[position.pageIndex - 1])
            }
            if (position.itemIndex == 0) return null
            val previous = videoList[position.itemIndex - 1]
            val lastPage = previous.ugcPages?.lastOrNull()
            return if (lastPage != null) {
                NextPlayTarget.UgcPage(previous, lastPage)
            } else {
                NextPlayTarget.VideoItem(previous)
            }
        }

        /**
         * 当前播放项在播放列表中的位置。
         *
         * @property itemIndex 列表项的下标
         * @property pageIndex 正在播的是这一项的第几个分 P；播的是视频本身时为 -1
         */
        private class PlayingPosition(
            val itemIndex: Int,
            val pageIndex: Int,
        )

        /**
         * 当前播放项在播放列表中的位置；不在列表里时为 null。
         *
         * 先按 cid 找，找不到再按 aid 找：老番的合集稿件与第 1 集共用一个 aid
         * （`【合集】葫芦兄弟` 的 P3 就是第 3 集），只按 aid 找会停在第 1 集上，
         * 第 3 集播完自动连播会接回第 2 集。cid 是每一集独有的，分 P 则在所属视频的 [VideoListItem.ugcPages] 里。
         *
         * @param videoList 播放列表
         * @param aid 当前视频 AV 号
         * @param cid 当前分 P 的 CID；尚未就绪（为 0）时不按它找，否则列表里 cid 同为 0 的其他视频会被当成当前视频
         */
        private fun playingPosition(
            videoList: List<VideoListItem>,
            aid: Long,
            cid: Long,
        ): PlayingPosition? {
            if (cid > 0L) {
                videoList.forEachIndexed { itemIndex, item ->
                    // 分 P 优先于视频自身：多 P 视频第 1 个分 P 的 cid 就是视频的 cid，
                    // 先认分 P，上下集才是在分 P 之间走
                    val pageIndex = item.ugcPages?.indexOfFirst { it.cid == cid } ?: -1
                    if (pageIndex != -1) return PlayingPosition(itemIndex, pageIndex)
                    if (item.cid == cid) return PlayingPosition(itemIndex, -1)
                }
            }
            val itemIndex = videoList.indexOfFirst { it.aid == aid }
            return if (itemIndex == -1) null else PlayingPosition(itemIndex, -1)
        }

        private fun startNextEpisodeCountdown(target: NextPlayTarget) {
            playNextCountdownJob?.cancel()
            // 倒计时这几秒正好够把下一集的地址取回来，到点切换时少等一个往返
            prefetchNextPlayData(target)
            playNextCountdownJob =
                viewModelScope.launch {
                    _uiState.update { it.copy(showSkipToNextEp = true) }
                    delay(PlayerConstants.COUNTDOWN_DURATION_MS)
                    playNextTarget(target)
                    _uiState.update { it.copy(showSkipToNextEp = false) }
                }
        }

        /**
         * 为马上要播的 [target] 预取播放数据。
         *
         * 用户按「下一集」时来不及预取，但自动连播有一段倒计时：这段时间里地址就能取回来，
         * 切换过去时不必再等取流接口。只在倒计时里发这一下：倒计时九成会走到头，
         * 而给每个看过的视频都多打一次取流接口只会白白增加风控的机会。
         *
         * 目标的分 P 还不知道时（列表项不带 cid）无从预取；取失败也不影响之后的正常取流。
         */
        private fun prefetchNextPlayData(target: NextPlayTarget) {
            val state = _uiState.value
            val request =
                when (target) {
                    is NextPlayTarget.UgcPage ->
                        if (target.parentVideo.aid == state.aid) {
                            // 同一个视频换分 P，番剧分集的身份不变
                            PlayDataRequest(target.parentVideo.aid, target.page.cid, state.epid ?: 0)
                        } else {
                            PlayDataRequest(target.parentVideo.aid, target.page.cid, 0)
                        }

                    is NextPlayTarget.VideoItem ->
                        PlayDataRequest(
                            aid = target.video.aid,
                            cid = target.video.cid,
                            // 与 playNewVideo 一致：列表项不带分集 ID、又是同一个视频时沿用当前的
                            epid =
                                target.video.epid ?: state.epid.takeIf { state.aid == target.video.aid }?.toInt()
                                    ?: 0,
                        )
                }
            if (request.aid <= 0L || request.cid <= 0L) return
            val apiType = getApiType()
            viewModelScope.launch {
                runCatching { requestPlayData(request, apiType) }
                    .onSuccess { prefetchedPlayData = PrefetchedPlayData(request, apiType, it) }
                    .onFailureExceptCancellation { logger.warn { "Failed to prefetch play data: $request" } }
            }
        }

        private fun startShowPreviewTipCountdown() {
            previewTipCountdownJob?.cancel()
            previewTipCountdownJob =
                viewModelScope.launch {
                    _uiState.update { it.copy(showPreviewTip = true) }
                    delay(PlayerConstants.COUNTDOWN_DURATION_MS)
                    _uiState.update { it.copy(showPreviewTip = false) }
                }
        }

        private fun playNextTarget(target: NextPlayTarget) {
            when (target) {
                is NextPlayTarget.UgcPage ->
                    playNewVideo(
                        VideoListItem(aid = target.parentVideo.aid, cid = target.page.cid, title = target.title),
                    )
                is NextPlayTarget.VideoItem ->
                    playNewVideo(
                        VideoListItem(
                            aid = target.video.aid,
                            cid = target.video.cid,
                            title = target.title,
                            epid = target.video.epid,
                            seasonId = target.video.seasonId,
                        ),
                    )
            }
        }

        /** 将 DataApiType 映射为 bili-api 的 ApiType。 */
        private fun getApiType(): ApiType = if (Prefs.apiType == DataApiType.App) ApiType.App else ApiType.Web

        private sealed interface NextPlayTarget {
            val title: String

            data class UgcPage(
                val parentVideo: VideoListItem,
                val page: VideoPage,
            ) : NextPlayTarget {
                override val title: String = page.title
            }

            data class VideoItem(
                val video: VideoListItem,
            ) : NextPlayTarget {
                override val title: String = video.title
            }
        }

        private data class PlaybackConfig(
            val qn: Int,
            val codec: VideoCodec?,
            val audio: Audio,
        )

        /** 一次取流请求：按这几个字段就能确定要的是哪一路流。 */
        private data class PlayDataRequest(
            val aid: Long,
            val cid: Long,
            val epid: Int,
        )

        /** 倒计时期间预取到的播放数据；用一次就作废。 */
        private data class PrefetchedPlayData(
            val request: PlayDataRequest,
            val apiType: ApiType,
            val data: PlayData,
        )

        /**
         * 解析出的视频 / 音频播放地址，以及这条视频轨道对应的画质增强配置。
         *
         * @property videoEnhance null 表示这条轨道不做增强
         */
        internal data class MediaUrls(
            val videoUrl: String,
            val audioUrl: String?,
            val videoEnhance: VideoEnhanceOptions?,
        )

        override fun onCleared() {
            // 退出页面时才真正释放播放器（进入详情等覆盖页面不会走到这里）
            detachPlayer()
            super.onCleared()
            // 不取消 detachedWorkScope：退出前的最后一次进度上报需要在 VM 清理后继续完成，由超时兜底
        }
    }

/**
 * 生成起播自动选流因设备解码能力受限而降档时的提示文案。
 *
 * 只在「服务端提供、但本机解不了」时提示：
 * - 画质：[requestedQualityId] 取自服务端可用画质，选中画质低于它说明目标画质因能力被放弃；
 * - 编码：偏好编码在选中画质下可选却未被选中，说明是能力限制而非服务端缺档。
 *
 * 服务端本身不提供的画质 / 编码不提示，避免把资源缺失误报成设备限制。
 *
 * @param requestedQualityId 服务端可用且最接近用户偏好的画质（qn）
 * @param selected 能力感知选流选中的组合；null 表示能力判定无可用组合（交由运行时回退提示）
 * @param preferredCodec 用户偏好的编码
 * @param targetQualityCodecs 选中画质下服务端提供的编码
 * @return 提示文案；无需提示时返回 null
 */
internal fun decodeFallbackNotice(
    requestedQualityId: Int,
    selected: PlaybackCandidate?,
    preferredCodec: VideoCodec,
    targetQualityCodecs: List<VideoCodec>,
): String? {
    if (selected == null) return null
    val qualityDowngraded = selected.quality < requestedQualityId
    val codecDowngraded = selected.codec != preferredCodec && preferredCodec in targetQualityCodecs
    if (!qualityDowngraded && !codecDowngraded) return null

    val unsupported =
        buildList {
            if (qualityDowngraded) add(qualityDisplayName(requestedQualityId))
            if (codecDowngraded) add(preferredCodec.displayName)
        }
    val actual =
        buildList {
            if (qualityDowngraded) add(qualityDisplayName(selected.quality))
            if (codecDowngraded) add(selected.codec.displayName)
        }
    return "当前设备不支持 ${unsupported.joinToString(" · ")}，已切换到 ${actual.joinToString(" · ")}"
}
