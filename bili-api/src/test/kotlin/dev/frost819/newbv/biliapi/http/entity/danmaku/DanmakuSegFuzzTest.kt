@file:OptIn(io.kotest.common.ExperimentalKotest::class)

package dev.frost819.newbv.biliapi.http.entity.danmaku

import bilibili.community.service.dm.v1.DanmakuElem
import bilibili.community.service.dm.v1.DmSegMobileReply
import com.google.common.truth.Truth.assertThat
import com.google.protobuf.InvalidProtocolBufferException
import dev.frost819.newbv.biliapi.http.util.brotliDecompress
import dev.frost819.newbv.biliapi.http.util.zlibCompress
import dev.frost819.newbv.biliapi.http.util.zlibDecompress
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.byte
import io.kotest.property.arbitrary.byteArray
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.string
import io.kotest.property.forAll
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.util.zip.DataFormatException

/**
 * 弹幕链路的 fuzz / 属性测试：坏数据不崩。
 *
 * seg.so 的解析入口（`DmSegMobileReply.parseFrom` + [toDanmakuDataList]）、zlib / brotli 解压、
 * 旧版 XML 的 `p` 属性解析，喂任意字节 / 任意字符串，只允许「解析成功」或「抛预想的解析异常」，
 * 不许出现别的异常（数组越界、负长度、数字格式……）。服务端偶发的半截响应、被网关改坏的字节，都走这条路。
 */
class DanmakuSegFuzzTest {
    /** 一段正常的 seg.so：三条弹幕。截断、翻转比特都以它为底。 */
    private val sample: ByteArray =
        DmSegMobileReply
            .newBuilder()
            .apply {
                repeat(3) { index ->
                    addElems(
                        DanmakuElem
                            .newBuilder()
                            .setId(1_000L + index)
                            .setProgress(1500 * (index + 1))
                            .setMode(1)
                            .setFontsize(25)
                            .setColor(0xFFFFFF)
                            .setCtime(1_700_000_000)
                            .setContent("弹幕$index"),
                    )
                }
            }.build()
            .toByteArray()

    /** 与 `BiliHttpApi.getDanmakuSeg` 同一条路径。 */
    private fun parse(bytes: ByteArray): Result<List<DanmakuData>> =
        runCatching { DmSegMobileReply.parseFrom(bytes).toDanmakuDataList() }

    @Test
    fun `random bytes either parse or fail with InvalidProtocolBufferException`() =
        runTest {
            forAll(PropTestConfig(iterations = 500), randomBytes(300)) { bytes ->
                parse(bytes).exceptionOrNull().let { it == null || it is InvalidProtocolBufferException }
            }
        }

    @Test
    fun `truncating a valid segment at any offset is safe`() =
        runTest {
            forAll(Arb.int(0..sample.size)) { length ->
                val result = parse(sample.copyOf(length))
                val failure = result.exceptionOrNull()
                failure == null && result.getOrThrow().size <= 3 || failure is InvalidProtocolBufferException
            }
        }

    @Test
    fun `flipping any single bit in a valid segment is safe`() =
        runTest {
            forAll(Arb.int(0 until sample.size), Arb.int(0..7)) { index, bit ->
                val bytes = sample.copyOf()
                bytes[index] = (bytes[index].toInt() xor (1 shl bit)).toByte()
                parse(bytes).exceptionOrNull().let { it == null || it is InvalidProtocolBufferException }
            }
        }

    @Test
    fun `zlib inflate of random bytes only fails with DataFormatException`() =
        runTest {
            forAll(PropTestConfig(iterations = 300), randomBytes(64)) { bytes ->
                runCatching { bytes.zlibDecompress() }.exceptionOrNull().let { it == null || it is DataFormatException }
            }
        }

    @Test
    fun `zlib round-trips arbitrary bytes`() =
        runTest {
            forAll(randomBytes(2_000)) { bytes -> bytes.zlibCompress().zlibDecompress().contentEquals(bytes) }
        }

    @Test
    fun `brotli on random bytes throws an exception at worst, never an error`() =
        runTest {
            forAll(PropTestConfig(iterations = 200), randomBytes(64)) { bytes ->
                runCatching { bytes.brotliDecompress() }.exceptionOrNull().let { it == null || it is Exception }
            }
        }

    @Test
    fun `xml p attribute of any shape never crashes and keeps the text`() =
        runTest {
            forAll(Arb.string(0..40)) { p ->
                DanmakuData.fromString(p, "x").let { it == null || it.text == "x" }
            }
        }

    @Test
    fun `well-formed xml p attribute still parses`() {
        // 时间,模式,字号,颜色,时间戳,弹幕池,用户哈希,dmid,权重
        val parsed = DanmakuData.fromString("1.5,1,25,16777215,1700000000,0,3d9eaf14,1000,10", "内容")
        assertThat(parsed).isNotNull()
        parsed ?: return
        assertThat(parsed.time).isEqualTo(1.5f)
        assertThat(parsed.type).isEqualTo(1)
        assertThat(parsed.size).isEqualTo(25)
        assertThat(parsed.color).isEqualTo(0xFFFFFF)
        assertThat(parsed.timestamp).isEqualTo(1_700_000_000)
        assertThat(parsed.pool).isEqualTo(0)
        assertThat(parsed.midHash).isEqualTo("3d9eaf14")
        assertThat(parsed.dmid).isEqualTo(1000L)
        assertThat(parsed.level).isEqualTo(10)
        assertThat(parsed.text).isEqualTo("内容")
    }

    @Test
    fun `malformed xml p attribute returns null instead of throwing`() {
        assertThat(DanmakuData.fromString("", "x")).isNull()
        assertThat(DanmakuData.fromString("1,2,3", "x")).isNull()
        assertThat(DanmakuData.fromString("a,b,c,d,e,f,g,h,i", "x")).isNull()
        assertThat(DanmakuData.fromString("1.5,1,25,16777215,1700000000,0,hash,notanumber,10", "x")).isNull()
    }

    private fun randomBytes(maxLength: Int): Arb<ByteArray> = Arb.byteArray(Arb.int(0..maxLength), Arb.byte())
}
