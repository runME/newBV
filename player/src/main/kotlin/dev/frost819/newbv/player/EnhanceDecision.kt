package dev.frost819.newbv.player

/** 端侧画质增强的档位，成本从低到高。 */
internal enum class EnhanceLevel {
    /** 不接管视频帧。 */
    None,

    /** 只锐化；缩放照旧交给显示通路。 */
    SharpenOnly,

    /** 锐化 + 在 GPU 里放大。 */
    SharpenAndUpscale,
}

/**
 * 一轮端侧画质增强决策的结论：接哪些效果，对外报告什么状态。
 *
 * @property level 下发给效果管线的档位
 * @property state 对外报告的运行状态
 */
internal data class EnhanceDecision(
    val level: EnhanceLevel,
    val state: VideoEnhanceState,
)

/**
 * 决定当前该用哪一档增强、对外报告什么状态。
 *
 * 「评估 → 决策」的唯一出口：视频规格、显示尺寸、HDR 判定、掉帧档位、GPU 是否跑挂过，
 * 任何一项变了都重新问一遍，不在别处零散地拼状态。纯函数，便于把每种组合都测到。
 *
 * @param options 用户期望的增强配置
 * @param broken GPU 管线是否在本机跑挂过
 * @param hdr 当前视频是否为 HDR
 * @param videoWidth 视频宽度（像素）；轨道信息未就绪时传 0
 * @param videoHeight 视频高度（像素）；轨道信息未就绪时传 0
 * @param surfaceWidth 显示区域宽度（像素）；未知传 0
 * @param surfaceHeight 显示区域高度（像素）；未知传 0
 * @param tier 掉帧看门狗当前的档位
 */
internal fun decideVideoEnhance(
    options: VideoEnhanceOptions,
    broken: Boolean,
    hdr: Boolean,
    videoWidth: Int,
    videoHeight: Int,
    surfaceWidth: Int,
    surfaceHeight: Int,
    tier: EnhanceWatchdog.Tier,
): EnhanceDecision {
    if (broken) return EnhanceDecision(EnhanceLevel.None, VideoEnhanceState.Failed)
    if (hdr) return EnhanceDecision(EnhanceLevel.None, VideoEnhanceState.Unsupported)

    // 轨道信息就绪前看不出更多：先建「只锐化」的管线（VideoEffect 管线必须在 prepare() 前建立），
    // 等规格到手再定要不要加放大
    val sizeKnown = videoWidth > 0 && videoHeight > 0
    if (sizeKnown && !VideoEnhancePolicy.isEligible(videoWidth, videoHeight, null, options.maxOutputHeight)) {
        return EnhanceDecision(EnhanceLevel.None, VideoEnhanceState.Unsupported)
    }
    val upscaleSize =
        if (sizeKnown) {
            VideoEnhancePolicy.upscaleSize(
                videoWidth,
                videoHeight,
                surfaceWidth,
                surfaceHeight,
                options.maxOutputHeight,
            )
        } else {
            null
        }

    // 「只在放大时启用」：视频已经点对点，不值得为锐化白占 GPU。
    // 先于掉帧档位判断——这种视频本来就没接管，看门狗之前关过也不该把它报成「过载」
    if (options.requireUpscale && sizeKnown && upscaleSize == null) {
        return EnhanceDecision(EnhanceLevel.None, VideoEnhanceState.Off)
    }

    return when (tier) {
        EnhanceWatchdog.Tier.Off -> EnhanceDecision(EnhanceLevel.None, VideoEnhanceState.Overloaded)
        EnhanceWatchdog.Tier.SharpenOnly -> EnhanceDecision(EnhanceLevel.SharpenOnly, VideoEnhanceState.Reduced)
        EnhanceWatchdog.Tier.Full ->
            if (upscaleSize == null) {
                EnhanceDecision(EnhanceLevel.SharpenOnly, VideoEnhanceState.Active)
            } else {
                EnhanceDecision(EnhanceLevel.SharpenAndUpscale, VideoEnhanceState.Active)
            }
    }
}
