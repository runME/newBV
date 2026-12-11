package dev.frost819.newbv.player

/**
 * 端侧画质增强配置。
 *
 * 开启后解码输出的视频帧不再直通显示通路，而是先经 GPU 处理再上屏：
 * 在源分辨率上做对比度自适应锐化，必要时再放大到接近显示分辨率。
 *
 * @property sharpness 锐化强度，0..1（0 振铃最小，1 最强）。
 * @property maxOutputHeight GPU 输出画面的高度上限（像素）。超过上限的那一段放大交给显示通路的
 *   缩放器，GPU 只负责它算得动的部分。
 * @property requireUpscale 为 true 时只在视频确实会被放大时才启用；视频已经点对点时保持直通。
 *   「自动」模式用它避免为了锐化一帧 1080P 去白占 GPU。
 */
data class VideoEnhanceOptions(
    val sharpness: Float = DEFAULT_SHARPNESS,
    val maxOutputHeight: Int = DEFAULT_MAX_OUTPUT_HEIGHT,
    val requireUpscale: Boolean = false,
) {
    init {
        require(sharpness in 0f..1f) { "sharpness must be within [0, 1]: $sharpness" }
        require(maxOutputHeight > 0) { "maxOutputHeight must be positive: $maxOutputHeight" }
    }

    companion object {
        /** 输出高度上限的默认值：电视/盒子普遍算得动 1080P，4K 交给显示通路。 */
        const val DEFAULT_MAX_OUTPUT_HEIGHT = 1080

        /**
         * 默认锐化强度。
         *
         * 取 0.5 而不是 AMD 的默认 0：离线实验里默认强度几乎看不出变化，而接近 1 时
         * 噪点被明显放大；0.5 处在「看得出更清晰、噪点仍然可控」的区间。
         */
        const val DEFAULT_SHARPNESS = 0.5f
    }
}

/**
 * 端侧画质增强的运行状态。
 *
 * 由播放器在状态变化时经 [VideoPlayerListener.onVideoEnhanceStateChanged] 上报。
 */
enum class VideoEnhanceState {
    /** 没有在做增强：用户关闭，或当前视频用不上。 */
    Off,

    /** 增强已生效。 */
    Active,

    /** 仍在增强，但因掉帧去掉了放大，只保留锐化。 */
    Reduced,

    /** 设备或当前视频不支持（HDR、超出分辨率上限等），已自动旁路。 */
    Unsupported,

    /** GPU 管线在本机跑不起来，已自动旁路并恢复直通。 */
    Failed,

    /** 增强导致持续掉帧，已自动关闭。 */
    Overloaded,
}
