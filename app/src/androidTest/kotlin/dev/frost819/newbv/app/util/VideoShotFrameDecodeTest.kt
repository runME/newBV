package dev.frost819.newbv.app.util

import android.graphics.Bitmap
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.biliapi.entity.video.VideoShot
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/**
 * [getSpriteFrame] 与 [VideoShotImageCache] 的插桩测试。
 *
 * 取帧走系统的 `BitmapRegionDecoder`，只能在设备上验证。用 Canvas 画一张 2×2 的彩格雪碧图压成 JPEG，
 * 检查每一格解出来的像素、缓存键与坏数据的表现。JPEG 有损，颜色按通道留容差比较。
 */
@RunWith(AndroidJUnit4::class)
class VideoShotFrameDecodeTest {
    private val cellSize = 20

    // 左上、右上、左下、右下
    private val sheetOneColors = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.WHITE)
    private val sheetTwoColors = listOf(Color.WHITE, Color.BLUE, Color.GREEN, Color.RED)

    /**
     * 画一张每格纯色的网格图并压成 JPEG。
     *
     * @param colors 每格的颜色，按行优先循环取用
     * @param columns 横向格数
     * @param rows 纵向格数
     * @param cellPx 单格边长（像素）
     */
    private fun gridJpeg(
        colors: List<Int>,
        columns: Int = 2,
        rows: Int = 2,
        cellPx: Int = cellSize,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(columns * cellPx, rows * cellPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint()
        for (index in 0 until columns * rows) {
            paint.color = colors[index % colors.size]
            val left = (index % columns) * cellPx
            val top = (index / columns) * cellPx
            canvas.drawRect(
                left.toFloat(),
                top.toFloat(),
                (left + cellPx).toFloat(),
                (top + cellPx).toFloat(),
                paint,
            )
        }
        val bytes =
            ByteArrayOutputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 100, out)
                out.toByteArray()
            }
        bitmap.recycle()
        return bytes
    }

    /** 2×2 网格的 [VideoShot]，帧起点默认依次是 0、1、2、… 秒 */
    private fun videoShot(
        images: List<ByteArray?>,
        columns: Int = 2,
        rows: Int = 2,
        times: List<Int> = List(images.size * columns * rows) { it },
    ): VideoShot =
        VideoShot(
            times = times.map { it.toUShort() },
            images = images,
            imageCountX = columns,
            imageCountY = rows,
            imageWidth = cellSize,
            imageHeight = cellSize,
        )

    /** asImageBitmap() 每次都新包一层，判断是不是缓存里的同一张要比底层的 Bitmap */
    private fun bitmapOf(frame: SpriteFrame): Bitmap = frame.frame.asAndroidBitmap()

    private fun centerPixel(frame: SpriteFrame): Int =
        frame.frame.asAndroidBitmap().getPixel(frame.frame.width / 2, frame.frame.height / 2)

    private fun assertColorNear(
        pixel: Int,
        expected: Int,
        tolerance: Int = COLOR_TOLERANCE,
    ) {
        assertThat(Color.red(pixel)).isWithin(tolerance).of(Color.red(expected))
        assertThat(Color.green(pixel)).isWithin(tolerance).of(Color.green(expected))
        assertThat(Color.blue(pixel)).isWithin(tolerance).of(Color.blue(expected))
    }

    @Test
    fun eachCellDecodesToItsOwnPixels() {
        runBlocking {
            val shot = videoShot(listOf(gridJpeg(sheetOneColors)))
            val cache = VideoShotImageCache()

            for (time in sheetOneColors.indices) {
                val frame = requireNotNull(shot.getSpriteFrame(time, cache)) { "frame at $time s should resolve" }

                // 只解出这一格，不是整张雪碧图
                assertThat(frame.frame.width).isEqualTo(cellSize)
                assertThat(frame.frame.height).isEqualTo(cellSize)
                assertColorNear(centerPixel(frame), sheetOneColors[time])
            }
        }
    }

    @Test
    fun frameCoveringTargetTimeIsChosen() {
        runBlocking {
            val shot = videoShot(listOf(gridJpeg(sheetOneColors)), times = listOf(0, 10, 20, 30))

            val frame = requireNotNull(shot.getSpriteFrame(15, VideoShotImageCache()))

            // 15 秒落在第 1 帧覆盖的 [10, 20) 里：右上格
            assertColorNear(centerPixel(frame), sheetOneColors[1])
        }
    }

    @Test
    fun sameFrameIsDecodedOnce() {
        runBlocking {
            val shot = videoShot(listOf(gridJpeg(sheetOneColors)))
            val cache = VideoShotImageCache()

            val first = requireNotNull(shot.getSpriteFrame(0, cache))
            val second = requireNotNull(shot.getSpriteFrame(0, cache))

            assertThat(bitmapOf(second)).isSameInstanceAs(bitmapOf(first))
        }
    }

    @Test
    fun framesAcrossSheetsUseTheirOwnSheetAndCacheSlot() {
        runBlocking {
            // 第二张雪碧图的配色顺序反过来：取错张、或者缓存键只带格号，都会拿到第一张的颜色
            val shot = videoShot(listOf(gridJpeg(sheetOneColors), gridJpeg(sheetTwoColors)))
            val cache = VideoShotImageCache()

            val firstSheetFrame = requireNotNull(shot.getSpriteFrame(0, cache))
            val secondSheetFrame = requireNotNull(shot.getSpriteFrame(4, cache))
            val lastFrame = requireNotNull(shot.getSpriteFrame(7, cache))

            assertColorNear(centerPixel(firstSheetFrame), Color.RED)
            assertColorNear(centerPixel(secondSheetFrame), Color.WHITE)
            assertColorNear(centerPixel(lastFrame), Color.RED)
            // 第 0 帧与第 7 帧都是红色，但来自不同的格，必须是两张位图
            assertThat(bitmapOf(lastFrame)).isNotSameInstanceAs(bitmapOf(firstSheetFrame))
        }
    }

    @Test
    fun concurrentRequestsForTheSameFrameShareOneDecode() {
        runBlocking {
            val shot = videoShot(listOf(gridJpeg(sheetOneColors)))
            val cache = VideoShotImageCache()

            val frames = (1..8).map { async { shot.getSpriteFrame(2, cache) } }.awaitAll()

            val first = requireNotNull(frames.first())
            frames.forEach { assertThat(bitmapOf(requireNotNull(it))).isSameInstanceAs(bitmapOf(first)) }
        }
    }

    @Test
    fun cacheOverBudgetDoesNotKeepFrames() {
        runBlocking {
            val shot = videoShot(listOf(gridJpeg(sheetOneColors)))
            val cache = VideoShotImageCache(maxBytes = 1)

            val first = requireNotNull(shot.getSpriteFrame(0, cache))
            val second = requireNotNull(shot.getSpriteFrame(0, cache))

            // 1 字节装不下任何一格：每次都重新解码，但帧照常取得到
            assertThat(bitmapOf(second)).isNotSameInstanceAs(bitmapOf(first))
            assertColorNear(centerPixel(second), Color.RED)
        }
    }

    @Test
    fun missingSheetResolvesToNull() {
        runBlocking {
            val shot = videoShot(listOf(null))

            assertThat(shot.getSpriteFrame(0, VideoShotImageCache())).isNull()
        }
    }

    @Test
    fun corruptSheetResolvesToNullWithoutThrowing() {
        runBlocking {
            val shot = videoShot(listOf(byteArrayOf(1, 2, 3, 4, 5)))
            val cache = VideoShotImageCache()

            assertThat(shot.getSpriteFrame(0, cache)).isNull()
            // 失败不进缓存：再取一次还是 null，也不会抛
            assertThat(shot.getSpriteFrame(0, cache)).isNull()
        }
    }

    @Test
    fun imageSmallerThanItsGridResolvesToNull() {
        runBlocking {
            // 3×3 的图声称是 4×4 格：每格不足 1 像素
            val shot =
                videoShot(
                    listOf(gridJpeg(listOf(Color.GRAY), columns = 1, rows = 1, cellPx = 3)),
                    columns = 4,
                    rows = 4,
                )

            assertThat(shot.getSpriteFrame(0, VideoShotImageCache())).isNull()
        }
    }

    @Test
    @Suppress("DEPRECATION")
    fun legacyOverloadDecodesTheSameCell() {
        // Android 12 以下走的是带 isShareable 的四参重载（三参版是 API 31 才加的）。
        // 新系统上四参版还在，只是标了弃用：用它把这条分支的调用方式验一遍，isShareable=false 让解码器自己拷数据
        val sheet = gridJpeg(sheetOneColors)
        val decoder = requireNotNull(BitmapRegionDecoder.newInstance(sheet, 0, sheet.size, false))
        val cell =
            try {
                decoder.decodeRegion(Rect(cellSize, 0, cellSize * 2, cellSize), VideoShotImageCache.decodeOptions)
            } finally {
                decoder.recycle()
            }

        assertThat(cell.width).isEqualTo(cellSize)
        assertThat(cell.height).isEqualTo(cellSize)
        assertColorNear(cell.getPixel(cellSize / 2, cellSize / 2), sheetOneColors[1])
    }

    @Test
    fun decodeRejectsCellIndexOutsideTheGrid() {
        val sheet = gridJpeg(sheetOneColors)

        assertThat(decodeSpriteCell(sheet, cellIndex = 4, columns = 2, rows = 2)).isNull()
        assertThat(decodeSpriteCell(sheet, cellIndex = -1, columns = 2, rows = 2)).isNull()
        assertThat(decodeSpriteCell(sheet, cellIndex = 0, columns = 0, rows = 2)).isNull()
    }

    private companion object {
        /** JPEG 有损加 RGB_565 量化，各通道允许的偏差 */
        const val COLOR_TOLERANCE = 40
    }
}
