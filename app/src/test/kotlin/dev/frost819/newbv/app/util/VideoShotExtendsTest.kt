package dev.frost819.newbv.app.util

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.biliapi.entity.video.VideoShot
import org.junit.jupiter.api.Test

/**
 * [frameIndexAt] 与 [locateFrame] 的单元测试。
 *
 * 只测选帧与定位的纯逻辑：解码与绘制依赖 Android，不在这里覆盖。
 */
class VideoShotExtendsTest {
    @Test
    fun `frameIndexAt returns the frame whose start matches the target`() {
        // Given: 帧起点 10、20、30 秒
        val videoShot = videoShot(10, 20, 30)

        // When / Then
        assertThat(videoShot.frameIndexAt(20)).isEqualTo(1)
        assertThat(videoShot.frameIndexAt(30)).isEqualTo(2)
    }

    @Test
    fun `frameIndexAt returns the earlier frame when the target falls between two frames`() {
        // Given: 第 0 帧的画面从 10 秒覆盖到 20 秒，第 1 帧从 20 秒覆盖到 30 秒
        val videoShot = videoShot(10, 20, 30)

        // When / Then: 15 秒、29 秒的画面分别是第 0 帧、第 1 帧，不是各自后面那一帧
        assertThat(videoShot.frameIndexAt(15)).isEqualTo(0)
        assertThat(videoShot.frameIndexAt(29)).isEqualTo(1)
    }

    @Test
    fun `frameIndexAt clamps a target before the first frame to the first frame`() {
        // Given
        val videoShot = videoShot(10, 20)

        // When / Then
        assertThat(videoShot.frameIndexAt(0)).isEqualTo(0)
        assertThat(videoShot.frameIndexAt(-5)).isEqualTo(0)
    }

    @Test
    fun `frameIndexAt clamps a target past the last frame to the last frame`() {
        // Given
        val videoShot = videoShot(10, 20)

        // When / Then
        assertThat(videoShot.frameIndexAt(21)).isEqualTo(1)
        assertThat(videoShot.frameIndexAt(5_000)).isEqualTo(1)
    }

    @Test
    fun `frameIndexAt treats a target beyond the uint16 range as the last frame`() {
        // Given: 帧起点是 uint16；超过上限的目标若直接截断成 uint16 会回绕成一个很小的数（65537 回绕成 1）
        val videoShot = videoShot(10, 20)

        // When / Then: 回绕后落在第一帧之前，和「最后一帧」是两个看得见的不同结果
        assertThat(videoShot.frameIndexAt(UShort.MAX_VALUE.toInt() + 2)).isEqualTo(1)
    }

    @Test
    fun `frameIndexAt returns null without frame times`() {
        assertThat(videoShot().frameIndexAt(15)).isNull()
    }

    @Test
    fun `locateFrame maps the frame index onto sheets and cells`() {
        // Given: 250 帧，每张雪碧图 10 × 10 共 100 格
        val videoShot = videoShot(*IntArray(250) { it }, sheets = 3)

        // When / Then: 第 105 帧在第 1 张雪碧图的第 5 格，最后一帧在第 2 张的第 49 格
        assertThat(videoShot.locateFrame(105)).isEqualTo(SpriteCell(sheetIndex = 1, cellIndex = 5))
        assertThat(videoShot.locateFrame(0)).isEqualTo(SpriteCell(sheetIndex = 0, cellIndex = 0))
        assertThat(videoShot.locateFrame(249)).isEqualTo(SpriteCell(sheetIndex = 2, cellIndex = 49))
        assertThat(videoShot.locateFrame(1_000)).isEqualTo(SpriteCell(sheetIndex = 2, cellIndex = 49))
    }

    @Test
    fun `locateFrame returns null for a zero sized grid`() {
        assertThat(videoShot(10, columns = 0).locateFrame(15)).isNull()
    }

    @Test
    fun `locateFrame returns null without frame times`() {
        assertThat(videoShot().locateFrame(15)).isNull()
    }

    /** 造一份雪碧图数据：帧起点依次为 [frameStartTimes]，共 [sheets] 张雪碧图。 */
    private fun videoShot(
        vararg frameStartTimes: Int,
        columns: Int = 10,
        rows: Int = 10,
        sheets: Int = 1,
    ): VideoShot =
        VideoShot(
            times = frameStartTimes.map { it.toUShort() },
            images = List(sheets) { byteArrayOf(1) },
            imageCountX = columns,
            imageCountY = rows,
            imageWidth = 160,
            imageHeight = 90,
        )
}
