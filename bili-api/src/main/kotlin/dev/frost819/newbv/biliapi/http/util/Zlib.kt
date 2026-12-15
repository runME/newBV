package dev.frost819.newbv.biliapi.http.util

import io.ktor.utils.io.core.use
import org.brotli.dec.BrotliInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.Inflater

fun ByteArray.zlibCompress(): ByteArray {
    val output = ByteArray(this.size * 4)
    val compressor =
        Deflater().apply {
            setInput(this@zlibCompress)
            finish()
        }
    val compressedDataLength: Int = compressor.deflate(output)
    return output.copyOfRange(0, compressedDataLength)
}

/**
 * zlib 解压。
 *
 * 输入损坏时抛 `DataFormatException`（fuzz 用例保证不会是别的异常，见 `DanmakuSegFuzzTest`）；
 * `Inflater` 持有原生内存，成功失败都要 `end()`，所以放在 finally 里。
 */
fun ByteArray.zlibDecompress(): ByteArray {
    val outputStream = ByteArrayOutputStream()
    return outputStream.use {
        val buffer = ByteArray(1024)
        val inflater = Inflater()
        try {
            inflater.setInput(this)
            var count = -1
            while (count != 0) {
                count = inflater.inflate(buffer)
                outputStream.write(buffer, 0, count)
            }
        } finally {
            inflater.end()
        }
        outputStream.toByteArray()
    }
}

/**
 * Brotli 解压。
 *
 * B 站 WebSocket 直播弹幕协议 version=3 使用 brotli 压缩，
 * 解压后与 zlib 解压结果相同：一个或多个带头部的弹幕帧。
 */
fun ByteArray.brotliDecompress(): ByteArray {
    val outputStream = ByteArrayOutputStream()
    outputStream.use { out ->
        ByteArrayInputStream(this).use { input ->
            BrotliInputStream(input).use { brotliInput ->
                val buffer = ByteArray(1024)
                while (true) {
                    val read = brotliInput.read(buffer)
                    if (read == -1) break
                    out.write(buffer, 0, read)
                }
            }
        }
    }
    return outputStream.toByteArray()
}
