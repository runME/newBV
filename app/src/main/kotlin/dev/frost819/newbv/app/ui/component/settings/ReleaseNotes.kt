package dev.frost819.newbv.app.ui.component.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

private val IMAGE_REGEX = Regex("""!\[[^\]]*]\([^)]*\)""")
private val LINK_REGEX = Regex("""\[([^\]]+)]\([^)]*\)""")
private val HEADING_REGEX = Regex("""^#{1,6}\s+""")
private val BULLET_REGEX = Regex("""^(\s*)[-*+]\s+""")
private val ORDERED_LIST_REGEX = Regex("""^\s*(\d+)[.)]\s+""")
private val RULE_REGEX = Regex("""^([-*_])(\s*\1){2,}$""")
private val SPACES_REGEX = Regex("""\s{2,}""")

/**
 * 更新日志中的一行。
 *
 * @property text 显示文本
 * @property isHeading 是否为 Markdown 标题行
 */
internal data class ReleaseNoteLine(
    val text: String,
    val isHeading: Boolean,
)

/**
 * 把 GitHub Release 的 Markdown 正文转换成适合在电视上逐行阅读的文本行。
 *
 * 只做轻量清理，不是完整的 Markdown 渲染：标题去掉 `#` 标记，列表项换成圆点
 * （缩进的子项用空心圆点区分层级），链接只保留文字，图片、粗斜体与行内代码标记去掉，
 * 分隔线与空行丢弃（行距由列表统一控制）。
 *
 * @param body Release 正文
 * @return 非空文本行，顺序与原文一致
 */
internal fun markdownToReleaseNoteLines(body: String): List<ReleaseNoteLine> =
    body
        .lineSequence()
        .mapNotNull { rawLine ->
            if (RULE_REGEX.matches(rawLine.trim())) return@mapNotNull null
            var line =
                rawLine
                    .replace(IMAGE_REGEX, "")
                    .replace(LINK_REGEX, "$1")
                    .replace("**", "")
                    .replace("~~", "")
                    .replace("`", "")
            val isHeading = HEADING_REGEX.containsMatchIn(line)
            if (isHeading) {
                line = line.replace(HEADING_REGEX, "")
            }
            line =
                line
                    .replace(BULLET_REGEX) { match ->
                        // 子列表通常比父项多缩进两个空格
                        if (match.groupValues[1].length >= 2) "◦ " else "• "
                    }.replace(ORDERED_LIST_REGEX, "$1. ")
                    // 去掉图片、链接标记后会留下连续空格
                    .replace(SPACES_REGEX, " ")
            line.trim().ifBlank { null }?.let { ReleaseNoteLine(text = it, isHeading = isHeading) }
        }.toList()

/**
 * 更新日志正文：逐行渲染，每一行都可以获得焦点。
 *
 * AlertDialog 的正文区域不响应遥控器方向键，较长的更新日志只能看到开头（#356）。
 * 这里把每一行做成可聚焦项：上下键逐行移动焦点，列表自动把聚焦行滚动进可视区域。
 * 焦点从别处（如「立即更新」按钮）进入列表时，`focusRestorer` 会恢复上次聚焦的行；
 * 首次进入则落在第一行，可以从头阅读。
 *
 * @param body Release 的 Markdown 正文
 * @param modifier 修饰符
 * @param downFromLastLine 在最后一行按「向下」时聚焦的目标。列表下方若并排多个按钮，
 *   按几何位置未必落到主操作按钮上，可由调用方指定（如对话框的确认按钮）；
 *   为 null 时交给默认的方向搜索。
 */
@Composable
fun ReleaseNotes(
    body: String,
    modifier: Modifier = Modifier,
    downFromLastLine: FocusRequester? = null,
) {
    val lines = remember(body) { markdownToReleaseNoteLines(body) }
    val firstLineFocusRequester = remember { FocusRequester() }

    LazyColumn(
        modifier =
            modifier
                .focusRestorer(firstLineFocusRequester)
                .heightIn(max = 240.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        itemsIndexed(lines) { index, line ->
            var focused by remember { mutableStateOf(false) }
            Text(
                text = line.text,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .then(
                            if (index == 0) {
                                Modifier.focusRequester(firstLineFocusRequester)
                            } else {
                                Modifier
                            },
                        ).then(
                            if (index == lines.lastIndex && downFromLastLine != null) {
                                Modifier.focusProperties { down = downFromLastLine }
                            } else {
                                Modifier
                            },
                        ).onFocusChanged { focused = it.isFocused }
                        .focusable()
                        .clip(RoundedCornerShape(4.dp))
                        // 聚焦行用主色底纹标识：主色文字在深色主题下反而比正文暗，远处看不清焦点在哪一行
                        .background(
                            MaterialTheme.colorScheme.primary.copy(alpha = if (focused) 0.35f else 0f),
                        ).padding(horizontal = 8.dp, vertical = 4.dp),
                style =
                    if (line.isHeading) {
                        MaterialTheme.typography.titleSmall
                    } else {
                        MaterialTheme.typography.bodyMedium
                    },
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
