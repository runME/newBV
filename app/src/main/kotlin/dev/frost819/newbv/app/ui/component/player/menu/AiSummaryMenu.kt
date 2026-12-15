package dev.frost819.newbv.app.ui.component.player.menu

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import dev.frost819.newbv.app.ui.component.ScrollableText
import dev.frost819.newbv.app.ui.component.player.menu.component.MenuListItem
import dev.frost819.newbv.app.viewmodel.player.AiSummaryUiState
import dev.frost819.newbv.biliapi.entity.video.VideoAiSummary
import dev.frost819.newbv.core.focus.isConfirm
import dev.frost819.newbv.core.focus.touchClickable

/** 提纲里一段话在菜单里显示的时间前缀（`mm:ss`；超过一小时带小时位）。 */
internal fun formatOutlineTimestamp(timestampSec: Long): String {
    val seconds = timestampSec.coerceAtLeast(0L)
    val h = seconds / 3600
    val m = seconds % 3600 / 60
    val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

/**
 * AI 总结面板（设置菜单「AI 总结」的值面板）。
 *
 * 上半是总结正文（超出一屏时用遥控器上下键滚动），下半是分段提纲：每段一行「时间 标题」，
 * 选中即跳到那一段。没登录、失败、没有总结各有一句说明和对应的动作（重试 / 重新获取）。
 * 按 RIGHT 回到子项列表，与其它面板一致。
 *
 * @param modifier 修饰符
 * @param state 面板状态
 * @param onSeek 跳到某一段（秒）
 * @param onRetry 重试 / 重新获取
 * @param onFocusBackToParent 返回子项列表回调
 */
@Composable
fun AiSummaryMenuList(
    modifier: Modifier = Modifier,
    state: AiSummaryUiState,
    onSeek: (timestampSec: Long) -> Unit,
    onRetry: () -> Unit,
    onFocusBackToParent: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    Column(
        modifier =
            modifier
                .fillMaxHeight()
                .width(PANEL_WIDTH)
                .onPreviewKeyEvent {
                    if (it.type == KeyEventType.KeyUp) {
                        if (it.isConfirm()) {
                            return@onPreviewKeyEvent false
                        }
                        return@onPreviewKeyEvent true
                    }
                    val result = it.key == Key.DirectionRight
                    if (result) onFocusBackToParent()
                    result
                },
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        val summary = state.summary
        when {
            state.loading -> {
                Text(
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    text = "正在获取 AI 总结…",
                    style = MaterialTheme.typography.titleMedium,
                )
            }

            state.loginRequired -> {
                // 接口必须带登录态：这里不请求，也不给「重试」，提示去登录
                Text(
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    text = "AI 总结需要登录后才能查看",
                    style = MaterialTheme.typography.titleMedium,
                )
            }

            state.error -> {
                Text(
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    text = "AI 总结获取失败",
                    style = MaterialTheme.typography.titleMedium,
                )
                MenuListItem(
                    modifier = Modifier.focusRequester(focusRequester),
                    text = "重试",
                    selected = true,
                    onClick = onRetry,
                )
            }

            summary == null -> {
                Text(
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    text = "这个视频暂无 AI 总结",
                    style = MaterialTheme.typography.titleMedium,
                )
                MenuListItem(
                    modifier = Modifier.focusRequester(focusRequester),
                    text = "重新获取",
                    selected = true,
                    onClick = onRetry,
                )
            }

            else ->
                AiSummaryContent(
                    summary = summary,
                    focusRequester = focusRequester,
                    onSeek = onSeek,
                )
        }
    }
}

/**
 * 总结正文 + 分段提纲。
 *
 * 正文最多占 [SUMMARY_MAX_HEIGHT]：面板高度有限，正文再长也要给提纲留位置，多出来的靠滚动。
 *
 * @param summary 总结
 * @param focusRequester 进入面板时的焦点落点（提纲的第一行）
 * @param onSeek 跳到某一段（秒）
 */
@Composable
private fun ColumnScope.AiSummaryContent(
    summary: VideoAiSummary,
    focusRequester: FocusRequester,
    onSeek: (Long) -> Unit,
) {
    ScrollableText(
        modifier = Modifier.padding(horizontal = 8.dp),
        text = summary.summary,
        maxHeight = SUMMARY_MAX_HEIGHT,
    )
    if (summary.outline.isEmpty()) {
        // 只有摘要没有提纲：给焦点一个落点，按 RIGHT 能回去
        MenuListItem(
            modifier = Modifier.focusRequester(focusRequester),
            text = "回到开头",
            selected = true,
            onClick = { onSeek(0L) },
        )
        return
    }
    val listState = rememberLazyListState()
    LazyColumn(
        modifier =
            Modifier
                .weight(1f)
                .focusRestorer(focusRequester),
        state = listState,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        itemsIndexed(summary.outline, key = { index, section -> "${section.timestampSec}-$index" }) { index, section ->
            OutlineRow(
                modifier = if (index == 0) Modifier.focusRequester(focusRequester) else Modifier,
                section = section,
                onClick = { onSeek(section.timestampSec) },
            )
        }
    }
}

/** 提纲的一行：时间 + 标题（没有标题时用第一条要点代替）。 */
@Composable
private fun OutlineRow(
    modifier: Modifier = Modifier,
    section: VideoAiSummary.Section,
    onClick: () -> Unit,
) {
    val title =
        section.title.ifBlank {
            section.parts
                .firstOrNull()
                ?.content
                .orEmpty()
        }
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .touchClickable(onClick = onClick),
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(shape = MaterialTheme.shapes.small),
        colors = ClickableSurfaceDefaults.colors(containerColor = Color.Transparent),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                modifier = Modifier.width(TIMESTAMP_WIDTH),
                text = formatOutlineTimestamp(section.timestampSec),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                modifier = Modifier.weight(1f),
                text = title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 面板宽度：比普通值面板宽，正文才读得下去。 */
private val PANEL_WIDTH = 440.dp

/** 总结正文的最大高度，其余留给提纲。 */
private val SUMMARY_MAX_HEIGHT = 180.dp

private val TIMESTAMP_WIDTH = 64.dp
