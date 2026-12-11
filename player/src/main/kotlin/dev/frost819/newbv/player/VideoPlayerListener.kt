package dev.frost819.newbv.player

/**
 * 播放器事件回调接口。
 *
 * 由 [AbstractVideoPlayer] 的使用者实现，接收播放器状态变化通知。
 */
interface VideoPlayerListener {
    /** 播放器发生异常 */
    fun onError(error: Exception)

    /**
     * 视频解码器无法处理当前格式（超出能力 / 初始化失败 / 格式不支持）。
     *
     * 与 [onError] 区分：调用方可据此尝试回退到其它编码或画质后重试，
     * 而非直接报错。默认空实现，兼容仅关心 [onError] 的使用者。
     */
    fun onVideoDecodeUnsupported() {}

    /**
     * 音频解码器无法处理当前音轨（音频输出链路初始化 / 写入失败，或压缩帧超出解码器缓冲）。
     *
     * 与 [onError] 区分：调用方据此回退到其它音轨（通常降级到 AAC）后重试，
     * 而非直接报错。默认空实现，兼容仅关心 [onError] 的使用者。
     */
    fun onAudioDecodeUnsupported() {}

    /**
     * 端侧画质增强的运行状态变了。
     *
     * 用 [state] 区分「用户关掉的」和「播放器自己放弃的」：后者
     * （[VideoEnhanceState.Unsupported] / [VideoEnhanceState.Failed] / [VideoEnhanceState.Reduced] /
     * [VideoEnhanceState.Overloaded]）值得提示用户，前者不必。默认空实现。
     *
     * @param state 新状态
     */
    fun onVideoEnhanceStateChanged(state: VideoEnhanceState) {}

    /** 播放器准备就绪，可以开始播放 */
    fun onReady()

    /** 播放器开始播放 */
    fun onPlay()

    /** 播放器暂停 */
    fun onPause()

    /** 播放器正在缓冲 */
    fun onBuffering()

    /** 播放结束（播放到末尾） */
    fun onEnd()

    /** 后退跳跃（由遥控器触发） */
    fun onSeekBack(seekBackIncrementMs: Long)

    /** 前进跳跃（由遥控器触发） */
    fun onSeekForward(seekForwardIncrementMs: Long)
}
