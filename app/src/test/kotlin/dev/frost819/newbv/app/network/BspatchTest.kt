package dev.frost819.newbv.app.network

import com.google.common.truth.Truth.assertThat
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.random.Random

/**
 * [Bspatch] 的单元测试。
 *
 * 本机没有 bsdiff 工具，差量包由测试按 BSDIFF40 格式自己拼：控制流、diff、extra 三段 bzip2 压缩后接在头部后面。
 * 拼出来的包覆盖 bspatch 的三条路径（逐字节加法、原样插入、旧文件指针偏移）和分块读取；
 * 校验类用例把各段长度改坏，确认只会抛 IllegalArgumentException，不会越界或死循环。
 */
class BspatchTest {
    @Test
    fun `applies a patch that only uses the extra stream`() {
        val old = Random.nextBytes(1_000)
        val new = Random.nextBytes(2_500)
        val patch = buildPatch(old, new, listOf(Block(0, new.size.toLong(), 0)))

        assertThat(Bspatch.apply(old, patch)).isEqualTo(new)
    }

    @Test
    fun `applies add insert and seek in one patch`() {
        val old = ByteArray(100) { it.toByte() }
        // 新文件：旧文件前 50 字节各加 1，插入 5 个固定字节，再接旧文件第 70..100 字节各加 1
        val new =
            ByteArray(50) { (old[it] + 1).toByte() } +
                byteArrayOf(9, 8, 7, 6, 5) +
                ByteArray(30) { (old[70 + it] + 1).toByte() }
        val patch =
            buildPatch(
                old,
                new,
                listOf(
                    Block(add = 50, insert = 5, seek = 20),
                    Block(add = 30, insert = 0, seek = 0),
                ),
            )

        assertThat(Bspatch.apply(old, patch)).isEqualTo(new)
    }

    @Test
    fun `reads add and insert blocks across chunk boundaries`() {
        // 加法块 600 KB，超过内部 256 KB 的分块；extra 也要跨块
        val old = Random.nextBytes(600 * 1024)
        val new = ByteArray(old.size + 300 * 1024)
        for (i in old.indices) new[i] = (old[i] + 3).toByte()
        for (i in old.size until new.size) new[i] = (i % 251).toByte()
        val patch = buildPatch(old, new, listOf(Block(old.size.toLong(), (new.size - old.size).toLong(), 0)))

        assertThat(Bspatch.apply(old, patch)).isEqualTo(new)
    }

    @Test
    fun `round-trips random pairs built by a naive producer`() {
        repeat(20) {
            val old = Random.nextBytes(Random.nextInt(0, 5_000))
            val new = Random.nextBytes(Random.nextInt(0, 5_000))
            val add = minOf(old.size, new.size).toLong()
            val patch = buildPatch(old, new, listOf(Block(add, new.size - add, 0)))
            assertThat(Bspatch.apply(old, patch)).isEqualTo(new)
        }
    }

    @Test
    fun `empty old and new files round-trip`() {
        assertThat(
            Bspatch.apply(ByteArray(0), buildPatch(ByteArray(0), ByteArray(0), emptyList())),
        ).isEqualTo(ByteArray(0))
    }

    @Test
    fun `rejects input without the magic`() {
        val patch = buildPatch(byteArrayOf(1), byteArrayOf(2), listOf(Block(0, 1, 0)))
        val broken = patch.copyOf().also { it[0] = 'X'.code.toByte() }
        assertThrows<IllegalArgumentException> { Bspatch.apply(byteArrayOf(1), broken) }
        assertThrows<IllegalArgumentException> { Bspatch.apply(byteArrayOf(1), ByteArray(3)) }
    }

    @Test
    fun `rejects a header whose lengths exceed the patch`() {
        val patch = buildPatch(byteArrayOf(1, 2), byteArrayOf(3), listOf(Block(0, 1, 0)))
        // 控制流长度改成比整个包还大
        val broken = patch.copyOf()
        ByteBuffer.wrap(broken).putLong(8, Long.MAX_VALUE / 4)
        assertThrows<IllegalArgumentException> { Bspatch.apply(byteArrayOf(1, 2), broken) }
    }

    @Test
    fun `rejects a negative new size`() {
        val patch = buildPatch(byteArrayOf(1, 2), byteArrayOf(3), listOf(Block(0, 1, 0)))
        val broken = patch.copyOf()
        ByteBuffer.wrap(broken).putLong(24, -1L)
        assertThrows<IllegalArgumentException> { Bspatch.apply(byteArrayOf(1, 2), broken) }
    }

    @Test
    fun `rejects a block that reads past the old file`() {
        val old = ByteArray(10)
        val new = ByteArray(30)
        val patch = buildPatch(old, new, listOf(Block(add = 20, insert = 10, seek = 0)))
        assertThrows<IllegalArgumentException> { Bspatch.apply(old, patch) }
    }

    @Test
    fun `rejects a block that writes past the new size`() {
        val old = ByteArray(10)
        val new = ByteArray(5)
        // 头部声明新文件 5 字节，控制流却要写 20 字节
        val patch = buildPatch(old, new, listOf(Block(add = 10, insert = 10, seek = 0)), strict = false)
        assertThrows<IllegalArgumentException> { Bspatch.apply(old, patch) }
    }

    @Test
    fun `rejects an extra stream that ends early`() {
        // 头部说新文件 20 字节、控制流要插 20 字节，extra 却只压了 10 字节
        val old = ByteArray(0)
        val new = ByteArray(10) { 7 }
        val patch = buildPatch(old, new, listOf(Block(0, 20, 0)), strict = false)
        ByteBuffer.wrap(patch).putLong(24, 20L)
        assertThrows<java.io.EOFException> { Bspatch.apply(old, patch) }
    }

    @Test
    fun `rejects a control stream that ends before the new file is complete`() {
        // 头部说新文件 15 字节，控制流只够写出 10 字节
        val old = ByteArray(0)
        val new = ByteArray(10) { 7 }
        val patch = buildPatch(old, new, listOf(Block(0, 10, 0)))
        ByteBuffer.wrap(patch).putLong(24, 15L)
        assertThrows<java.io.EOFException> { Bspatch.apply(old, patch) }
    }

    /** 控制流三元组：加法长度、插入长度、旧文件偏移。 */
    private data class Block(
        val add: Long,
        val insert: Long,
        val seek: Long,
    )

    /**
     * 按 BSDIFF40 格式拼一个差量包：diff 与 extra 由 [blocks] 和两个文件推出来
     * （调用方保证 [blocks] 描述的正是从 [old] 到 [new] 的变换）。
     */
    private fun buildPatch(
        old: ByteArray,
        new: ByteArray,
        blocks: List<Block>,
        strict: Boolean = true,
    ): ByteArray {
        val control = ByteBuffer.allocate(blocks.size * 24)
        val diff = ByteArrayOutputStream()
        val extra = ByteArrayOutputStream()
        var oldPosition = 0
        var newPosition = 0
        for (block in blocks) {
            control.putLong(block.add).putLong(block.insert).putLong(block.seek)
            // 故意构造的非法三元组会越界：读到哪算哪，剩下的补 0，让被测代码自己去拒绝
            repeat(block.add.toInt()) { i ->
                val a = new.getOrNull(newPosition + i)?.toInt() ?: 0
                val b = old.getOrNull(oldPosition + i)?.toInt() ?: 0
                diff.write((a - b) and 0xFF)
            }
            val available = (new.size - newPosition - block.add.toInt()).coerceAtLeast(0)
            val insert = minOf(block.insert.toInt(), available)
            if (insert > 0) extra.write(new, newPosition + block.add.toInt(), insert)
            oldPosition += (block.add + block.seek).toInt()
            newPosition += (block.add + block.insert).toInt()
        }
        if (strict) check(newPosition == new.size) { "test blocks do not rebuild new ($newPosition vs ${new.size})" }

        val controlBytes = bzip2(control.array())
        val diffBytes = bzip2(diff.toByteArray())
        val extraBytes = bzip2(extra.toByteArray())
        val header =
            ByteBuffer
                .allocate(32)
                .put("BSDIFF40".toByteArray(Charsets.US_ASCII))
                .putLong(controlBytes.size.toLong())
                .putLong(diffBytes.size.toLong())
                .putLong(new.size.toLong())
        return header.array() + controlBytes + diffBytes + extraBytes
    }

    private fun bzip2(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        BZip2CompressorOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }
}
