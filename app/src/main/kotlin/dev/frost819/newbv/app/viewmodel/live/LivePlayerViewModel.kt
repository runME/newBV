package dev.frost819.newbv.app.viewmodel.live

import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import com.kuaishou.akdanmaku.data.DanmakuItemData
import com.kuaishou.akdanmaku.ui.DanmakuPlayer
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.frost819.newbv.app.data.danmaku.DanmakuFilterRepository
import dev.frost819.newbv.app.ui.component.livecard.formatOnlineCount
import dev.frost819.newbv.app.ui.state.live.LivePlayerState
import dev.frost819.newbv.app.ui.state.live.LivePlayerUiState
import dev.frost819.newbv.app.util.VideoCapabilityProvider
import dev.frost819.newbv.app.util.VideoDecodeProfile
import dev.frost819.newbv.app.util.toPlaybackLoadErrorMessage
import dev.frost819.newbv.biliapi.http.entity.live.DanmakuEvent
import dev.frost819.newbv.biliapi.http.entity.live.LiveEvent
import dev.frost819.newbv.biliapi.http.entity.live.OnlineRankCountEvent
import dev.frost819.newbv.biliapi.http.entity.live.RoomInfoData
import dev.frost819.newbv.biliapi.http.entity.live.RoomInitData
import dev.frost819.newbv.biliapi.repositories.LivePlayInfo
import dev.frost819.newbv.biliapi.repositories.LivePlayLine
import dev.frost819.newbv.biliapi.repositories.LiveQuality
import dev.frost819.newbv.biliapi.repositories.LiveRepository
import dev.frost819.newbv.biliapi.websocket.LiveDataWebSocket
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.core.util.onFailureExceptCancellation
import dev.frost819.newbv.data.datastore.Prefs
import dev.frost819.newbv.data.datastore.VideoCodec
import dev.frost819.newbv.player.AbstractVideoPlayer
import dev.frost819.newbv.player.VideoPlayerListener
import dev.frost819.newbv.player.VideoPlayerOptions
import dev.frost819.newbv.player.impl.exo.ExoMediaPlayer
import dev.frost819.newbv.player.impl.exo.ExoPlayerFactory
import dev.frost819.newbv.player.isNetworkError
import dev.frost819.newbv.player.toPlaybackErrorMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import javax.inject.Inject

/** 直播间整轮加载、换画质/换线路时单个请求的超时（毫秒）。 */
private const val LOAD_TIMEOUT_MS = 15_000L

/**
 * 断流后自动重连的退避间隔（毫秒）：第 n 次重连前等这么久，用完还没恢复才报错。
 *
 * 直播的连接经常被 CDN 掐断（签名地址过期、节点抖动、主播推流中断重连）。以前一断就进错误态，
 * 要用户自己按重试；多数情况下重新进一次房就好了。
 */
private val RECOVERY_DELAYS_MS = longArrayOf(1_000L, 2_000L, 4_000L)

/** 自动重连的最大次数，界面显示「第 n 次」时用。 */
internal val LIVE_MAX_RECOVERY_ATTEMPTS = RECOVERY_DELAYS_MS.size

/** 流重新起播后稳定播放这么久，重连次数才清零；连着断的流不会无限重连。 */
private const val RECOVERY_STABLE_MS = 30_000L

/**
 * 直播播放器 ViewModel。
 *
 * 管理直播流加载、播放控制、WebSocket 弹幕连接。
 * 弹幕播放器实例由 [DanmakuViewModel] 创建并传入，本类仅负责发送直播弹幕数据。
 *
 * @see dev.frost819.newbv.app.viewmodel.player.DanmakuViewModel
 */
@HiltViewModel
class LivePlayerViewModel
    @Inject
    constructor(
        private val liveRepository: LiveRepository,
        private val exoPlayerFactory: ExoPlayerFactory,
        private val videoCapabilityProvider: VideoCapabilityProvider,
        private val danmakuFilterRepository: DanmakuFilterRepository,
    ) : ViewModel() {
        private val logger = Loggers.get("LivePlayerViewModel")

        var videoPlayer: AbstractVideoPlayer? by mutableStateOf(null)
            private set

        private var danmakuPlayer: DanmakuPlayer? = null

        private val _uiState = MutableStateFlow(LivePlayerUiState())
        val uiState: StateFlow<LivePlayerUiState> = _uiState.asStateFlow()

        /** 进行中的整轮加载（首次加载、刷新）。 */
        private var loadJob: Job? = null

        /** 进行中的换画质、换线路请求。 */
        private var reloadJob: Job? = null

        /** 整轮加载的代次，每开始一轮加一。 */
        private var loadGeneration = 0

        /**
         * 换画质、换线路的代次，每次换档加一。
         *
         * 连按画质或线路时，先发的慢请求可能后到。请求记住自己属于哪一代，
         * 到达时代次已经变了就整包丢弃；整轮加载期间换过档的话，加载结果也不再覆盖用户的选择。
         */
        private var reloadGeneration = 0
        private var wsJob: Job? = null
        private var roomInfoJob: Job? = null
        private var debugInfoJob: Job? = null
        private var danmakuIdCounter = 0L

        /**
         * 播放意图：用户要的是播放还是暂停。
         *
         * 不能拿 `player.isPlaying` 代替——重新缓冲时它恒为 false（见 AGENTS.md §11.10.11），
         * 按它判断的话缓冲期间按暂停会走成播放。
         */
        private var playbackWanted = true

        /**
         * 播放是在直播页失去前台时停下的，还没重新起播。
         *
         * 直播流没有「进度」：停一会儿播放器里的数据就落到直播窗口后面了，接着 start() 只会报错再重连。
         * 回到前台按播放时据此直接重新进房，见 [togglePlayPause]。
         */
        private var staleAfterBackground = false

        /** 这一轮断流已经重连过几次；稳定播放一段时间后清零。 */
        private var recoveryAttempts = 0
        private var recoveryJob: Job? = null
        private var stableJob: Job? = null

        private val _debugInfo = MutableStateFlow("")

        /** 调试信息，仅在 [Prefs.showPlayerDebugInfo] 开启时更新。 */
        val debugInfo: StateFlow<String> = _debugInfo.asStateFlow()

        /** 提成字段便于单测直接驱动回调；错误态统一由 [failPlayback] 写入。 */
        private val videoPlayerListener =
            object : VideoPlayerListener {
                override fun onError(error: Exception) {
                    logger.error(error) { "Live player error" }
                    if (isRecoverableLiveError((error as? PlaybackException)?.errorCode, error.isNetworkError())) {
                        scheduleRecovery("player error: ${error.message}")
                    } else {
                        failPlayback(error.toPlaybackErrorMessage())
                    }
                }

                override fun onVideoDecodeUnsupported() {
                    logger.error { "Live video decode unsupported: quality=${_uiState.value.currentQuality}" }
                    // 直播是单条流，无法换编码；提示用户切画质或线路自救
                    failPlayback("解码失败，请尝试切换画质或线路")
                }

                override fun onAudioDecodeUnsupported() {
                    logger.error { "Live audio decode unsupported: quality=${_uiState.value.currentQuality}" }
                    failPlayback("音频解码失败，请尝试切换线路")
                }

                override fun onReady() {
                    _uiState.update {
                        // 加载期间用户按过暂停的话停在首帧，不自己播起来
                        val state = if (playbackWanted) LivePlayerState.Playing else LivePlayerState.Paused
                        it.copy(playerState = state, isBuffering = false)
                    }
                }

                override fun onPlay() {
                    _uiState.update { it.copy(playerState = LivePlayerState.Playing) }
                }

                override fun onPause() {
                    // 出错后 ExoPlayer 会紧跟着回调 isPlaying=false，不能把错误态覆盖成暂停态
                    if (_uiState.value.playerState is LivePlayerState.Error) return
                    _uiState.update { it.copy(playerState = LivePlayerState.Paused) }
                }

                override fun onBuffering() {
                    _uiState.update { it.copy(isBuffering = true) }
                }

                override fun onEnd() {
                    // 直播流不会正常「播完」：不是 CDN 掐了连接，就是主播下播了。
                    // 重新进一次房，两种情况都有交代——下播了会拿到「主播暂时离开了」
                    scheduleRecovery("stream ended")
                }

                override fun onSeekBack(seekBackIncrementMs: Long) {}

                override fun onSeekForward(seekForwardIncrementMs: Long) {}
            }

        /**
         * 初始化直播间信息。
         */
        fun init(
            roomId: Long,
            title: String,
            cover: String,
        ) {
            _uiState.update {
                it.copy(
                    roomId = roomId,
                    title = title,
                    cover = cover,
                )
            }
        }

        /**
         * 初始化播放器。
         *
         * 不创建弹幕播放器，弹幕播放器由 [DanmakuViewModel] 管理，
         * 在 [loadLive] 时传入。
         *
         * 这里不再调 [dev.frost819.newbv.player.AbstractVideoPlayer.initPlayer]：
         * `ExoMediaPlayer` 构造时已经建好了底层播放器，再调一次会建出第二个并把它顶掉，
         * 第一个从未释放（经单例 BandwidthMeter 一直可达），每进一次直播间就漏掉一个
         * ExoPlayer 连同挂在它上面的监听器与这个 ViewModel。
         */
        fun initVideoPlayer(context: Context) {
            val options =
                VideoPlayerOptions(
                    userAgent = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36",
                    referer = "https://live.bilibili.com",
                )
            videoPlayer = exoPlayerFactory.create(context, options)
            videoPlayer?.setPlayerEventListener(videoPlayerListener)
            videoPlayer?.setOptions()
        }

        /**
         * 加载直播间。
         *
         * @param roomId 房间号
         * @param danmakuPlayer 弹幕播放器实例（由 DanmakuViewModel 提供）
         */
        fun loadLive(
            roomId: Long,
            danmakuPlayer: DanmakuPlayer? = null,
        ) {
            this.danmakuPlayer = danmakuPlayer
            // 账号云端屏蔽规则通常已在 App 启动时预热；这里兜底补拉，失败不阻塞直播
            danmakuFilterRepository.prefetch()
            loadLiveInternal(roomId)
        }

        /**
         * 刷新直播间。
         *
         * 重新拉取房间信息、直播流地址、重连 WebSocket。
         */
        fun refresh() {
            val roomId = _uiState.value.roomId
            if (roomId == 0L) return
            resetRecovery()
            wsJob?.cancel()
            stopDebugInfoUpdater()
            loadLiveInternal(roomId)
        }

        private fun loadLiveInternal(roomId: Long) {
            // 新一轮加载开始：上一轮加载、进行中的换画质/换线路全部作废
            loadJob?.cancel()
            reloadJob?.cancel()
            loadGeneration++
            reloadGeneration++
            val generation = loadGeneration
            val reloadGenerationAtStart = reloadGeneration

            loadJob =
                viewModelScope.launch {
                    _uiState.update {
                        it.copy(playerState = LivePlayerState.Loading, isBuffering = true, reconnectAttempt = 0)
                    }

                    runCatching {
                        val roomInit =
                            withTimeout(LOAD_TIMEOUT_MS) { liveRepository.getRoomInit(roomId.toInt()) }
                        val realRoomId = roomInit.roomId
                        _uiState.update { it.copy(realRoomId = realRoomId, liveStatus = roomInit.liveStatus) }
                        // 房间信息只管标题、分区和主播入口，和流地址互不依赖：单独去取，不挡在起播前面
                        loadRoomInfo(realRoomId, generation)

                        // 这一场选过就用这一场的选择，否则沿用上次在别的直播间选的
                        val requestedKey =
                            _uiState.value.currentQuality.takeIf { it > 0 } ?: Prefs.liveQuality
                        val playInfo =
                            withTimeout(LOAD_TIMEOUT_MS) {
                                liveRepository.getLivePlayInfo(realRoomId, requestedKey)
                            }
                        val line = resolveLine(playInfo, _uiState.value.currentLine)
                        if (line == null) {
                            failPlayback(noStreamMessage(roomInit))
                            return@launch
                        }

                        // 加载期间用户换过画质或线路：以用户的选择为准，这一轮只补齐房间信息和弹幕
                        if (reloadGeneration == reloadGenerationAtStart) {
                            _uiState.update {
                                val qualities = filterDecodableQualities(playInfo.qualities)
                                it.copy(
                                    availableQualities = qualities,
                                    currentQuality = resolveCurrentKey(qualities, playInfo.currentKey, requestedKey),
                                    availableLines = playInfo.lines,
                                    currentLine = line.order,
                                )
                            }
                            startPlayback(line.url)
                            resetRecoveryWhenStable()
                        }
                        danmakuPlayer?.start(null)
                        startDebugInfoUpdater()

                        connectDanmaku(realRoomId)
                    }.onFailureExceptCancellation { error ->
                        // 已被新一轮加载取代：不改状态，新一轮自己会给出结果
                        if (generation != loadGeneration) return@onFailureExceptCancellation
                        logger.error(error) { "Failed to load live" }
                        failPlayback(error.toPlaybackLoadErrorMessage())
                    }
                }
        }

        /** 置错误态并清掉缓冲标记（错误浮层优先于转圈，残留缓冲会让重连误判）。 */
        private fun failPlayback(message: String) {
            _uiState.update {
                it.copy(
                    playerState = LivePlayerState.Error(message),
                    isBuffering = false,
                    reconnectAttempt = 0,
                )
            }
        }

        /**
         * 接上直播弹幕：WebSocket 收实时弹幕，顺手拉一段历史弹幕铺底。
         *
         * @param withHistory 回到前台重连时传 `false`：进房时已经铺过一次，再铺一遍旧弹幕只是刷屏
         */
        private fun connectDanmaku(
            realRoomId: Int,
            withHistory: Boolean = true,
        ) {
            wsJob?.cancel()
            wsJob =
                viewModelScope.launch(Dispatchers.IO) {
                    try {
                        LiveDataWebSocket.connectLiveEvent(realRoomId).collect { event ->
                            handleLiveEvent(event)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger.error(e) { "WebSocket error" }
                    }
                }

            if (!withHistory) return
            viewModelScope.launch {
                runCatching {
                    dev.frost819.newbv.biliapi.http.BiliLiveHttpApi
                        .getLiveDanmuHistory(realRoomId)
                        .data
                }.onSuccess { history ->
                    history?.room?.forEach { item ->
                        sendDanmaku(item.text, item.uid)
                    }
                }
            }
        }

        /**
         * 取房间信息，补全标题、分区、在线人数和主播入口。
         *
         * 和取流地址并行。拿不到不影响看直播：记一条日志，界面继续用进房时带进来的标题和封面。
         *
         * @param realRoomId 真实房间号
         * @param generation 发起时的整轮加载代次，回来时已经换代就丢弃
         */
        private fun loadRoomInfo(
            realRoomId: Int,
            generation: Int,
        ) {
            roomInfoJob?.cancel()
            roomInfoJob =
                viewModelScope.launch {
                    val roomInfo =
                        runCatching {
                            withTimeout(LOAD_TIMEOUT_MS) { liveRepository.getRoomInfo(realRoomId) }
                        }.onFailureExceptCancellation { error ->
                            logger.warn(error) { "Failed to fetch room info: $realRoomId" }
                        }.getOrNull()
                            ?: return@launch
                    // /room/v1/Room/get_info 不含 uname/face，需再查用户卡片补全主播名称与头像
                    val anchorCard =
                        runCatching {
                            withTimeout(LOAD_TIMEOUT_MS) { liveRepository.getAnchorCard(roomInfo.uid) }
                        }.onFailureExceptCancellation { error ->
                            logger.warn(error) { "Failed to fetch anchor card: uid=${roomInfo.uid}" }
                        }.getOrNull()
                    if (generation != loadGeneration) return@launch
                    _uiState.update {
                        it.withRoomInfo(
                            roomInfo = roomInfo,
                            anchorName = anchorCard?.name ?: "",
                            anchorFace = anchorCard?.face ?: "",
                        )
                    }
                }
        }

        /**
         * 用新地址起播。加载期间用户按过暂停的话停在首帧，不自己播起来。
         *
         * @param url 流地址
         */
        private fun startPlayback(url: String) {
            videoPlayer?.playUrl(url)
            videoPlayer?.prepare()
            if (playbackWanted) videoPlayer?.start()
        }

        /**
         * 启动调试信息轮询（仅 [Prefs.showPlayerDebugInfo] 开启时）。
         *
         * 以 500ms 间隔从播放器读取属性，组合成 debug 字符串。
         * 设置关闭时不启动，避免无谓开销。
         *
         * 读取的 Media3 播放器属性属于 `UnstableApi`，需使用 `androidx.annotation.OptIn`（`kotlin.OptIn` 对它无效）。
         */
        @OptIn(UnstableApi::class)
        private fun startDebugInfoUpdater() {
            if (!Prefs.showPlayerDebugInfo) return
            if (debugInfoJob?.isActive == true) return
            debugInfoJob =
                viewModelScope.launch(Dispatchers.Main) {
                    while (isActive) {
                        val player = videoPlayer as? ExoMediaPlayer ?: break
                        val state = _uiState.value
                        _debugInfo.value =
                            buildString {
                                appendLine("player: ${androidx.media3.common.MediaLibraryInfo.VERSION_SLASHY}")
                                appendLine("state: ${state.playerState}")
                                appendLine("stream: ${player.streamProtocol}")
                                val qnDesc =
                                    state.availableQualities
                                        .firstOrNull { it.key == state.currentQuality }
                                        ?.displayDesc
                                appendLine("quality: ${qnDesc ?: "?"}(${state.currentQuality})")
                                appendLine("line: ${state.currentLine}/${state.availableLines.size}")
                                appendLine("roomId: ${state.realRoomId}")
                                appendLine("resolution: ${player.videoWidth} x ${player.videoHeight}")
                                appendLine("buffered: ${player.bufferedPercentage}%")
                                appendLine("video: ${player.mPlayer?.videoFormat?.sampleMimeType ?: "null"}")
                                val audioCodec = player.mPlayer?.audioFormat?.sampleMimeType ?: "null"
                                appendLine("audio: $audioCodec (${player.audioRendererName})")
                            }.trimEnd()
                        delay(500)
                    }
                }
        }

        private fun stopDebugInfoUpdater() {
            debugInfoJob?.cancel()
            debugInfoJob = null
        }

        /**
         * 处理直播弹幕事件。
         *
         * WebSocket 回调运行在 IO 线程，需切换到主线程操作弹幕播放器。
         * `internal` 供单元测试直接驱动事件（生产环境只由 WebSocket 调用）。
         */
        internal fun handleLiveEvent(event: LiveEvent) {
            viewModelScope.launch(Dispatchers.Main.immediate) {
                when (event) {
                    is DanmakuEvent -> {
                        sendDanmaku(event.content, event.mid, event.mode, event.color)
                    }
                    is OnlineRankCountEvent -> {
                        _uiState.update {
                            it.copy(onlineCount = formatOnlineCount(event.count))
                        }
                    }
                    else -> {}
                }
            }
        }

        /** 将直播弹幕送入引擎，先套用账号云端屏蔽规则；mode 4/5 显示为底部/顶部，其余滚动。 */
        private fun sendDanmaku(
            content: String,
            mid: Long,
            mode: Int = 1,
            textColor: Int = 0xFFFFFF,
        ) {
            if (danmakuFilterRepository.shouldDropLive(content = content, mid = mid)) return
            val data =
                buildLiveDanmakuData(
                    danmakuId = danmakuIdCounter++,
                    content = content,
                    mid = mid,
                    mode = mode,
                    textColor = textColor,
                    position = danmakuPlayer?.getCurrentTimeMs() ?: 0,
                )
            danmakuPlayer?.send(data)
        }

        /**
         * 构造直播弹幕渲染数据（mode 4/5 → 底部/顶部，其余滚动）。
         *
         * 独立为纯函数便于单测验证 mode/color 透传，避免依赖弹幕引擎。
         */
        internal fun buildLiveDanmakuData(
            danmakuId: Long,
            content: String,
            mid: Long,
            mode: Int,
            textColor: Int,
            position: Long,
        ): DanmakuItemData =
            DanmakuItemData(
                danmakuId = danmakuId,
                position = position,
                content = content,
                mode =
                    when (mode) {
                        4 -> DanmakuItemData.DANMAKU_MODE_CENTER_BOTTOM
                        5 -> DanmakuItemData.DANMAKU_MODE_CENTER_TOP
                        else -> DanmakuItemData.DANMAKU_MODE_ROLLING
                    },
                textSize = 25,
                textColor = textColor,
                score = 0,
                danmakuStyle = 0,
                rank = 0,
                userId = mid,
            )

        /**
         * 播放/暂停切换。
         */
        fun togglePlayPause() {
            val player = videoPlayer ?: return
            when (_uiState.value.playerState) {
                // 流已经断了：这时不管按的是播放还是暂停，要的都是「重新进房」
                is LivePlayerState.Error, LivePlayerState.Ended -> {
                    playbackWanted = true
                    refresh()
                    return
                }

                else -> {}
            }
            if (playbackWanted) {
                playbackWanted = false
                player.pause()
                if (_uiState.value.playerState !is LivePlayerState.Error) {
                    _uiState.update { it.copy(playerState = LivePlayerState.Paused) }
                }
            } else {
                playbackWanted = true
                if (staleAfterBackground) {
                    // 后台停过的流已经落到直播窗口后面，接着播只会报错再重连：直接重新进房接到最新的流上
                    staleAfterBackground = false
                    refresh()
                    return
                }
                player.start()
            }
        }

        /**
         * 直播页失去前台（切到后台、被别的页面盖住）时调用。
         *
         * 暂停播放并断开弹幕 WebSocket：不然声音在后台照常出、弹幕连接白耗流量，还会被服务端按空闲踢掉。
         * 回到前台后由用户按播放，见 [onPlayerPageActive] 与 [togglePlayPause]。
         */
        fun onPlayerPageInactive() {
            playbackWanted = false
            // 播放器里装着的流离开窗口后再按播放就接不上了，不管离开前是暂停着还是在播
            if (_uiState.value.playerState !is LivePlayerState.Error) staleAfterBackground = true
            // 后台不再自动重连：重连成功的流没人看，只会白耗流量
            recoveryJob?.cancel()
            videoPlayer?.pause()
            if (_uiState.value.playerState !is LivePlayerState.Error) {
                _uiState.update { it.copy(playerState = LivePlayerState.Paused, isBuffering = false) }
            }
            wsJob?.cancel()
        }

        /**
         * 直播页回到前台时调用：先把弹幕接回来，起播留给用户按播放。
         *
         * 不在这里直接起播，和点播页的行为一致（AGENTS.md §11.10.11）：人回来了不等于要继续看。
         */
        fun onPlayerPageActive() {
            val realRoomId = _uiState.value.realRoomId
            if (realRoomId == 0 || _uiState.value.playerState is LivePlayerState.Error) return
            connectDanmaku(realRoomId, withHistory = false)
        }

        /**
         * 切换画质。
         *
         * 切换后线路重置为第一条（档位变化会导致可用线路集合变化）。
         *
         * @param key 目标画质档位标识（[LiveQuality.key]）
         */
        fun changeQuality(key: Int) {
            // 记住这次的选择：进别的直播间沿用，这台电视的带宽不会因为换了个房间就变
            Prefs.liveQuality = key
            resetRecovery()
            _uiState.update { it.copy(currentQuality = key, currentLine = 0) }
            reloadAndPlay(key)
        }

        /**
         * 手动切换线路。
         *
         * 重新请求直播流信息以刷新签名 URL（signed URL 会过期），再按 [order] 播放。
         * 若服务端返回的线路数变化导致 [order] 越界，则回退到第一条线路。
         *
         * @param order 目标线路序号（从 1 开始）
         */
        fun changeLine(order: Int) {
            resetRecovery()
            _uiState.update { it.copy(currentLine = order) }
            reloadAndPlay(_uiState.value.currentQuality)
        }

        /**
         * 重新拉取直播流信息并播放当前选中的线路。
         *
         * @param key 目标画质档位标识（[LiveQuality.key]，0 = 自动）
         * @param recovering 是不是断流后的自动重连：失败时接着退避重试，而不是直接报错
         */
        private fun reloadAndPlay(
            key: Int,
            recovering: Boolean = false,
        ) {
            val realRoomId = _uiState.value.realRoomId
            if (realRoomId == 0) return

            // 取消上一个请求，并让它的结果作废：连按时只有最后选中的那次会播放
            reloadGeneration++
            val generation = reloadGeneration
            reloadJob?.cancel()
            reloadJob =
                viewModelScope.launch {
                    // 换档/换线路期间进入加载态并清掉旧错误，避免错误浮层压住新的加载状态
                    _uiState.update {
                        it.copy(
                            playerState = LivePlayerState.Loading,
                            isBuffering = true,
                            reconnectAttempt = if (recovering) it.reconnectAttempt else 0,
                        )
                    }
                    runCatching {
                        // 断流后的重连先看一眼房间状态：主播已经下播的话直接说明，不再一遍遍重连
                        var roomInit: RoomInitData? = null
                        if (recovering) {
                            val init = withTimeout(LOAD_TIMEOUT_MS) { liveRepository.getRoomInit(roomForInit()) }
                            _uiState.update { it.copy(realRoomId = init.roomId, liveStatus = init.liveStatus) }
                            if (init.liveStatus == 0) {
                                failPlayback(noStreamMessage(init))
                                return@runCatching
                            }
                            roomInit = init
                        }
                        val playInfo = withTimeout(LOAD_TIMEOUT_MS) { liveRepository.getLivePlayInfo(realRoomId, key) }
                        // 已被后一次换档/换线路或刷新取代：这次的结果作废
                        if (generation != reloadGeneration) return@runCatching
                        val line = resolveLine(playInfo, _uiState.value.currentLine)
                        if (line == null) {
                            val message = roomInit?.let(::noStreamMessage) ?: "获取直播流地址失败"
                            if (recovering) {
                                // 房间在播却拿不到流（推流还没接上）：交给失败分支按退避接着重试
                                throw IllegalStateException(message)
                            }
                            failPlayback(message)
                            return@runCatching
                        }
                        _uiState.update {
                            // 响应未下发画质时保留既有列表；否则以过滤结果为准，避免残留已判定不可解的 HDR 档
                            val qualities =
                                if (playInfo.qualities.isEmpty()) {
                                    it.availableQualities
                                } else {
                                    filterDecodableQualities(playInfo.qualities)
                                }
                            it.copy(
                                availableQualities = qualities,
                                currentQuality = resolveCurrentKey(qualities, playInfo.currentKey, key),
                                availableLines = playInfo.lines,
                                currentLine = line.order,
                                reconnectAttempt = 0,
                            )
                        }
                        startPlayback(line.url)
                        resetRecoveryWhenStable()
                    }.onFailureExceptCancellation { error ->
                        if (generation != reloadGeneration) return@onFailureExceptCancellation
                        if (recovering) {
                            logger.warn(error) { "Live recovery reload failed" }
                            scheduleRecovery("reload failed")
                        } else {
                            logger.error(error) { "Failed to reload live stream" }
                            failPlayback(error.toPlaybackLoadErrorMessage())
                        }
                    }
                }
        }

        /**
         * 断流后的自动恢复：等一个退避间隔后重新进房，次数用完才报错。
         *
         * @param reason 断流的原因，只进日志
         */
        private fun scheduleRecovery(reason: String) {
            stableJob?.cancel()
            if (recoveryAttempts >= RECOVERY_DELAYS_MS.size) {
                logger.warn { "Live recovery gave up after $recoveryAttempts attempts ($reason)" }
                recoveryAttempts = 0
                failPlayback("连接中断，请检查网络或切换线路")
                return
            }
            val attempt = recoveryAttempts++
            logger.info {
                "Live stream interrupted ($reason), reconnecting in ${RECOVERY_DELAYS_MS[attempt]}ms " +
                    "(${attempt + 1}/${RECOVERY_DELAYS_MS.size})"
            }
            _uiState.update {
                it.copy(playerState = LivePlayerState.Loading, isBuffering = true, reconnectAttempt = attempt + 1)
            }
            recoveryJob?.cancel()
            recoveryJob =
                viewModelScope.launch {
                    delay(RECOVERY_DELAYS_MS[attempt])
                    reloadAndPlay(_uiState.value.currentQuality, recovering = true)
                }
        }

        /** 流重新起播了：稳定播放 [RECOVERY_STABLE_MS] 之后才把重连次数清零。 */
        private fun resetRecoveryWhenStable() {
            stableJob?.cancel()
            if (recoveryAttempts == 0) return
            stableJob =
                viewModelScope.launch {
                    delay(RECOVERY_STABLE_MS)
                    recoveryAttempts = 0
                }
        }

        /** 用户自己动手（刷新、换画质、换线路）或离开直播间：重连从头算。 */
        private fun resetRecovery() {
            recoveryJob?.cancel()
            stableJob?.cancel()
            recoveryAttempts = 0
            _uiState.update { it.copy(reconnectAttempt = 0) }
        }

        /** 查房间状态用的房间号：优先用真实房间号，还没拿到时用进房时的那个。 */
        private fun roomForInit(): Int = _uiState.value.realRoomId.takeIf { it != 0 } ?: _uiState.value.roomId.toInt()

        /** 隐藏本机无法解码的 HDR 档（SDR 始终保留），避免选中后播放失败。 */
        private fun filterDecodableQualities(qualities: List<LiveQuality>): List<LiveQuality> =
            qualities.filter { quality ->
                if (!quality.isHdr) return@filter true
                val decodable = videoCapabilityProvider.isDecodable(quality.toDecodeProfile())
                if (!decodable) {
                    logger.info { "HDR quality ${quality.key}(${quality.displayDesc}) filtered: not decodable" }
                }
                decodable
            }

        /** 档位被能力过滤或服务端降级移除时回退到首项，保证选中态与请求 key 有效。 */
        private fun resolveCurrentKey(
            qualities: List<LiveQuality>,
            currentKey: Int,
            fallbackKey: Int,
        ): Int =
            currentKey.takeIf { k -> k > 0 && qualities.any { it.key == k } }
                ?: qualities.firstOrNull()?.key
                ?: fallbackKey

        /** 从 HDR 档的解码提示构造 [VideoDecodeProfile]；dvh1/dvhe 为杜比视界。 */
        private fun LiveQuality.toDecodeProfile(): VideoDecodeProfile {
            val codec =
                when {
                    codecs?.startsWith("dvh1") == true || codecs?.startsWith("dvhe") == true -> VideoCodec.DVH1
                    codecName?.contains("hevc") == true -> VideoCodec.HEVC
                    codecName?.contains("av1") == true -> VideoCodec.AV1
                    else -> VideoCodec.AVC
                }
            return VideoDecodeProfile(
                codec = codec,
                width = width,
                height = height,
                frameRate = null,
                codecs = codecs,
            )
        }

        /**
         * 按线路序号解析目标线路；序号越界时回退到第一条。
         *
         * @param playInfo 直播流信息
         * @param preferredOrder 期望的线路序号（从 1 开始），0 表示默认第一条
         */
        private fun resolveLine(
            playInfo: LivePlayInfo,
            preferredOrder: Int,
        ): LivePlayLine? =
            if (playInfo.lines.isEmpty()) {
                null
            } else {
                playInfo.lines.firstOrNull { it.order == preferredOrder } ?: playInfo.lines.first()
            }

        /**
         * 释放播放器资源。
         *
         * 弹幕播放器由 [DanmakuViewModel] 管理释放，此处不释放。
         */
        fun detachPlayer() {
            resetRecovery()
            staleAfterBackground = false
            roomInfoJob?.cancel()
            loadJob?.cancel()
            reloadJob?.cancel()
            wsJob?.cancel()
            stopDebugInfoUpdater()
            videoPlayer?.release()
            videoPlayer = null
            danmakuPlayer = null
        }

        override fun onCleared() {
            super.onCleared()
            detachPlayer()
        }
    }

/**
 * 播放器报的错里，重新进房可能自愈的那些。
 *
 * 网络类（含地址过期、节点返回坏数据，见 [isNetworkError]），以及暂停太久落后于直播窗口——
 * 后者不在网络类错误码里，但重新进房就能回到窗口内。解码、音频管线的错误换地址没用，不在此列。
 *
 * @param errorCode media3 错误码；不是 [PlaybackException] 时传 null
 * @param isNetworkError 这个错误是不是网络类
 */
internal fun isRecoverableLiveError(
    errorCode: Int?,
    isNetworkError: Boolean,
): Boolean = errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW || isNetworkError

/**
 * 拿不到流地址时按房间状态给出原因。
 *
 * 一律报「获取直播流地址失败」的话，主播没开播和出了故障分不开。
 *
 * @param roomInit 进房接口返回的房间状态
 */
internal fun noStreamMessage(roomInit: RoomInitData): String =
    when {
        roomInit.isLocked -> "直播间已被封禁"
        roomInit.isHidden -> "直播间已被隐藏"
        roomInit.encrypted && !roomInit.pwdVerified -> "直播间需要房主密码，暂不支持观看"
        roomInit.liveStatus == 0 -> "主播暂时离开了，稍后再来看看"
        else -> "获取直播流地址失败"
    }

/**
 * 将直播间信息合并进 UI 状态。
 *
 * 标题/封面缺失时保留进入页面时路由带来的值；主播信息用于控制条上的 UP 主主页入口。
 * `uname`/`face` 可能由外部接口（用户卡片）补全，为空时回退到 [roomInfo] 中的字段。
 *
 * @param roomInfo `GET /room/v1/Room/get_info` 返回的直播间信息
 * @param anchorName 用户卡片接口补全的主播昵称
 * @param anchorFace 用户卡片接口补全的主播头像
 */
internal fun LivePlayerUiState.withRoomInfo(
    roomInfo: RoomInfoData,
    anchorName: String = "",
    anchorFace: String = "",
): LivePlayerUiState =
    copy(
        title = roomInfo.title.ifBlank { title },
        cover = roomInfo.cover.ifBlank { roomInfo.keyframe },
        areaName = roomInfo.areaV2Name,
        onlineCount = formatOnlineCount(roomInfo.online),
        upMid = roomInfo.uid,
        upName = anchorName.ifBlank { roomInfo.uname },
        upFace = anchorFace.ifBlank { roomInfo.face },
    )
