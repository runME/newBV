package dev.frost819.newbv.app.ui.component.settings

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/**
 * [markdownToReleaseNoteLines] 的单元测试。
 *
 * 验证 GitHub Release 的 Markdown 正文被转换成适合逐行阅读的文本。
 */
class ReleaseNotesTest {
    @Test
    fun `keeps plain text lines and drops blank lines`() {
        val lines = markdownToReleaseNoteLines("第一行\n\n   \n第二行  \n")

        assertThat(lines.map { it.text }).containsExactly("第一行", "第二行").inOrder()
        assertThat(lines.none { it.isHeading }).isTrue()
    }

    @Test
    fun `strips heading markers and flags heading lines`() {
        val lines = markdownToReleaseNoteLines("## 更新内容\n### 修复\n正文")

        assertThat(lines.map { it.text }).containsExactly("更新内容", "修复", "正文").inOrder()
        assertThat(lines.map { it.isHeading }).containsExactly(true, true, false).inOrder()
    }

    @Test
    fun `converts list markers to bullets and ordered numbers`() {
        val lines =
            markdownToReleaseNoteLines(
                "- 新增 0.75x 倍速\n* 修复崩溃\n+ 第三项\n1. 第一步\n2) 第二步",
            )

        assertThat(lines.map { it.text })
            .containsExactly("• 新增 0.75x 倍速", "• 修复崩溃", "• 第三项", "1. 第一步", "2. 第二步")
            .inOrder()
    }

    @Test
    fun `marks nested bullets with a hollow bullet`() {
        val lines = markdownToReleaseNoteLines("- 弹幕屏蔽：可分别控制\n  - 屏蔽彩色弹幕；\n   - 合并重复弹幕；\n- 新增长按倍速")

        assertThat(lines.map { it.text })
            .containsExactly("• 弹幕屏蔽：可分别控制", "◦ 屏蔽彩色弹幕；", "◦ 合并重复弹幕；", "• 新增长按倍速")
            .inOrder()
    }

    @Test
    fun `drops horizontal rules`() {
        val lines = markdownToReleaseNoteLines("修复\n---\n* * *\n新增\n- 仍是列表项")

        assertThat(lines.map { it.text }).containsExactly("修复", "新增", "• 仍是列表项").inOrder()
    }

    @Test
    fun `keeps link text and removes images`() {
        val lines =
            markdownToReleaseNoteLines(
                "详见 [更新说明](https://example.com/a) 与 ![截图](https://example.com/a.png) 这张图",
            )

        assertThat(lines).hasSize(1)
        assertThat(lines.single().text).isEqualTo("详见 更新说明 与 这张图")
    }

    @Test
    fun `removes emphasis and inline code markers`() {
        val lines = markdownToReleaseNoteLines("**重要**：`0.75x` ~~旧~~ 内容")

        assertThat(lines.single().text).isEqualTo("重要：0.75x 旧 内容")
    }

    @Test
    fun `returns empty list for blank body`() {
        assertThat(markdownToReleaseNoteLines("")).isEmpty()
        assertThat(markdownToReleaseNoteLines("\n\n")).isEmpty()
    }
}
