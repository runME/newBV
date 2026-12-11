package dev.frost819.newbv.app.util

import dev.frost819.newbv.data.datastore.VideoEnhanceMode
import dev.frost819.newbv.player.VideoEnhanceOptions
import dev.frost819.newbv.player.VideoEnhancePolicy
import dev.frost819.newbv.player.VideoEnhanceState

/**
 * 按用户设置与视频规格决定端侧画质增强的配置；不该启用时返回 null。
 *
 * 这里只做「该不该开」的粗筛（HDR、10bit、分辨率上限）。开到哪一档（只锐化，还是加上放大）
 * 取决于显示尺寸与实际掉帧情况，那是播放器在运行中才能知道的事，由它自己决策。
 *
 * @param mode 用户设置的增强模式
 * @param width 视频宽度（像素）
 * @param height 视频高度（像素）
 * @param codecs 视频 codec 串；未知时传 null
 * @return 增强配置，或 null
 */
internal fun resolveVideoEnhanceOptions(
    mode: VideoEnhanceMode,
    width: Int,
    height: Int,
    codecs: String?,
): VideoEnhanceOptions? {
    if (mode == VideoEnhanceMode.Off) return null
    if (!VideoEnhancePolicy.isEligible(
            width,
            height,
            codecs,
            VideoEnhanceOptions.DEFAULT_MAX_OUTPUT_HEIGHT,
        )
    ) {
        return null
    }
    return VideoEnhanceOptions(requireUpscale = mode == VideoEnhanceMode.Auto)
}

/**
 * 增强状态变化时要不要提示用户、提示什么。
 *
 * 播放器自己放弃或降级时用户看到的画面会突然变了样，需要一句解释；正常开启、关闭、
 * 以及「这条视频用不上」都不必打扰。
 *
 * @param state 播放器上报的新状态
 * @return 提示文案；不需要提示时返回 null
 */
internal fun videoEnhanceToast(state: VideoEnhanceState): String? =
    when (state) {
        VideoEnhanceState.Failed -> "画质增强在本机无法运行，已恢复为直接输出"
        VideoEnhanceState.Overloaded -> "开启画质增强后出现掉帧，已自动关闭"
        VideoEnhanceState.Reduced -> "开启画质增强后出现掉帧，已降低强度"
        VideoEnhanceState.Off, VideoEnhanceState.Active, VideoEnhanceState.Unsupported -> null
    }
