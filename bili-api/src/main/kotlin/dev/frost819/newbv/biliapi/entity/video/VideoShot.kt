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

        suspend fun fromVideoShot(videoShot: dev.frost819.newbv.biliapi.http.entity.video.VideoShot): VideoShot? =
            withContext(Dispatchers.IO) {
                val images =
                    videoShot.image
                        .map { imageUrl ->
                            async {
                                runCatching {
                                    BiliHttpApi.download(imageUrl)
                                }.onFailureExceptCancellation {
                                    logger.debug(it) { "download video shot image failed" }
                                }.getOrNull()
                            }
                        }.awaitAll()
                val failedImages = images.count { it == null }
                if (failedImages > 0) {
                    logger.warn { "download video shot images failed: $failedImages/${images.size}" }
                    return@withContext null
                }

                val timeBinary =
                    runCatching {
                        BiliHttpApi.download(
                            videoShot.pvData ?: throw IllegalStateException("pvData is null"),
                        )
                    }.onFailureExceptCancellation {
                        logger.warn(it) { "download video shot times binary failed" }
                        return@withContext null
                    }.getOrNull()

                val times = mutableListOf<UShort>()
                runCatching {
                    DataInputStream(ByteArrayInputStream(timeBinary)).use {
                        // if has next
                        while (it.available() > 0) {
                            times.add(it.readUnsignedShort().toUShort())
                        }
                    }
                }.onFailure {
                    logger.warn(it) { "parse video shot times binary failed" }
                    return@withContext null
                }

                return@withContext VideoShot(
                    times = times.drop(1),
                    images = images,
                    imageCountX = videoShot.imgXLen,
                    imageCountY = videoShot.imgYLen,
                    imageWidth = videoShot.imgXSize,
                    imageHeight = videoShot.imgYSize,
                )
            }
    }
}
