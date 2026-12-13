package dev.frost819.newbv.player.impl.exo

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Effect
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistParserFactory
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParserFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.upstream.ParsingLoadable
import dev.frost819.newbv.player.AbstractVideoPlayer
import dev.frost819.newbv.player.EnhanceDecision
import dev.frost819.newbv.player.EnhanceLevel
import dev.frost819.newbv.player.EnhanceWatchdog
import dev.frost819.newbv.player.VideoEnhanceOptions
import dev.frost819.newbv.player.VideoEnhanceState
import dev.frost819.newbv.player.VideoPlayerOptions
import dev.frost819.newbv.player.decideVideoEnhance
import dev.frost819.newbv.player.formatBitrateKbps
import dev.frost819.newbv.player.formatBytesPerSecond
import dev.frost819.newbv.player.formatMinSec
import dev.frost819.newbv.player.impl.exo.effect.VideoEnhanceEffects
import dev.frost819.newbv.player.isAudioRenderError
import dev.frost819.newbv.player.isVideoDecodeError
import dev.frost819.newbv.player.isVideoEffectFailure
import okhttp3.OkHttpClient
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.Locale

/**
 * 基于 Media3 (ExoPlayer) 的播放器实现。
 *
 * 支持：
 * - B 站 DASH 视频流：视频与音频各是一个独立的媒体文件，用 [MergingMediaSource] 合并播放
 * - HLS 直播流（[HlsMediaSource]，见 [createMediaSource]）；FLV / 其它渐进式流由
 *   [DefaultMediaSourceFactory] 按内容探测处理
 * - 软件解码 / 硬件解码切换；解码器初始化失败时自动退到下一优先级的解码器
 * - 端侧画质增强（GPU 锐化 + 放大，见 [setVideoEnhance]）
 *
 * @param context Android Context
 * @param options 播放器配置
 * @param httpClient 复用的共享 OkHttpClient（由 `PlayerModule` 单例提供）。
 *   不要在播放器实例内自行创建：OkHttpClient 的 ConnectionPool 是「每个 client 一个」，
 *   按播放器实例创建会让每个播放会话都新增一个连接池，进程线程数随播放轮次上升。
 */
@OptIn(UnstableApi::class)
class ExoMediaPlayer(
    private val context: Context,
    private val options: VideoPlayerOptions,
    /** 复用的共享 OkHttpClient；`internal` 便于插桩测试断言同实例。 */
    internal val httpClient: OkHttpClient,
) : AbstractVideoPlayer(),
    Player.Listener {
    companion object {
        private const val BEHIND_LIVE_WINDOW_RECOVER_WINDOW_MS = 15_000L
        private const val BEHIND_LIVE_WINDOW_RECOVER_MIN_INTERVAL_MS = 1_200L
        private const val BEHIND_LIVE_WINDOW_MAX_RECOVERS = 2

        /**
         * 媒体类音频属性：系统按「影片 / 媒体」的音量曲线选输出设备与音量，
         * 也是申请音频焦点时登记的用途。
         */
        private val MEDIA_AUDIO_ATTRIBUTES =
            AudioAttributes
                .Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build()
    }

    /** ExoPlayer 实例，在 [initPlayer] 中创建 */
    var mPlayer: ExoPlayer? = null
        private set

    /** 当前 MediaSource，在 [playUrl] 中创建 */
    protected var mMediaSource: MediaSource? = null

    /** 当前播放的流协议（"FLV" / "HLS" / "DASH" / "Unknown"），在 [playUrl] 中赋值 */
    var streamProtocol: String = "Unknown"
        private set

    // --- BEHIND_LIVE_WINDOW 恢复状态（参考 blbl tryRecoverBehindLiveWindow） ---

    private var behindLiveWindowWindowStartAtMs = 0L
    private var behindLiveWindowRecoverCount = 0
    private var behindLiveWindowLastRecoverAtMs = 0L

    // --- 端侧画质增强（GPU 后处理） ---

    /** 用户期望的增强配置，null 表示关闭。 */
    private var enhanceOptions: VideoEnhanceOptions? = null

    /**
     * GPU 管线是否在本机跑挂过。
     *
     * 挂过一次之后这个播放器实例不再尝试：换档、换集都会重建 MediaSource，
     * 但驱动层面的故障不会因此消失。
     */
    private var enhanceBroken = false

    /** 掉帧看门狗：GPU 跟不上时逐级降档。 */
    private val enhanceWatchdog = EnhanceWatchdog()

    /** 当前下发给 Media3 的效果列表。每次 setVideoEffects 都会重建视频输出，相同就不重复下发。 */
    private var appliedEnhanceEffects: List<Effect> = emptyList()

    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var enhanceVideoWidth = 0
    private var enhanceVideoHeight = 0

    /** Media3 从码流里解析出的是 HDR（HLG / PQ / 杜比视界）。 */
    private var videoIsHdr = false

    /** 效果管线丢帧的回调；只在增强生效时才有意义。 */
    private val enhanceDropListener =
        object : AnalyticsListener {
            override fun onDroppedVideoFrames(
                eventTime: AnalyticsListener.EventTime,
                droppedFrames: Int,
                elapsedMs: Long,
            ) {
                onEnhanceDroppedFrames(droppedFrames, elapsedMs)
            }
        }

    /**
     * 派生自共享 client 的媒体请求 client。
     *
     * `newBuilder()` 只叠加拦截器，连接池与 Dispatcher 仍复用 [httpClient]，
     * 不会为每个播放器实例新增一套线程池。
     */
    private val mediaHttpClient =
        httpClient
            .newBuilder()
            .addInterceptor(MediaRangeInterceptor)
            .build()

    /**
     * 创建 MediaSource 时使用的默认请求头，[setHeader] 可整体替换。
     *
     * 构造时取自 [VideoPlayerOptions.referer]。只承载 Referer，而且同一台设备上两种地址都可能出现
     * （App 接口模式下借用 Web 接口取流），所以不能只在构造时按接口类型定死。
     */
    private var mediaRequestHeaders: Map<String, String> = MediaRequestHeaders.of(options.referer)

    private val httpDataSourceFactory =
        OkHttpDataSource.Factory(mediaHttpClient).apply {
            // Range 不能放进默认请求头：seek 时 media3 会用 addHeader 再追加一个，
            // 首包兜底由 MediaRangeInterceptor 在「请求没有 Range」时补。
            setDefaultRequestProperties(mediaRequestHeaders)
            options.userAgent?.let { setUserAgent(it) }
        }

    /** 网络吞吐计：挂在数据源上，按最近 3 秒的传输量算「字节 / 秒」，供 [tcpSpeed] 读。 */
    private val throughputMeter = SlidingWindowThroughput()

    private val dataSourceFactory =
        DefaultDataSource.Factory(context, httpDataSourceFactory).setTransferListener(throughputMeter)

    init {
        initPlayer()
    }

    override fun initPlayer() {
        val renderersFactory =
            DefaultRenderersFactory(context).apply {
                // media3 默认只试优先级最高的那个解码器，初始化失败就直接报错；打开回退后它会接着试
                // 优先级次之的（硬解失败 → 软解），用户看不到报错，上层也不必重建播放器再试一轮
                setEnableDecoderFallback(true)
                if (options.enableSoftwareVideoDecoder) {
                    // 强制软件解码：只保留 media3 标记为 softwareOnly 的解码器（OMX.google.* / c2.android.*）
                    setMediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
                        val allDecoders =
                            MediaCodecUtil.getDecoderInfos(
                                mimeType,
                                requiresSecureDecoder,
                                requiresTunnelingDecoder,
                            )
                        // 兜底回退到硬解
                        allDecoders.filter { it.softwareOnly }.ifEmpty { allDecoders }
                    }
                }
                // 不强制软解时不改选择器：media3 的默认顺序已经把纯软件解码器排在最后
                // （MediaCodecUtil.getDecoderInfosSortedBySoftwareOnly），配合上面的解码器回退，
                // 硬解起不来时自然落到软解
            }
        mPlayer =
            ExoPlayer
                .Builder(context)
                .setRenderersFactory(renderersFactory)
                // 起播时申请音频焦点：系统里同一时刻只让一个应用出声，被别的应用抢走焦点时自动暂停
                .setAudioAttributes(MEDIA_AUDIO_ATTRIBUTES, true) // handleAudioFocus
                // 限制缓冲时长与字节数：默认 50 秒窗在 4K 高码率流上会占满低内存电视的堆
                .setLoadControl(PlayerLoadControl.create())
                .setSeekForwardIncrementMs(1000 * 10)
                .setSeekBackIncrementMs(1000 * 5)
                .build()

        mPlayer?.addListener(this)
        mPlayer?.addAnalyticsListener(enhanceDropListener)
    }

    /**
     * 替换后续媒体请求的默认请求头，对下一次 [playUrl] 创建的 MediaSource 生效。
     *
     * 播放地址该不该带 Referer 取决于它是哪个接口签发的（见 [MediaRequestHeaders]），而这一点
     * 每次取流都可能变，所以由调用方在每次 [playUrl] 之前下发。传入的表会整体替换默认头
     * （空表即不带任何默认头）；已经建好的 MediaSource 不受影响。
     *
     * 这里只管 [MediaRequestHeaders] 承载的头。User-Agent 不在其中，
     * 仍由 [VideoPlayerOptions.userAgent] 决定。
     */
    override fun setHeader(headers: Map<String, String>) {
        if (headers == mediaRequestHeaders) return
        mediaRequestHeaders = headers
        httpDataSourceFactory.setDefaultRequestProperties(headers)
    }

    override fun playUrl(
        videoUrl: String?,
        audioUrl: String?,
    ) {
        streamProtocol = resolveStreamProtocol(videoUrl, audioUrl)
        val videoMediaSource = videoUrl?.let { createMediaSource(it) }
        val audioMediaSource = audioUrl?.let { createMediaSource(it) }

        val mediaSources = listOfNotNull(videoMediaSource, audioMediaSource)
        mMediaSource =
            if (mediaSources.size > 1) {
                @Suppress("SpreadOperator")
                MergingMediaSource(*mediaSources.toTypedArray())
            } else {
                mediaSources.firstOrNull()
            }
    }

    /**
     * 从 URL 推断流协议类型。
     *
     * - 双 URL（video + audio）→ DASH
     * - `.m3u8` → HLS
     * - 其余（`.flv` / progressive）→ FLV
     */
    private fun resolveStreamProtocol(
        videoUrl: String?,
        audioUrl: String?,
    ): String {
        if (videoUrl != null && audioUrl != null) return "DASH"
        val url = videoUrl ?: return "Unknown"
        val isHls =
            url
                .substringBefore('?')
                .trim()
                .lowercase(Locale.US)
                .endsWith(".m3u8")
        return if (isHls) "HLS" else "FLV"
    }

    /**
     * 根据 URL 创建对应的 [MediaSource]。
     *
     * B 站直播 HLS 流的 playlist 包含 `#EXT-X-START` 标签，
     * 会导致 ExoPlayer 错误计算直播窗口位置，触发 `ERROR_CODE_BEHIND_LIVE_WINDOW`。
     * 因此对 `.m3u8` URL 使用 [HlsMediaSource] 并通过自定义 [HlsPlaylistParserFactory]
     * 剥离该标签；其余格式（DASH / FLV / progressive）走 [DefaultMediaSourceFactory]。
     */
    private fun createMediaSource(url: String): MediaSource {
        val isHls =
            url
                .substringBefore('?')
                .trim()
                .lowercase(Locale.US)
                .endsWith(".m3u8")
        return if (isHls) {
            HlsMediaSource
                .Factory(dataSourceFactory)
                .setPlaylistParserFactory(ExtXStartStrippingHlsPlaylistParserFactory())
                .createMediaSource(MediaItem.fromUri(url))
        } else {
            DefaultMediaSourceFactory(dataSourceFactory)
                .createMediaSource(MediaItem.fromUri(url))
        }
    }

    override fun prepare() {
        mMediaSource?.let {
            // VideoEffect 管线必须在 prepare() 之前建立。此时还没拿到视频规格，先按「只锐化」下发，
            // onTracksChanged 之后再按实际尺寸决定要不要加上放大
            if (enhanceOptions != null) refreshVideoEnhance()
            mPlayer?.setMediaSource(it)
            mPlayer?.prepare()
        }
    }

    override fun start() {
        mPlayer?.play()
    }

    override fun pause() {
        mPlayer?.pause()
    }

    override fun stop() {
        mPlayer?.stop()
    }

    override val isPlaying: Boolean
        get() = mPlayer?.isPlaying == true

    override fun seekTo(time: Long) {
        mPlayer?.seekTo(time)
    }

    override fun release() {
        mPlayer?.release()
    }

    // ── 端侧画质增强 ──────────────────────────────────────────

    override fun setVideoEnhance(options: VideoEnhanceOptions?) {
        // 只有设置变了才从头试：切档、换集也会走到这里，GPU 跟不上的话重试只会再卡一次
        if (options != enhanceOptions) enhanceWatchdog.reset()
        enhanceOptions = options
        // 上一部视频的规格不作数：带着旧规格决策，可能在 prepare() 之前就判成「不支持」，
        // 效果管线没建立起来，之后想加也加不上。规格未知时一律先建「只锐化」的管线
        enhanceVideoWidth = 0
        enhanceVideoHeight = 0
        videoIsHdr = false
        refreshVideoEnhance()
    }

    /**
     * 重新决策端侧画质增强，并下发结论。
     *
     * 视频规格、显示尺寸、HDR 判定、掉帧档位任何一项变了都走这里，
     * 决策本身在 [decideVideoEnhance] 里（纯函数）。
     */
    private fun refreshVideoEnhance() {
        val options = enhanceOptions
        val decision =
            if (options == null) {
                EnhanceDecision(EnhanceLevel.None, VideoEnhanceState.Off)
            } else {
                decideVideoEnhance(
                    options = options,
                    broken = enhanceBroken,
                    hdr = videoIsHdr,
                    videoWidth = enhanceVideoWidth,
                    videoHeight = enhanceVideoHeight,
                    surfaceWidth = surfaceWidth,
                    surfaceHeight = surfaceHeight,
                    tier = enhanceWatchdog.tier,
                )
            }
        updateVideoEnhance(decision, options)
    }

    /** 把决策换算成效果列表下发；与上次相同则跳过。状态有变化时回调监听器。 */
    private fun updateVideoEnhance(
        decision: EnhanceDecision,
        options: VideoEnhanceOptions?,
    ) {
        val effects =
            if (options == null) {
                emptyList()
            } else {
                VideoEnhanceEffects.build(
                    decision.level,
                    options,
                    enhanceVideoWidth,
                    enhanceVideoHeight,
                    surfaceWidth,
                    surfaceHeight,
                )
            }
        if (effects != appliedEnhanceEffects) {
            appliedEnhanceEffects = effects
            mPlayer?.setVideoEffects(effects)
        }
        if (decision.state == videoEnhanceState) return
        videoEnhanceState = decision.state
        mPlayerEventListener?.onVideoEnhanceStateChanged(decision.state)
    }

    /**
     * 效果管线丢了一批帧：够密集就降一档。
     *
     * 只在增强生效时处理——没开增强时的丢帧是解码或系统的问题，与这里无关。
     *
     * @param droppedFrames 这一批丢了多少帧
     * @param elapsedMs 这批帧是从多久开始丢的
     */
    private fun onEnhanceDroppedFrames(
        droppedFrames: Int,
        elapsedMs: Long,
    ) {
        if (videoEnhanceState != VideoEnhanceState.Active && videoEnhanceState != VideoEnhanceState.Reduced) return
        if (!enhanceWatchdog.onDroppedFrames(droppedFrames, elapsedMs)) return
        refreshVideoEnhance()
    }

    /**
     * GPU 管线跑挂后的恢复：本实例内不再启用，去掉效果后从原位置重播。
     *
     * 与 BEHIND_LIVE_WINDOW 的恢复不同，这里没有重试次数的限制——试过一次就知道本机不行，
     * 再试只会把同一个错误再抛给用户一次。
     */
    private fun recoverFromEnhanceFailure(error: PlaybackException) {
        enhanceBroken = true
        val player = mPlayer
        val source = mMediaSource
        if (player == null || source == null) {
            mPlayerEventListener?.onError(error)
            return
        }
        val resumePositionMs = currentPosition
        val shouldPlay = player.playWhenReady
        refreshVideoEnhance()
        player.setMediaSource(source)
        player.prepare()
        player.seekTo(resumePositionMs)
        player.playWhenReady = shouldPlay
    }

    override val currentPosition: Long
        get() = mPlayer?.currentPosition ?: 0
    override val duration: Long
        get() = mPlayer?.duration ?: 0
    override val bufferedPercentage: Int
        get() = mPlayer?.bufferedPercentage ?: 0

    override fun setOptions() {
        mPlayer?.playWhenReady = true
    }

    override var speed: Float
        get() = mPlayer?.playbackParameters?.speed ?: 1f
        set(value) {
            mPlayer?.setPlaybackSpeed(value)
        }

    /** 最近 3 秒的网络吞吐（字节 / 秒），只算网络传输；没有流量时为 0。 */
    override val tcpSpeed: Long
        get() = throughputMeter.bytesPerSecond()

    override fun onPlaybackStateChanged(playbackState: Int) {
        when (playbackState) {
            Player.STATE_IDLE -> {}
            Player.STATE_BUFFERING -> mPlayerEventListener?.onBuffering()
            Player.STATE_READY -> mPlayerEventListener?.onReady()
            Player.STATE_ENDED -> mPlayerEventListener?.onEnd()
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying) {
            mPlayerEventListener?.onPlay()
        } else {
            mPlayerEventListener?.onPause()
        }
    }

    /**
     * 显示区域尺寸变了：GPU 输出尺寸以它为上限，重新决策。
     *
     * 增强把画面放大到「不超过显示区域」为止，所以显示区域是输入条件，而不只是输出容器。
     */
    override fun onSurfaceSizeChanged(
        width: Int,
        height: Int,
    ) {
        // 尺寸未知时 media3 回传 LENGTH_UNSET，保留上一次的值
        if (width > 0) surfaceWidth = width
        if (height > 0) surfaceHeight = height
        if (enhanceOptions != null) refreshVideoEnhance()
    }

    /**
     * 轨道就绪：拿到容器里声明的视频规格后重新决策。
     *
     * 有的封装不带尺寸（部分 FLV），拿不到就等 [onVideoSizeChanged] 的解码器输出尺寸。
     */
    override fun onTracksChanged(tracks: Tracks) {
        val videoFormat =
            tracks.groups
                .asSequence()
                .filter { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
                .mapNotNull { group -> group.getTrackFormat(0) }
                .firstOrNull()
        // 取不到时保留上一次的值：换档后新轨道的规格晚于 setVideoEffects 生效
        videoFormat?.width?.takeIf { it > 0 }?.let { enhanceVideoWidth = it }
        videoFormat?.height?.takeIf { it > 0 }?.let { enhanceVideoHeight = it }
        // Media3 从码流里解析出的色彩信息比播放地址里的 codec 串可靠，HDR 在这里兜底旁路
        videoIsHdr = videoFormat?.isHdrFormat() == true
        if (enhanceOptions != null) refreshVideoEnhance()
    }

    /** 解码器出了第一帧：输出尺寸是效果管线真实的输入尺寸，比容器里声明的更可靠。 */
    override fun onVideoSizeChanged(videoSize: VideoSize) {
        val width = videoSize.width
        val height = videoSize.height
        if (width <= 0 || height <= 0) return
        if (width == enhanceVideoWidth && height == enhanceVideoHeight) return
        enhanceVideoWidth = width
        enhanceVideoHeight = height
        if (enhanceOptions != null) refreshVideoEnhance()
    }

    override fun onSeekBackIncrementChanged(seekBackIncrementMs: Long) {
        mPlayerEventListener?.onSeekBack(seekBackIncrementMs)
    }

    override fun onSeekForwardIncrementChanged(seekForwardIncrementMs: Long) {
        mPlayerEventListener?.onSeekForward(seekForwardIncrementMs)
    }

    override val debugInfo: String
        get() {
            return """
                player: ${androidx.media3.common.MediaLibraryInfo.VERSION_SLASHY}
                time: ${currentPosition.formatMinSec()} / ${duration.formatMinSec()}
                speed: ${speed}x
                buffered: $bufferedPercentage%
                resolution: $videoWidth x $videoHeight
                video: ${(mPlayer?.videoFormat?.bitrate ?: 0).formatBitrateKbps()}
                audio: ${(mPlayer?.audioFormat?.bitrate ?: 0).formatBitrateKbps()}
                video codec: ${mPlayer?.videoFormat?.sampleMimeType ?: "null"}
                audio codec: ${mPlayer?.audioFormat?.sampleMimeType ?: "null"} ($audioRendererName)
                net: ${tcpSpeed.formatBytesPerSecond()}
                enhance: $videoEnhanceState ${appliedEnhanceEffects.size} effect(s) view=${surfaceWidth}x$surfaceHeight
                """.trimIndent()
        }

    /** 当前活跃的音频渲染器名称（如 "OMX.google.aac.decoder"）。 */
    val audioRendererName: String
        get() = findAudioRendererName()

    private fun findAudioRendererName(): String {
        val player = mPlayer ?: return "UnknownRenderer"
        for (i in 0 until player.rendererCount) {
            val renderer = player.getRenderer(i)
            if (renderer.trackType == C.TRACK_TYPE_AUDIO && renderer.state == Renderer.STATE_STARTED) {
                return renderer.name
            }
        }
        return "UnknownRenderer"
    }

    // 效果管线生效时 Media3 不上报视频尺寸（1.8 的已知限制，恒为 0），退回用轨道信息里记下的尺寸
    override val videoWidth: Int
        get() = mPlayer?.videoSize?.width?.takeIf { it > 0 } ?: enhanceVideoWidth
    override val videoHeight: Int
        get() = mPlayer?.videoSize?.height?.takeIf { it > 0 } ?: enhanceVideoHeight

    override fun onPlayerError(error: PlaybackException) {
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            tryRecoverBehindLiveWindow(error)
            return
        }
        // GPU 管线在本机跑不起来：去掉效果、恢复直通后重播，不让增强把播放整个拖垮
        if (appliedEnhanceEffects.isNotEmpty() && error.isVideoEffectFailure()) {
            recoverFromEnhanceFailure(error)
            return
        }
        // 解码 / 音轨故障交由上层回退后重试，其余错误进入错误态
        when {
            error.isVideoDecodeError() -> mPlayerEventListener?.onVideoDecodeUnsupported()
            error.isAudioRenderError() -> mPlayerEventListener?.onAudioDecodeUnsupported()
            else -> mPlayerEventListener?.onError(error)
        }
    }

    /**
     * BEHIND_LIVE_WINDOW 两级恢复 + 频率限制（参考 blbl `tryRecoverBehindLiveWindow`）。
     *
     * - 第 1 次：`seekToDefaultPosition()` + `prepare()`（轻量恢复）
     * - 第 2 次：`stop()` + 重新 `setMediaSource()` + `prepare()`（重建 MediaSource）
     * - 超过 2 次（15 秒窗口内）：上报 error，不再自行恢复
     *
     * 频率限制：15 秒滑动窗口内最多 2 次，最小间隔 1.2 秒。
     */
    private fun tryRecoverBehindLiveWindow(error: PlaybackException) {
        val player =
            mPlayer ?: run {
                mPlayerEventListener?.onError(error)
                return
            }
        val nowMs = android.os.SystemClock.elapsedRealtime()

        // 重置窗口（超过 15 秒或首次）
        if (behindLiveWindowWindowStartAtMs <= 0L ||
            nowMs - behindLiveWindowWindowStartAtMs > BEHIND_LIVE_WINDOW_RECOVER_WINDOW_MS
        ) {
            behindLiveWindowWindowStartAtMs = nowMs
            behindLiveWindowRecoverCount = 0
        }

        // 最小间隔检查（防紧密循环）
        if (nowMs - behindLiveWindowLastRecoverAtMs < BEHIND_LIVE_WINDOW_RECOVER_MIN_INTERVAL_MS) {
            return
        }

        // 超过最大恢复次数，上报 error
        if (behindLiveWindowRecoverCount >= BEHIND_LIVE_WINDOW_MAX_RECOVERS) {
            mPlayerEventListener?.onError(error)
            return
        }

        behindLiveWindowRecoverCount++
        behindLiveWindowLastRecoverAtMs = nowMs

        if (behindLiveWindowRecoverCount == 1) {
            // 第 1 次：轻量恢复 — seekToDefaultPosition + prepare
            player.seekToDefaultPosition()
            player.prepare()
            player.playWhenReady = true
        } else {
            // 第 2 次：重建 MediaSource — stop + setMediaSource + prepare
            mMediaSource?.let { source ->
                player.stop()
                player.setMediaSource(source)
                player.prepare()
                player.playWhenReady = true
            } ?: run {
                // 无 MediaSource 可重建，直接上报
                mPlayerEventListener?.onError(error)
            }
        }
    }
}

/**
 * 剥离 `#EXT-X-START` 标签的 HLS Playlist 解析器工厂。
 *
 * B 站直播 HLS playlist 包含 `#EXT-X-START` 标签，ExoPlayer 解析后
 * 会错误计算直播窗口的起始位置，导致播放几秒后触发
 * [PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW]。
 * 此工厂创建的解析器会在交给 ExoPlayer 默认解析器之前将该标签过滤掉。
 */
@OptIn(UnstableApi::class)
private class ExtXStartStrippingHlsPlaylistParserFactory(
    private val delegate: HlsPlaylistParserFactory = DefaultHlsPlaylistParserFactory(),
) : HlsPlaylistParserFactory {
    override fun createPlaylistParser(): ParsingLoadable.Parser<HlsPlaylist> =
        ExtXStartStrippingParser(delegate.createPlaylistParser())

    override fun createPlaylistParser(
        multivariantPlaylist: HlsMultivariantPlaylist,
        previousMediaPlaylist: HlsMediaPlaylist?,
    ): ParsingLoadable.Parser<HlsPlaylist> =
        ExtXStartStrippingParser(
            delegate.createPlaylistParser(multivariantPlaylist, previousMediaPlaylist),
        )
}

/**
 * 解析 HLS playlist 时剥离 `#EXT-X-START` 行。
 */
@OptIn(UnstableApi::class)
private class ExtXStartStrippingParser(
    private val delegate: ParsingLoadable.Parser<HlsPlaylist>,
) : ParsingLoadable.Parser<HlsPlaylist> {
    override fun parse(
        uri: android.net.Uri,
        inputStream: InputStream,
    ): HlsPlaylist {
        val bytes = inputStream.readBytes()
        val text = String(bytes, Charsets.UTF_8)
        if (!text.contains("#EXT-X-START", ignoreCase = true)) {
            return delegate.parse(uri, ByteArrayInputStream(bytes))
        }
        val filtered =
            text
                .lineSequence()
                .filterNot { it.trimStart().startsWith("#EXT-X-START", ignoreCase = true) }
                .joinToString("\n")
        return delegate.parse(uri, ByteArrayInputStream(filtered.toByteArray(Charsets.UTF_8)))
    }
}

/**
 * 是否为 HDR（HLG / PQ 传递函数，或杜比视界）。
 *
 * [Format.colorInfo] 在码流没标注时可能为空，所以杜比视界另按 MIME 类型判断。
 */
@OptIn(UnstableApi::class)
private fun Format.isHdrFormat(): Boolean =
    ColorInfo.isTransferHdr(colorInfo) || sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION
