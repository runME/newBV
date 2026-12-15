package dev.frost819.newbv.app.ui.state.player

import dev.frost819.newbv.app.entity.player.VideoAspectRatio
import dev.frost819.newbv.app.entity.player.VideoListItem
import dev.frost819.newbv.app.ui.component.videocard.VideoCardData
import dev.frost819.newbv.biliapi.entity.danmaku.DanmakuMask
import dev.frost819.newbv.biliapi.entity.video.Subtitle
import dev.frost819.newbv.biliapi.entity.video.VideoShot
import dev.frost819.newbv.biliapi.entity.video.VideoViewPoint
import dev.frost819.newbv.biliapi.entity.video.season.SkipRanges
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorSegment
import dev.frost819.newbv.bilisubtitle.entity.SubtitleItem
import dev.frost819.newbv.danmaku.config.DanmakuState
import dev.frost819.newbv.data.datastore.Audio
import dev.frost819.newbv.data.datastore.VideoCodec
import dev.frost819.newbv.player.VideoEnhanceState

/**
 * 播放器主 UI 状态（低频更新）。
 *
 * 仅在播放状态发生实质性变化时更新，不包含高频的进度信息。
 * 高频进度信息使用独立的 [SeekerState]。
 *
 * @see SeekerState
 * @see PlayerState
 */
data class PlayerUiState(
    // 视频信息
    val aid: Long = 0,
    val cid: Long = 0,
    val epid: Int? = null,
    val seasonId: Int = 0,
    val authorMid: Long = 0,
    val authorName: String = "",
    val title: String = "",
    val onlineWatching: String = "",
    val videoHeight: Int = 0,
    val videoWidth: Int = 0,
    val lastPlayed: Int = 0,
    val fromSeason: Boolean = false,
    val subType: Int = 0,
    // 播放状态
    val playerState: PlayerState = PlayerState.Ready,
    val isBuffering: Boolean = false,
    val videoShot: VideoShot? = null,
    val clock: Pair<Int, Int> = Pair(0, 0),
    // 提示
    val showSkipToNextEp: Boolean = false,
    val showBackToStart: Boolean = false,
    val showPreviewTip: Boolean = false,
    val shortcutTipText: String? = null,
    // 可用资源
    val availableQuality: Map<Int, String> = emptyMap(),
    val availableVideoCodec: List<VideoCodec> = emptyList(),
    val availableAudio: List<Audio> = emptyList(),
    // 当前选中状态
    val mediaProfileState: MediaProfileState = MediaProfileState(),
    val playSpeed: Float = 1f,
    val aspectRatio: VideoAspectRatio = VideoAspectRatio.Default,
    val isLooping: Boolean = false,
    /** 端侧画质增强的运行状态（GPU 是否在处理视频帧，或为什么没有）。 */
    val videoEnhanceState: VideoEnhanceState = VideoEnhanceState.Off,
    // 弹幕
    val danmakuState: DanmakuState = DanmakuState(),
    val danmakuMask: DanmakuMask? = null,
    // 字幕
    val subtitleState: SubtitleState = SubtitleState(),
    val subtitleId: Long = -1L,
    val subtitleData: List<SubtitleItem> = emptyList(),
    val subtitleList: List<Subtitle> = emptyList(),
    // 列表
    val videoList: List<VideoListItem> = emptyList(),
    val relatedVideos: List<VideoCardData> = emptyList(),
    /** 视频分段看点（章节）：进度条上画刻度、信息栏显示当前章节名；只有 Web 接口下发。 */
    val viewPoints: List<VideoViewPoint> = emptyList(),
    /** 番剧本集的片头 / 片尾范围（分段与跳过）：进入范围时自动跳过，判定见 `SkipRangesPolicy`。 */
    val skipRanges: SkipRanges = SkipRanges.EMPTY,
    /** 空降助手（社区节点）给当前分 P 的跳过分段：进度条上画标记，播到时跳过或提示，见 `SponsorSkipPolicy`。 */
    val sponsorSegments: List<SponsorSegment> = emptyList(),
    /** 手动提示模式下，播放位置正落在这个分段里：按确认键跳过，见 [dev.frost819.newbv.app.viewmodel.player.PlayerViewModel.skipSponsorSegment]。 */
    val sponsorSkipPrompt: SponsorSegment? = null,
) {
    /**
     * 是否为番剧（PGC）播放内容。
     *
     * 由 [epid] 推导：有有效 EP ID 即视为番剧。UI 层据此隐藏
     * “视频信息 / up主页 / 相关视频”等仅 UGC 适用的入口。
     * 与播放侧 [fromSeason]（走 PGC 播放接口/心跳）相互独立。
     */
    val isPgc: Boolean get() = (epid ?: 0) != 0
}

/**
 * 播放器进度条状态（高频更新，100ms 间隔）。
 *
 * 与 [PlayerUiState] 分离，避免高频进度更新触发不必要的 UI 重组。
 *
 * @property totalDuration 视频总时长（毫秒）
 * @property currentTime 当前播放位置（毫秒）
 * @property bufferedPercentage 缓冲百分比（0-100）
 * @property debugInfo 调试信息字符串
 */
data class SeekerState(
    val totalDuration: Long = 0L,
    val currentTime: Long = 0L,
    val bufferedPercentage: Int = 0,
    val debugInfo: String = "",
)

/**
 * 媒体格式状态。
 *
 * @property qualityId 画质 ID（B 站 qn 参数）
 * @property videoCodec 视频编码
 * @property audio 音频配置
 */
data class MediaProfileState(
    val qualityId: Int = 80,
    val videoCodec: VideoCodec = VideoCodec.AVC,
    val audio: Audio = Audio.A192K,
)

/**
 * 字幕显示状态。
 *
 * @property fontSize 字体大小（sp）
 * @property opacity 背景透明度（0-1）
 * @property bottomPadding 底部间距（dp）
 */
data class SubtitleState(
    val fontSize: Int = 24,
    val opacity: Float = 0.4f,
    val bottomPadding: Int = 12,
)

/**
 * 播放器状态枚举。
 */
sealed class PlayerState {
    /** 准备就绪。 */
    data object Ready : PlayerState()

    /** 正在播放。 */
    data object Playing : PlayerState()

    /** 已暂停。 */
    data object Paused : PlayerState()

    /** 播放结束。 */
    data object Ended : PlayerState()

    /** 发生错误。
     * @param message 错误信息
     */
    data class Error(
        val message: String,
    ) : PlayerState()
}

/** 当前状态的错误文案；非错误态为 null。 */
val PlayerState.errorMessage: String?
    get() = (this as? PlayerState.Error)?.message
