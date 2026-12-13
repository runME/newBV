package dev.frost819.newbv.biliapi.entity.video

import dev.frost819.newbv.biliapi.http.BiliHttpApi
import dev.frost819.newbv.biliapi.util.BiliLogger
import dev.frost819.newbv.biliapi.util.onFailureExceptCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.DataInputStream

/**
 * 进度条预览缩略图（雪碧图）。
 *
 * B 站把视频按固定间隔截帧，每 [imageCountX] × [imageCountY] 格拼成一张雪碧图，多张雪碧图按顺序排下来。
 * 第 i 帧的起点是 [times] 的第 i 项（秒），画面覆盖到下一帧的起点为止；它在第 `i / (imageCountX * imageCountY)`
 * 张雪碧图上的第 `i % (imageCountX * imageCountY)` 格（按行优先数）。
 *
 * @property times 每一帧的起始时间（秒），下标就是帧号；最多到 [images] 装得下的帧数
 * @property images 雪碧图的图片数据，按顺序排列；某一张下载失败时为 null，落在它上面的帧取不到
 * @property imageCountX 每张雪碧图横向的格数
 * @property imageCountY 每张雪碧图纵向的格数
 * @property imageWidth 单格宽度（像素），接口给的参考值
 * @property imageHeight 单格高度（像素），接口给的参考值
 */
data class VideoShot(
    val times: List<UShort>,
    val images: List<ByteArray?>,
    val imageCountX: Int,
    val imageCountY: Int,
    val imageWidth: Int,
    val imageHeight: Int,
) {
    companion object {
        private val logger = BiliLogger

        /**
         * 下载并整理接口返回的雪碧图信息；拿不到可用的数据时返回 null，不影响播放。
         *
         * 先取时间表（`pvdata`，几十字节到几十 KB）：时间表拿不到，雪碧图就不必再下载。
         * 雪碧图某一张下载失败只让落在它上面的帧取不到（对应位置留 null），不丢掉整个预览；
         * 全部失败才视为没有预览。时间表比雪碧图装得下的帧多时，只保留前面那一段。
         *
         * @param videoShot 接口返回的原始数据
         * @return 可直接取帧的 [VideoShot]；没有雪碧图、网格不合法、时间表拿不到或解析不出时为 null
         */
        suspend fun fromVideoShot(videoShot: dev.frost819.newbv.biliapi.http.entity.video.VideoShot): VideoShot? =
            withContext(Dispatchers.IO) {
                val columns = videoShot.imgXLen
                val rows = videoShot.imgYLen
                if (videoShot.image.isEmpty() || columns <= 0 || rows <= 0) {
                    logger.warn { "video shot is unusable: images=${videoShot.image.size}, grid=${columns}x$rows" }
                    return@withContext null
                }

                val timeBinary =
                    videoShot.pvData
                        ?.let { pvData ->
                            downloadOrNull(pvData, warnOnFailure = true, "download video shot times binary failed")
                        }
                        ?: return@withContext null
                val frameTimes = parseFrameTimes(timeBinary).take(videoShot.image.size * columns * rows)
                if (frameTimes.isEmpty()) {
                    logger.warn { "video shot has no frame times" }
                    return@withContext null
                }

                val images =
                    videoShot.image
                        .map { imageUrl ->
                            async {
                                downloadOrNull(
                                    imageUrl,
                                    warnOnFailure = false,
                                    "download video shot image failed",
                                )
                            }
                        }.awaitAll()
                if (images.all { it == null }) {
                    logger.warn { "download video shot images failed: ${images.size}/${images.size}" }
                    return@withContext null
                }

                VideoShot(
                    times = frameTimes,
                    images = images,
                    imageCountX = columns,
                    imageCountY = rows,
                    imageWidth = videoShot.imgXSize,
                    imageHeight = videoShot.imgYSize,
                )
            }

        /** 下载一个文件；失败只记日志并返回 null，取消照常向上抛。 */
        private suspend fun downloadOrNull(
            url: String,
            warnOnFailure: Boolean,
            message: String,
        ): ByteArray? =
            runCatching { BiliHttpApi.download(url) }
                .onFailureExceptCancellation { error ->
                    if (warnOnFailure) {
                        logger.warn(error) { message }
                    } else {
                        logger.debug(error) { message }
                    }
                }.getOrNull()

        /**
         * 解析时间表。
         *
         * 时间表是大端的 uint16 数组：第一项恒为 0，不是任何一帧的起点；从第二项起依次是各帧的起点（秒）。
         * 长度不是 2 的倍数（数据被截断）时整个作废，返回空列表。
         */
        private fun parseFrameTimes(timeBinary: ByteArray): List<UShort> {
            if (timeBinary.size < 2) return emptyList()
            val parsed =
                runCatching {
                    DataInputStream(ByteArrayInputStream(timeBinary)).use { stream ->
                        buildList {
                            while (stream.available() > 0) {
                                add(stream.readUnsignedShort().toUShort())
                            }
                        }
                    }
                }.onFailure {
                    logger.warn(it) { "parse video shot times binary failed" }
                }.getOrDefault(emptyList())
            return parsed.drop(1)
        }
    }
}
