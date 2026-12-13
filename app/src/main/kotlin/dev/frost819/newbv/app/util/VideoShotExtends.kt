package dev.frost819.newbv.app.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.frost819.newbv.biliapi.entity.video.VideoShot
import dev.frost819.newbv.core.log.Loggers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private val logger = Loggers.get("VideoShotExtends")

/**
 * 目标时刻落在哪一帧上。
 *
 * 第 i 帧的画面覆盖 [times[i], times[i+1])，所以取起点不晚于目标的最后一帧；
 * 目标早于第一帧的起点时取第一帧。原先取的是「第一个不早于目标的起点」，
 * 目标落在两帧之间时会选到后一帧，隔着 3 米看就是预览图比进度条快了一格。
 *
 * @param timeSec 目标时间（秒）；超过 uint16 上限（约 18 小时）时按最后一帧算
 * @return 帧下标；没有任何帧起点时为 null
 */
fun VideoShot.frameIndexAt(timeSec: Int): Int? {
    if (times.isEmpty()) return null
    val target = timeSec.coerceIn(0, UShort.MAX_VALUE.toInt()).toUShort()
    val found = times.binarySearch(target)
    if (found >= 0) return found
    // 没有正好相等的起点：found 是插入点取反减一，插入点之前的那一帧正覆盖着目标
    val insertionPoint = -(found + 1)
    return (insertionPoint - 1).coerceAtLeast(0)
}

/**
 * 目标帧在雪碧图网格里的位置。
 *
 * @property sheetIndex 第几张雪碧图
 * @property cellIndex 雪碧图上的第几格（按行优先数）
 */
data class SpriteCell(
    val sheetIndex: Int,
    val cellIndex: Int,
)

/**
 * 目标时刻的帧落在哪张雪碧图的哪一格。
 *
 * @param timeSec 目标时间（秒）
 * @return 帧的位置；网格不合法（格数不是正数）或没有任何帧起点时为 null
 */
fun VideoShot.locateFrame(timeSec: Int): SpriteCell? {
    val cellsPerSheet = imageCountX * imageCountY
    if (cellsPerSheet <= 0) return null
    val index = frameIndexAt(timeSec) ?: return null
    return SpriteCell(
        sheetIndex = index / cellsPerSheet,
        cellIndex = index % cellsPerSheet,
    )
}

/**
 * 从雪碧图里取出目标时刻的那一帧。
 *
 * 帧所在的雪碧图没下载到、数据解码不出来、网格与图片对不上时都返回 null：预览是锦上添花，
 * 取不到就不显示，不能让正在播放的视频跟着出错。
 *
 * @param time 目标时间（秒）
 * @param cache 预览帧的解码缓存
 * @return 缩略图帧信息；取不到时为 null
 */
suspend fun VideoShot.getSpriteFrame(
    time: Int,
    cache: VideoShotImageCache,
): SpriteFrame? {
    val cell = locateFrame(time) ?: return null
    val sheetData = images.getOrNull(cell.sheetIndex) ?: return null
    // 帧下标在同一个 VideoShot 里唯一，直接当缓存键
    val frameIndex = cell.sheetIndex * imageCountX * imageCountY + cell.cellIndex
    val bitmap =
        cache.getOrDecodeCell(frameIndex) {
            decodeSpriteCell(sheetData, cell.cellIndex, imageCountX, imageCountY)
        } ?: return null
    return SpriteFrame(frame = bitmap.asImageBitmap())
}

/**
 * 只解码雪碧图上的第 [cellIndex] 格。
 *
 * 新形态的雪碧图是 4800×2700（10×10 格、单格 480×270），整张按 RGB_565 解码要 26 MB，
 * 而预览一次只显示一格（约 0.25 MB）。[BitmapRegionDecoder] 只解出目标格所在的区域，
 * 内存峰值从整张降到一格，也不必为看一格付整张解码的 CPU。
 *
 * 格子尺寸按图片实际宽高除以格数算，不信接口给的参考值 [VideoShot.imageWidth]：
 * 图片比它声称的格数还小（切出来不足 1 像素）、数据不是一张能解码的图片、下标越界、
 * 解码过程出错时都返回 null，不抛异常。
 *
 * @param sheetData 雪碧图的图片数据
 * @param cellIndex 第几格（按行优先数）
 * @param columns 横向格数
 * @param rows 纵向格数
 * @return 该格的位图（RGB_565）；取不到时为 null
 */
internal fun decodeSpriteCell(
    sheetData: ByteArray,
    cellIndex: Int,
    columns: Int,
    rows: Int,
): Bitmap? {
    if (columns <= 0 || rows <= 0 || cellIndex !in 0 until columns * rows) return null
    // 数据不是图片时 newInstance 抛 IOException（Android 14 实测），不是返回 null，所以整段都得兜住
    return runCatching {
        // 三参的 newInstance(byte[], int, int) 是 Android 12 才加的，之前只有带 isShareable 的四参版；
        // 直接调三参版在 Android 12 以下会 NoSuchMethodError，老电视盒子上预览就全没了
        val created =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                BitmapRegionDecoder.newInstance(sheetData, 0, sheetData.size)
            } else {
                @Suppress("DEPRECATION")
                BitmapRegionDecoder.newInstance(sheetData, 0, sheetData.size, false)
            }
        // compileSdk 的桩把返回值标成 @NonNull，可 Android 12 以前的实现解不出图片时返回 null（当时的 javadoc 原话），
        // 所以这里要真的判一次空；requireNotNull 抛出的异常由下面的 onFailure 接住
        val decoder = requireNotNull(created) { "BitmapRegionDecoder.newInstance returned null" }
        try {
            val cellWidth = decoder.width / columns
            val cellHeight = decoder.height / rows
            // 图片比它声称的格数还小：切出来的格子不足 1 像素，数据对不上
            if (cellWidth <= 0 || cellHeight <= 0) return null

            val left = (cellIndex % columns) * cellWidth
            val top = (cellIndex / columns) * cellHeight
            decoder.decodeRegion(
                Rect(left, top, left + cellWidth, top + cellHeight),
                VideoShotImageCache.decodeOptions,
            )
        } finally {
            decoder.recycle()
        }
    }.onFailure { error ->
        logger.debug { "decode video shot cell $cellIndex failed (${sheetData.size} bytes): $error" }
    }.getOrNull()
}

/**
 * 预览缩略图（单格）的解码缓存。
 *
 * 按位图实际占用字节数计容量的 LRU，默认 [DEFAULT_MAX_BYTES]：新形态单格 480×270 的 RGB_565 约 0.25 MB，
 * 能装下三十来格，拖动进度条来回经过同一格时不必重新解码。
 * 解码用一把 [Mutex] 串行化：同一格的并发请求，后到的那次等锁出来直接命中缓存；
 * 持锁的一方被取消（用户继续拖动，上一轮取帧作废）也不会连累等锁的下一轮。
 *
 * @param maxBytes 最多缓存多少字节的位图
 */
class VideoShotImageCache(
    maxBytes: Int = DEFAULT_MAX_BYTES,
) {
    private val memoryCache =
        object : LruCache<Int, Bitmap>(maxBytes) {
            override fun sizeOf(
                key: Int,
                value: Bitmap,
            ): Int = value.allocationByteCount
        }
    private val decodeMutex = Mutex()

    /**
     * 取第 [frameIndex] 帧：缓存里有就直接返回，没有就调 [decode] 解码一格并放进缓存。
     *
     * @param frameIndex 帧下标（在同一个 [VideoShot] 内唯一）
     * @param decode 解码函数，在 IO 线程上执行；返回 null 表示这帧取不到（不进缓存，免得把一次失败钉死）
     * @return 该帧的位图；解码不出时为 null
     */
    suspend fun getOrDecodeCell(
        frameIndex: Int,
        decode: () -> Bitmap?,
    ): Bitmap? {
        memoryCache.get(frameIndex)?.let { return it }
        return decodeMutex.withLock {
            // 等锁期间可能已经有人把这一格解码好了
            memoryCache.get(frameIndex)
                ?: withContext(Dispatchers.IO) { decode() }?.also { memoryCache.put(frameIndex, it) }
        }
    }

    companion object {
        /** 默认缓存的位图总字节数上限（8 MB） */
        const val DEFAULT_MAX_BYTES: Int = 8 * 1024 * 1024

        /** 雪碧图的解码参数：预览没有透明通道，用 RGB_565 省一半内存；不按屏幕密度缩放 */
        internal val decodeOptions =
            BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
                inScaled = false
            }
    }
}

/**
 * 预览缩略图的一帧。
 *
 * @property frame 雪碧图上目标格的位图，只含这一格
 */
data class SpriteFrame(
    val frame: ImageBitmap,
)
