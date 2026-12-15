package dev.frost819.newbv.app.network

import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream

/**
 * bspatch 的纯 Kotlin 实现：把 bsdiff 产出的差量包应用到旧文件上得到新文件。
 *
 * 差量更新给网络差的电视用户省流量：Release 里附带的 `.bsdiff` 通常只有整包的 5%–15%。
 * 格式（BSDIFF40）：
 *
 * ```
 * "BSDIFF40" | int64 controlLen | int64 diffLen | int64 newSize
 * bzip2(control) | bzip2(diff) | bzip2(extra)
 * ```
 *
 * control 是一串 (int64 加法长度, int64 插入长度, int64 旧文件偏移) 三元组：从旧文件读「加法长度」个字节，
 * 逐字节加上 diff 里的对应字节写进新文件；再把 extra 里的「插入长度」个字节原样接上；
 * 最后按「旧文件偏移」（有符号）挪动旧文件指针。
 *
 * 任何长度越界、流提前结束、魔数不对都抛 [IllegalArgumentException]：差量包是镜像站转发的，
 * 坏了就让调用方回退到整包下载，不能把半个 APK 交给安装器。
 *
 * 实现只依赖 commons-compress 的 bzip2 解压（Android 没有 bzip2），其余是顺序读写；
 * 旧包 + 新包都在内存里，8 MB 左右的 APK 在电视盒子上不是问题。
 */
internal object Bspatch {
    private val MAGIC = "BSDIFF40".toByteArray(Charsets.US_ASCII)

    /** 头部长度：魔数 8 字节 + 三个 int64。 */
    private const val HEADER_LENGTH = 8 + 3 * 8

    /** 单次读进内存做加法的最大块，避免把整段 diff 一次性展开成额外一份拷贝。 */
    private const val CHUNK_SIZE = 256 * 1024

    /**
     * 把 [patch] 应用到 [old] 上。
     *
     * @param old 旧文件（当前安装的 APK）
     * @param patch bsdiff 差量包
     * @return 新文件内容
     * @throws IllegalArgumentException 差量包不是 BSDIFF40、长度越界或流提前结束
     */
    fun apply(
        old: ByteArray,
        patch: ByteArray,
    ): ByteArray {
        require(patch.size >= HEADER_LENGTH && patch.copyOfRange(0, 8).contentEquals(MAGIC)) {
            "not a BSDIFF40 patch"
        }
        val header = DataInputStream(ByteArrayInputStream(patch, 8, 24))
        val controlLength = header.readLong()
        val diffLength = header.readLong()
        val newSize = header.readLong()
        require(controlLength >= 0 && diffLength >= 0 && newSize in 0..MAX_OUTPUT_BYTES) {
            "negative or oversized lengths in patch header"
        }
        require(HEADER_LENGTH + controlLength + diffLength <= patch.size) {
            "patch header lengths exceed the patch size"
        }
        // 上面的检查保证了这个值不超过 patch.size，可以安全地当索引用
        val extraStart = (HEADER_LENGTH + controlLength + diffLength).toInt()

        DataInputStream(bzip2(patch, 8 + 24, controlLength)).use { control ->
            DataInputStream(bzip2(patch, (8 + 24 + controlLength).toInt(), diffLength)).use { diff ->
                bzip2(patch, extraStart, (patch.size - extraStart).toLong()).use { extra ->
                    return applyBlocks(old, control, diff, extra, newSize)
                }
            }
        }
    }

    private fun applyBlocks(
        old: ByteArray,
        control: DataInputStream,
        diff: DataInputStream,
        extra: InputStream,
        newSize: Long,
    ): ByteArray {
        require(newSize <= Int.MAX_VALUE.toLong()) { "new file too large" }
        val output = ByteArray(newSize.toInt())
        var oldPosition = 0L
        var newPosition = 0L
        val addBuffer = ByteArray(CHUNK_SIZE)
        while (newPosition < newSize) {
            val addLength = control.readLong()
            val insertLength = control.readLong()
            val seek = control.readLong()
            require(addLength >= 0 && insertLength >= 0) { "negative block length" }
            require(newPosition + addLength + insertLength <= newSize) { "block exceeds new size" }
            require(oldPosition + addLength <= old.size) { "block exceeds old size" }
            require(oldPosition >= 0) { "old position before start" }

            var remaining = addLength
            var oldOffset = oldPosition
            var newOffset = newPosition
            while (remaining > 0) {
                val chunk = minOf(remaining, CHUNK_SIZE.toLong()).toInt()
                diff.readFully(addBuffer, 0, chunk)
                for (i in 0 until chunk) {
                    output[(newOffset + i).toInt()] = (old[(oldOffset + i).toInt()] + addBuffer[i]).toByte()
                }
                remaining -= chunk
                oldOffset += chunk
                newOffset += chunk
            }
            copyExact(extra, output, newPosition + addLength, insertLength)
            oldPosition += addLength + seek
            newPosition += addLength + insertLength
        }
        return output
    }

    private fun copyExact(
        source: InputStream,
        target: ByteArray,
        start: Long,
        length: Long,
    ) {
        var copied = 0L
        while (copied < length) {
            val read = source.read(target, (start + copied).toInt(), (length - copied).toInt().coerceAtMost(CHUNK_SIZE))
            if (read < 0) throw EOFException("extra stream ended early")
            copied += read
        }
    }

    private fun bzip2(
        patch: ByteArray,
        offset: Int,
        length: Long,
    ): InputStream = BZip2CompressorInputStream(ByteArrayInputStream(patch, offset, length.toInt()))

    /** 新文件的上限：APK 不可能超过这个数，超过说明头部被人改坏，提前拒绝而不是去分配内存。 */
    private const val MAX_OUTPUT_BYTES = 1L shl 32
}
