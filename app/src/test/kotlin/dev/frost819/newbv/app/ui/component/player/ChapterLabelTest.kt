package dev.frost819.newbv.app.ui.component.player

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.biliapi.entity.video.VideoViewPoint
import org.junit.jupiter.api.Test

/**
 * 信息栏章节名的单元测试：按播放位置找所在分段。
 */
class ChapterLabelTest {
    private val segments =
        listOf(
            VideoViewPoint(from = 0f, to = 27f, content = "开场"),
            VideoViewPoint(from = 27f, to = 63f, content = "正片"),
            VideoViewPoint(from = 63f, to = 100f, content = "  "),
        )

    @Test
    fun `returns the segment containing the position`() {
        assertThat(chapterAt(segments, 0L)).isEqualTo("开场")
        assertThat(chapterAt(segments, 26_999L)).isEqualTo("开场")
        assertThat(chapterAt(segments, 27_000L)).isEqualTo("正片")
        assertThat(chapterAt(segments, 62_500L)).isEqualTo("正片")
    }

    @Test
    fun `blank title yields null instead of an empty label`() {
        assertThat(chapterAt(segments, 70_000L)).isNull()
    }

    @Test
    fun `position beyond the last segment stays on the last one`() {
        val withTitle = segments.dropLast(1)
        assertThat(chapterAt(withTitle, 999_999L)).isEqualTo("正片")
    }

    @Test
    fun `no segments or position before the first yields null`() {
        assertThat(chapterAt(emptyList(), 10_000L)).isNull()
        assertThat(chapterAt(listOf(VideoViewPoint(from = 10f, to = 20f, content = "晚开始")), 5_000L)).isNull()
    }
}
