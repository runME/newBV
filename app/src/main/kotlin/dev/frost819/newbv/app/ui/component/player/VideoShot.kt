package dev.frost819.newbv.app.ui.component.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.layout
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import dev.frost819.newbv.app.util.SpriteFrame
import dev.frost819.newbv.app.util.VideoShotImageCache
import dev.frost819.newbv.app.util.getSpriteFrame
import dev.frost819.newbv.biliapi.entity.video.VideoShot
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.core.util.onFailureExceptCancellation
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private val logger = Loggers.get("VideoShot")

/**
 * Seek 缩略图预览。
 *
 * 根据当前 seek 位置从 [VideoShot] 的 sprite sheet 中提取对应帧并显示。
 * 缩略图水平位置根据播放进度计算，两端通过 [coercedOffset] 防止越界。
 *
 * @param modifier 修饰符
 * @param videoShot 视频缩略图数据
 * @param imageCache 图片解码缓存
 * @param position 当前 seek 位置（毫秒）
 * @param duration 视频总时长（毫秒）
 * @param coercedOffset 水平位置边界偏移（dp），防止缩略图在两端超出屏幕
 */
@Composable
fun VideoShot(
    modifier: Modifier = Modifier,
    videoShot: VideoShot,
    imageCache: VideoShotImageCache,
    position: Long,
    duration: Long,
    coercedOffset: Dp = 0.dp,
) {
    var spriteFrame by remember { mutableStateOf<SpriteFrame?>(null) }

    Box(modifier = modifier.fillMaxWidth()) {
        LaunchedEffect(position) {
            delay(16)
            // 取不到帧（这张雪碧图没下载到、数据对不上）就清掉上一帧：停着一张和目标时刻对不上的图，比没有更糟。
            // 这里跑在组合的协程里，抛出去的异常会让整个应用崩溃，所以一律落成 null
            spriteFrame =
                runCatching { videoShot.getSpriteFrame(position.toInt() / 1000, imageCache) }
                    .onFailureExceptCancellation { logger.warn(it) { "resolve seek preview frame failed" } }
                    .getOrNull()
        }

        spriteFrame?.let { frame ->
            VideoShotImage(
                modifier =
                    Modifier
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints)

                            val containerWidthPx = constraints.maxWidth
                            val imageWidthPx = placeable.width
                            val coercedOffsetPx = coercedOffset.roundToPx()

                            val xPosition =
                                if (duration <= 0L) {
                                    0
                                } else {
                                    val progress = position.toDouble() / duration.toDouble()
                                    val rawOffset = (-imageWidthPx / 2.0) + (containerWidthPx * progress)

                                    val minOffset = coercedOffsetPx.toDouble()
                                    val maxOffset =
                                        (containerWidthPx - imageWidthPx - coercedOffsetPx).toDouble()

                                    rawOffset.coerceIn(minOffset, maxOffset).toInt()
                                }

                            layout(placeable.width, placeable.height) {
                                placeable.placeRelative(x = xPosition, y = 0)
                            }
                        },
                spriteFrame = frame,
            )
        }
    }
}

/**
 * 渲染一帧预览缩略图。
 *
 * [spriteFrame] 只带目标格的位图（见 [getSpriteFrame]），整格画出来即可。
 * 帧高度固定 100dp，宽度按宽高比自适应。
 *
 * @param modifier 修饰符
 * @param spriteFrame 要显示的那一帧
 */
@Composable
fun VideoShotImage(
    modifier: Modifier = Modifier,
    spriteFrame: SpriteFrame,
) {
    val aspectRatio = spriteFrame.frame.width.toFloat() / spriteFrame.frame.height

    Spacer(
        modifier =
            modifier
                .height(100.dp)
                .aspectRatio(aspectRatio)
                .shadow(4.dp, MaterialTheme.shapes.large)
                .clip(MaterialTheme.shapes.large)
                .drawBehind {
                    drawImage(
                        image = spriteFrame.frame,
                        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                        filterQuality = FilterQuality.Low,
                    )
                },
    )
}

// region Previews

@Preview(device = "id:tv_1080p")
@Composable
private fun VideoShotPreview() {
    MaterialTheme {
        VideoShot(
            videoShot =
                VideoShot(
                    times = emptyList(),
                    imageCountX = 0,
                    imageCountY = 0,
                    imageWidth = 0,
                    imageHeight = 0,
                    images = emptyList(),
                ),
            imageCache = VideoShotImageCache(),
            position = 234_000L,
            duration = 1234_000L,
        )
    }
}

// endregion
