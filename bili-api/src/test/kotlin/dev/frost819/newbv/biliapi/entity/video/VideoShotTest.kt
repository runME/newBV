package dev.frost819.newbv.biliapi.entity.video

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.biliapi.http.BiliHttpApi
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer

/**
 * [VideoShot.fromVideoShot] 的单元测试。
 *
 * 通过 mock [BiliHttpApi] 验证雪碧图与时间表的下载、时间表的二进制解析，
 * 以及数据不完整、不合法时的各种退化：拿不到就返回 null，单张失败不连累其它张。
 */
class VideoShotTest {
    private val imageBytes = byteArrayOf(1, 2, 3)

    @BeforeEach
    fun setUp() {
        mockkObject(BiliHttpApi)
    }

    @AfterEach
    fun tearDown() {
        unmockkObject(BiliHttpApi)
    }

    @Test
    fun `fromVideoShot with valid data returns VideoShot`() =
        runTest {
            // Given: 一张 10 × 10 的雪碧图，时间表 0、10、20、30
            stubImage("http://img1.test")
            stubTimeTable(0, 10, 20, 30)

            // When
            val result = VideoShot.fromVideoShot(httpVideoShot(image = listOf("http://img1.test")))

            // Then
            assertThat(result).isNotNull()
            assertThat(result!!.imageCountX).isEqualTo(10)
            assertThat(result.imageCountY).isEqualTo(10)
            assertThat(result.imageWidth).isEqualTo(160)
            assertThat(result.imageHeight).isEqualTo(90)
            assertThat(result.images).containsExactly(imageBytes)
            assertThat(result.times).containsExactly(10.toUShort(), 20.toUShort(), 30.toUShort()).inOrder()
        }

    @Test
    fun `fromVideoShot drops the leading entry of the time table`() =
        runTest {
            // Given: 第一项不是帧的起点（文档里恒为 0，这里故意写成 99，证明丢掉的是位置不是数值）
            stubImage("http://img1.test")
            stubTimeTable(99, 10, 20)

            // When
            val result = VideoShot.fromVideoShot(httpVideoShot(image = listOf("http://img1.test")))

            // Then
            assertThat(result).isNotNull()
            assertThat(result!!.times).containsExactly(10.toUShort(), 20.toUShort()).inOrder()
        }

    @Test
    fun `fromVideoShot with multiple images keeps their order`() =
        runTest {
            // Given
            val first = byteArrayOf(1)
            val second = byteArrayOf(2)
            val third = byteArrayOf(3)
            coEvery { BiliHttpApi.download("http://img1.test") } returns first
            coEvery { BiliHttpApi.download("http://img2.test") } returns second
            coEvery { BiliHttpApi.download("http://img3.test") } returns third
            stubTimeTable(0, 10)

            // When
            val result =
                VideoShot.fromVideoShot(
                    httpVideoShot(image = listOf("http://img1.test", "http://img2.test", "http://img3.test")),
                )

            // Then
            assertThat(result).isNotNull()
            assertThat(result!!.images).containsExactly(first, second, third).inOrder()
        }

    @Test
    fun `fromVideoShot with null pvData returns null without downloading images`() =
        runTest {
            // Given: 没有时间表
            stubImage("http://img1.test")

            // When
            val result = VideoShot.fromVideoShot(httpVideoShot(pvData = null, image = listOf("http://img1.test")))

            // Then: 时间表拿不到，雪碧图就不必再下载
            assertThat(result).isNull()
            coVerify(exactly = 0) { BiliHttpApi.download("http://img1.test") }
        }

    @Test
    fun `fromVideoShot with failed pvData download returns null`() =
        runTest {
            // Given
            stubImage("http://img1.test")
            coEvery { BiliHttpApi.download("http://pv.test") } throws RuntimeException("pv download failed")

            // When
            val result = VideoShot.fromVideoShot(httpVideoShot(image = listOf("http://img1.test")))

            // Then
            assertThat(result).isNull()
            coVerify(exactly = 0) { BiliHttpApi.download("http://img1.test") }
        }

    @Test
    fun `fromVideoShot with truncated time table returns null`() =
        runTest {
            // Given: 时间表被截断，最后一项只有 1 个字节
            stubImage("http://img1.test")
            coEvery { BiliHttpApi.download("http://pv.test") } returns byteArrayOf(0, 0, 0, 10, 0, 20, 3)

            // When
            val result = VideoShot.fromVideoShot(httpVideoShot(image = listOf("http://img1.test")))

            // Then
            assertThat(result).isNull()
        }

    @Test
    fun `fromVideoShot with only the leading entry in the time table returns null`() =
        runTest {
            // Given: 只有恒为 0 的第一项，没有任何帧的起点
            stubImage("http://img1.test")
            stubTimeTable(0)

            // When
            val result = VideoShot.fromVideoShot(httpVideoShot(image = listOf("http://img1.test")))

            // Then: 没有帧起点就没法选帧，不留下一个只有图的半成品
            assertThat(result).isNull()
        }

    @Test
    fun `fromVideoShot keeps the other sheets when one image download fails`() =
        runTest {
            // Given: 三张里中间那张下载失败
            coEvery { BiliHttpApi.download("http://img1.test") } returns imageBytes
            coEvery { BiliHttpApi.download("http://img2.test") } throws RuntimeException("download failed")
            coEvery { BiliHttpApi.download("http://img3.test") } returns imageBytes
            stubTimeTable(0, 10, 20, 30)

            // When
            val result =
                VideoShot.fromVideoShot(
                    httpVideoShot(image = listOf("http://img1.test", "http://img2.test", "http://img3.test")),
                )

            // Then: 失败的那张留 null，其余照常可用
            assertThat(result).isNotNull()
            assertThat(result!!.images).containsExactly(imageBytes, null, imageBytes).inOrder()
            assertThat(result.times).hasSize(3)
        }

    @Test
    fun `fromVideoShot returns null when every image download fails`() =
        runTest {
            // Given
            coEvery { BiliHttpApi.download("http://img1.test") } throws RuntimeException("download failed")
            coEvery { BiliHttpApi.download("http://img2.test") } throws RuntimeException("download failed")
            stubTimeTable(0, 10)

            // When: 两张雪碧图都失败
            val result = VideoShot.fromVideoShot(httpVideoShot(image = listOf("http://img1.test", "http://img2.test")))

            // Then
            assertThat(result).isNull()
        }

    @Test
    fun `fromVideoShot with no images returns null without downloading the time table`() =
        runTest {
            // Given
            coEvery { BiliHttpApi.download("http://pv.test") } returns byteArrayOf(0, 0, 0, 10)

            // When
            val result = VideoShot.fromVideoShot(httpVideoShot(image = emptyList()))

            // Then
            assertThat(result).isNull()
            coVerify(exactly = 0) { BiliHttpApi.download("http://pv.test") }
        }

    @Test
    fun `fromVideoShot with zero sized grid returns null`() =
        runTest {
            // Given: 接口把每张雪碧图的列数给成 0
            stubImage("http://img1.test")
            stubTimeTable(0, 10)

            val httpVideoShot =
                dev.frost819.newbv.biliapi.http.entity.video.VideoShot(
                    pvData = "http://pv.test",
                    imgXLen = 0,
                    imgYLen = 10,
                    imgXSize = 160,
                    imgYSize = 90,
                    image = listOf("http://img1.test"),
                )

            // When
            val result = VideoShot.fromVideoShot(httpVideoShot)

            // Then: 网格不合法时后面要按格数做除法，这里必须直接放弃
            assertThat(result).isNull()
        }

    @Test
    fun `fromVideoShot with a negative sized grid returns null`() =
        runTest {
            // Given: 接口把每张雪碧图的列数给成负数；按它算出来的容量也是负数，不能拿去截断时间表
            stubImage("http://img1.test")
            stubTimeTable(0, 10)

            val httpVideoShot =
                dev.frost819.newbv.biliapi.http.entity.video.VideoShot(
                    pvData = "http://pv.test",
                    imgXLen = -1,
                    imgYLen = 10,
                    imgXSize = 160,
                    imgYSize = 90,
                    image = listOf("http://img1.test"),
                )

            // When
            val result = VideoShot.fromVideoShot(httpVideoShot)

            // Then
            assertThat(result).isNull()
        }

    @Test
    fun `fromVideoShot truncates frame times to what the sheets can hold`() =
        runTest {
            // Given: 一张 2 × 2 的雪碧图只装得下 4 帧，时间表却给了 6 个帧起点
            stubImage("http://img1.test")
            stubTimeTable(0, 1, 2, 3, 4, 5, 6)

            val httpVideoShot =
                dev.frost819.newbv.biliapi.http.entity.video.VideoShot(
                    pvData = "http://pv.test",
                    imgXLen = 2,
                    imgYLen = 2,
                    imgXSize = 160,
                    imgYSize = 90,
                    image = listOf("http://img1.test"),
                )

            // When
            val result = VideoShot.fromVideoShot(httpVideoShot)

            // Then: 只保留有图可取的前 4 帧，免得取帧时下标越界
            assertThat(result).isNotNull()
            assertThat(result!!.times).containsExactly(1.toUShort(), 2.toUShort(), 3.toUShort(), 4.toUShort()).inOrder()
        }

    private fun stubImage(url: String) {
        coEvery { BiliHttpApi.download(url) } returns imageBytes
    }

    private fun stubTimeTable(vararg seconds: Int) {
        coEvery { BiliHttpApi.download("http://pv.test") } returns timeTable(*seconds)
    }

    private fun httpVideoShot(
        pvData: String? = "http://pv.test",
        image: List<String>,
    ): dev.frost819.newbv.biliapi.http.entity.video.VideoShot =
        dev.frost819.newbv.biliapi.http.entity.video.VideoShot(
            pvData = pvData,
            imgXLen = 10,
            imgYLen = 10,
            imgXSize = 160,
            imgYSize = 90,
            image = image,
        )

    /** 时间表的二进制：大端的 uint16 数组。 */
    private fun timeTable(vararg seconds: Int): ByteArray =
        ByteBuffer
            .allocate(seconds.size * Short.SIZE_BYTES)
            .apply {
                seconds.forEach { putShort(it.toShort()) }
            }.array()
}
