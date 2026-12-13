package dev.frost819.newbv.player

/**
 * 视频播放器抽象基类。
 *
 * 定义播放器的统一接口，由具体的播放器引擎实现（如 [impl.exo.ExoMediaPlayer]）。
 * 通过 [VideoPlayerListener] 回调播放状态变化。
 *
 * @see VideoPlayerListener
 * @see impl.exo.ExoMediaPlayer
 */
abstract class AbstractVideoPlayer {
    /** 播放器事件回调，由外部通过 [setPlayerEventListener] 设置 */
    protected var mPlayerEventListener: VideoPlayerListener? = null

    /** 初始化播放器实例 */
    abstract fun initPlayer()

    /** 设置请求头 */
    abstract fun setHeader(headers: Map<String, String>)

    /**
     * 设置播放地址。
     *
     * DASH 流视频与音频分离，需要同时传入 [videoUrl] 和 [audioUrl]；
     * HLS/FLV 直播流只需 [videoUrl]。
     *
     * @param videoUrl 视频流地址，null 表示无视频流
     * @param audioUrl 音频流地址，null 表示无独立音频流（如直播流音视频合一）
     */
    abstract fun playUrl(
        videoUrl: String? = null,
        audioUrl: String? = null,
    )

    /** 准备开始播放（加载流、初始化解码器） */
    abstract fun prepare()

    /** 开始播放 */
    abstract fun start()

    /** 暂停播放 */
    abstract fun pause()

    /** 停止播放 */
    abstract fun stop()

    /** 是否正在播放 */
    abstract val isPlaying: Boolean

    /** 跳转到指定播放位置（毫秒） */
    abstract fun seekTo(time: Long)

    /** 释放播放器资源 */
    abstract fun release()

    /** 当前播放位置（毫秒） */
    abstract val currentPosition: Long

    /** 视频总时长（毫秒） */
    abstract val duration: Long

    /** 缓冲百分比（0-100） */
    abstract val bufferedPercentage: Int

    /** 设置播放配置（如自动播放） */
    abstract fun setOptions()

    /** 播放速度（1.0 = 正常速度） */
    abstract var speed: Float

    /**
     * 最近的网络吞吐（字节 / 秒），统计的是媒体数据的下载速度。
     *
     * 不经过网络的传输（本地文件、asset）不计入；没有流量时返回 0。
     */
    abstract val tcpSpeed: Long

    /** 调试信息字符串 */
    abstract val debugInfo: String

    /** 视频宽度（像素） */
    abstract val videoWidth: Int

    /** 视频高度（像素） */
    abstract val videoHeight: Int

    /**
     * 端侧画质增强的运行状态。
     *
     * 默认恒为 [VideoEnhanceState.Off]；支持增强的实现通过 [setVideoEnhance] 接收配置，
     * 在状态变化时回调 [VideoPlayerListener.onVideoEnhanceStateChanged]。
     */
    open var videoEnhanceState: VideoEnhanceState = VideoEnhanceState.Off
        protected set

    /**
     * 设置端侧画质增强；传 null 关闭。
     *
     * 必须在 [prepare] 之前调用：效果管线需要在起播前建立，起播后再开要重建视频输出。
     * 默认实现什么都不做，表示该播放器不支持这项能力。
     *
     * @param options 增强配置，null 表示关闭
     */
    open fun setVideoEnhance(options: VideoEnhanceOptions?) {}

    /**
     * 绑定播放器事件回调。
     *
     * @param playerEventListener 事件监听器，null 表示取消绑定
     */
    fun setPlayerEventListener(playerEventListener: VideoPlayerListener?) {
        mPlayerEventListener = playerEventListener
    }
}
