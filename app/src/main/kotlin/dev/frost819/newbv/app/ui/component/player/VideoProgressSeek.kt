package dev.frost819.newbv.app.ui.component.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.frost819.newbv.app.entity.player.DanmakuHeatmap
import dev.frost819.newbv.biliapi.entity.video.VideoViewPoint
import dev.frost819.newbv.biliapi.entity.video.season.SkipRange
import dev.frost819.newbv.biliapi.entity.video.season.SkipRanges
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorCategory
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorSegment
import dev.frost819.newbv.core.theme.BVColors
import dev.frost819.newbv.core.theme.BVTheme

/**
 * 视频进度条。
 *
 * 使用 Canvas 绘制三层进度线：背景轨道、缓冲进度、播放进度。
 * 三段轨道用「明度阶梯 + 色相」双重区分，取值见 [BVColors.PlayerSeekActive] /
 * [BVColors.PlayerSeekBuffered] / [BVColors.PlayerSeekInactive]：
 * 已播放用提亮的品牌紫，已缓冲用中性中灰，未缓冲用中性暗灰（相对亮度约 0.41 / 0.25 / 0.08）。
 *
 * 这里刻意使用固定色而不是半透明白：进度条直接压在视频画面上，
 * 半透明白的观感亮度随画面而变，亮画面上「未缓冲」会反超「已播放」段。
 * 支持两种显示模式：
 * - **常显模式**（[isPersistentSeek] = true）：2dp 细线，不显示缓冲进度，
 *   用于播放器底部始终可见的进度条。
 * - **交互模式**（[isPersistentSeek] = false）：8dp 粗线，显示缓冲进度，
 *   用于控制器信息栏中的可交互 seek bar。
 *
 * 轨道之外还能叠三样东西（都可为空，为空时与原来完全一样）：
 * - **弹幕热力**（[heatmap]）：轨道上方一条细带，按密度给透明度，两种模式都画
 * - **章节刻度**（[segments]）：每个分段起点处用轨道色画一道竖线，把轨道切开；只在交互模式画
 * - **片头 / 片尾**（[skipRanges]）：对应区间压一层半透明黑，一眼看出哪段会被自动跳过；只在交互模式画
 * - **空降助手分段**（[sponsorSegments]）：对应区间叠一层绿色（[BVColors.PlayerSeekSponsor]），同样只在交互模式画
 *
 * @param modifier 修饰符
 * @param duration 视频总时长（毫秒）
 * @param position 当前播放位置（毫秒）
 * @param bufferedPercentage 缓冲百分比（0-100）
 * @param isPersistentSeek 是否为常显模式
 * @param segments 视频分段看点（章节），只取其起止时间画刻度
 * @param skipRanges 番剧本集的片头 / 片尾范围
 * @param sponsorSegments 空降助手给当前分 P 的跳过分段，绿色标出
 * @param heatmap 弹幕热力；为空或没有任何数据时不画
 */
@Composable
fun VideoProgressSeek(
    modifier: Modifier = Modifier,
    duration: Long,
    position: Long,
    bufferedPercentage: Int,
    isPersistentSeek: Boolean,
    segments: List<VideoViewPoint> = emptyList(),
    skipRanges: SkipRanges = SkipRanges.EMPTY,
    sponsorSegments: List<SponsorSegment> = emptyList(),
    heatmap: DanmakuHeatmap? = null,
) {
    val trackWidthDp = if (isPersistentSeek) 2.dp else 8.dp
    val heatHeightDp = if (isPersistentSeek) 3.dp else 4.dp
    val heatGapDp = if (isPersistentSeek) 1.dp else 2.dp
    val showHeat = heatmap.hasData()
    val activeTrackColor = BVColors.PlayerSeekActive
    val bufferedTrackColor = BVColors.PlayerSeekBuffered
    val inactiveTrackColor = BVColors.PlayerSeekInactive

    Canvas(
        modifier =
            modifier
                .fillMaxWidth()
                .height(trackWidthDp + (if (showHeat) heatHeightDp + heatGapDp else 0.dp))
                .clip(RoundedCornerShape(50)),
    ) {
        val trackWidthPx = trackWidthDp.toPx()
        // 轨道贴底；热力带在它上方
        val trackCenterY = size.height - trackWidthPx / 2f

        // 弹幕热力：按桶宽画满，密度做透明度
        if (showHeat) {
            val heat = checkNotNull(heatmap)
            val bucketWidth = size.width / heat.density.size
            val heatHeight = heatHeightDp.toPx()
            // 热力的跨度可能比视频略长（最后一个分段只占一部分）：按比例换算横向位置
            val spanScale =
                if (duration > 0 &&
                    heat.spanMs > 0
                ) {
                    (heat.spanMs.toFloat() / duration).coerceAtLeast(1f)
                } else {
                    1f
                }
            for (i in heat.density.indices) {
                val density = heat.density[i]
                if (density <= 0f) continue
                val left = i * bucketWidth / spanScale
                val right = (i + 1) * bucketWidth / spanScale
                drawRect(
                    color = BVColors.PlayerSeekHeat.copy(alpha = HEAT_MIN_ALPHA + (1f - HEAT_MIN_ALPHA) * density),
                    topLeft = Offset(left, 0f),
                    size = Size(right - left + 0.5f, heatHeight),
                )
            }
        }

        // 背景轨道
        drawLine(
            color = inactiveTrackColor,
            start = Offset(0f, trackCenterY),
            end = Offset(size.width, trackCenterY),
            strokeWidth = trackWidthPx,
            cap = StrokeCap.Round,
        )

        // 缓冲进度（仅交互模式显示）
        if (!isPersistentSeek && bufferedPercentage > 0) {
            drawLine(
                color = bufferedTrackColor,
                start = Offset(trackWidthPx / 2, trackCenterY),
                end = Offset(size.width * bufferedPercentage / 100, trackCenterY),
                strokeWidth = trackWidthPx,
                cap = StrokeCap.Round,
            )
        }

        // 播放进度
        if (duration > 0) {
            val progressRatio = (position.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
            drawLine(
                color = activeTrackColor,
                start = Offset(trackWidthPx / 2, trackCenterY),
                end = Offset(size.width * progressRatio, trackCenterY),
                strokeWidth = trackWidthPx,
                cap = StrokeCap.Round,
            )
        }

        if (duration <= 0 || isPersistentSeek) return@Canvas

        // 片头 / 片尾：区间上压一层半透明黑
        val bandTop = trackCenterY - trackWidthPx / 2f
        listOfNotNull(skipRanges.intro, skipRanges.outro).forEach { range ->
            val startX = size.width * ratioOf(range.startMs, duration)
            val endX = size.width * ratioOf(range.endMs, duration)
            if (endX > startX) {
                drawRect(
                    color = Color.Black.copy(alpha = SKIP_BAND_ALPHA),
                    topLeft = Offset(startX, bandTop),
                    size = Size(endX - startX, trackWidthPx),
                )
            }
        }

        // 空降助手分段：区间上叠一层绿。画在播放进度之上，跳过的段落里看不出播到哪了也不要紧，
        // 这一段本来就不该被看到
        sponsorSegments.forEach { segment ->
            val startX = size.width * ratioOf(segment.startMs, duration)
            val endX = size.width * ratioOf(segment.endMs, duration)
            if (endX > startX) {
                drawRect(
                    color = BVColors.PlayerSeekSponsor.copy(alpha = SPONSOR_BAND_ALPHA),
                    topLeft = Offset(startX, bandTop),
                    size = Size(endX - startX, trackWidthPx),
                )
            }
        }

        // 章节刻度：每个分段起点（除 0）处用轨道色切开
        val tickWidth = 2.dp.toPx()
        for (segment in segments) {
            val startMs = segment.fromMs
            if (startMs <= 0L || startMs >= duration) continue
            val x = size.width * ratioOf(startMs, duration)
            drawRect(
                color = inactiveTrackColor,
                topLeft = Offset(x - tickWidth / 2f, bandTop),
                size = Size(tickWidth, trackWidthPx),
            )
        }
    }
}

/** 热力条是否值得画：有数据且至少有一桶非零。 */
private fun DanmakuHeatmap?.hasData(): Boolean {
    val heat = this ?: return false
    return heat.density.any { it > 0f }
}

private fun ratioOf(
    timeMs: Long,
    durationMs: Long,
): Float = (timeMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)

/** 片头 / 片尾区间上压的黑层透明度。 */
private const val SKIP_BAND_ALPHA = 0.45f

/** 空降助手分段上叠的绿层透明度：留一点透，压在已播放的紫色上仍看得出底色。 */
private const val SPONSOR_BAND_ALPHA = 0.85f

/** 热力最低透明度：有一两条弹幕也要看得见。 */
private const val HEAT_MIN_ALPHA = 0.25f

// region Previews

@Preview(showBackground = true)
@Composable
private fun VideoProgressSeekPersistentPreview() {
    BVTheme {
        VideoProgressSeek(
            duration = 100_000L,
            position = 35_000L,
            bufferedPercentage = 60,
            isPersistentSeek = true,
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun VideoProgressSeekNormalPreview() {
    BVTheme {
        VideoProgressSeek(
            duration = 100_000L,
            position = 35_000L,
            bufferedPercentage = 60,
            isPersistentSeek = false,
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun VideoProgressSeekRichPreview() {
    BVTheme {
        VideoProgressSeek(
            duration = 100_000L,
            position = 35_000L,
            bufferedPercentage = 60,
            isPersistentSeek = false,
            segments =
                listOf(
                    VideoViewPoint(from = 0f, to = 30f, content = "开场"),
                    VideoViewPoint(from = 30f, to = 70f, content = "正片"),
                    VideoViewPoint(from = 70f, to = 100f, content = "总结"),
                ),
            skipRanges = SkipRanges(intro = SkipRange(0L, 8_000L), outro = SkipRange(92_000L, 100_000L)),
            sponsorSegments =
                listOf(
                    SponsorSegment("a", SponsorCategory.Sponsor, 40_000L, 48_000L),
                    SponsorSegment("b", SponsorCategory.SelfPromo, 76_000L, 80_000L),
                ),
            heatmap = previewHeatmap(),
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun VideoProgressSeekPersistentHeatPreview() {
    BVTheme {
        Box(modifier = Modifier.padding(vertical = 12.dp)) {
            VideoProgressSeek(
                duration = 100_000L,
                position = 35_000L,
                bufferedPercentage = 60,
                isPersistentSeek = true,
                heatmap = previewHeatmap(),
            )
        }
    }
}

/**
 * 亮画面场景：验证进度条压在浅色视频画面上时三档仍可区分，
 * 且不会出现「未缓冲轨道比已播放段更亮」的倒挂。
 */
@Preview(showBackground = true, backgroundColor = 0xFF808080)
@Composable
private fun VideoProgressSeekOnBrightFramePreview() {
    BVTheme {
        Box(
            modifier =
                Modifier
                    .background(Color(0xFF808080))
                    .padding(vertical = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            VideoProgressSeek(
                duration = 100_000L,
                position = 35_000L,
                bufferedPercentage = 60,
                isPersistentSeek = false,
            )
        }
    }
}

/** 预览用的假热力：中段最热，两端低。 */
private fun previewHeatmap(): DanmakuHeatmap =
    DanmakuHeatmap(
        density =
            FloatArray(DanmakuHeatmap.BUCKET_COUNT) { i ->
                val t = i.toFloat() / DanmakuHeatmap.BUCKET_COUNT
                ((kotlin.math.sin((t * 2f * Math.PI).toFloat()) + 1f) / 2f) * (1f - t * 0.4f)
            },
        spanMs = 100_000L,
    )

// endregion
