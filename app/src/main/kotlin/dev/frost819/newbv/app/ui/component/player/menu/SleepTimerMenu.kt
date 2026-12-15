package dev.frost819.newbv.app.ui.component.player.menu

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import dev.frost819.newbv.app.ui.component.player.ifElse
import dev.frost819.newbv.app.ui.component.player.menu.component.MenuListItem
import dev.frost819.newbv.app.ui.component.settings.displayName
import dev.frost819.newbv.app.viewmodel.player.MenuFocusState
import dev.frost819.newbv.core.focus.isConfirm
import dev.frost819.newbv.data.datastore.SleepTimerOption

/**
 * 定时关闭面板。
 *
 * 单列列表：关闭 / 15 / 30 / 60 / 90 分钟 / 播完本集。正在倒计时的档位后面带剩余时间。
 * 按方向右键返回导航列表。
 *
 * @param modifier 修饰符
 * @param current 当前档位
 * @param running 正在运行的档位（倒计时中时带剩余时间）；没有在计时为 null
 * @param remainingMs 剩余毫秒；不是倒计时中为 null
 * @param onSelect 选择档位回调
 * @param onFocusStateChange 焦点状态变化回调
 */
@Composable
fun SleepTimerMenuList(
    modifier: Modifier = Modifier,
    current: SleepTimerOption,
    running: SleepTimerOption?,
    remainingMs: Long?,
    onSelect: (SleepTimerOption) -> Unit,
    onFocusStateChange: (MenuFocusState) -> Unit,
) {
    val focusRequester = remember { FocusRequester() }

    Row(
        modifier = modifier.fillMaxHeight(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LazyColumn(
            modifier =
                Modifier
                    .padding(horizontal = 8.dp)
                    .onPreviewKeyEvent {
                        if (it.type == KeyEventType.KeyUp) {
                            if (it.isConfirm()) {
                                return@onPreviewKeyEvent false
                            }
                            return@onPreviewKeyEvent true
                        }
                        if (it.key == Key.DirectionRight) {
                            onFocusStateChange(MenuFocusState.MenuNav)
                        }
                        false
                    }.focusRestorer(focusRequester),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(8.dp),
        ) {
            itemsIndexed(SleepTimerOption.entries.toList()) { index, item ->
                MenuListItem(
                    modifier =
                        Modifier
                            .ifElse(
                                index == current.ordinal,
                                Modifier.focusRequester(focusRequester),
                            ),
                    text = sleepTimerLabel(item, running, remainingMs),
                    selected = current == item,
                    onClick = { onSelect(item) },
                )
            }
        }
    }
}

/**
 * 面板里一档的文字：正在倒计时的那一档带剩余时间（如「30 分钟 · 28:41」），其余只显示档位名。
 *
 * @param item 档位
 * @param running 正在运行的档位；为 null 时都只显示档位名
 * @param remainingMs 剩余毫秒；为 null 时只显示档位名
 */
internal fun sleepTimerLabel(
    item: SleepTimerOption,
    running: SleepTimerOption?,
    remainingMs: Long?,
): String {
    val name = item.displayName
    if (remainingMs == null || running != item || !item.isCountdown) return name
    return "$name · ${formatRemaining(remainingMs)}"
}

/** 把剩余毫秒写成 `m:ss`；超过一小时写成 `h:mm:ss`。向上取整到秒，到点前不会显示 0:00。 */
internal fun formatRemaining(remainingMs: Long): String {
    val totalSeconds = (remainingMs.coerceAtLeast(0L) + 999) / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    val sb = StringBuilder(8)
    if (hours > 0) {
        sb
            .append(hours)
            .append(':')
            .append(twoDigits(minutes))
            .append(':')
            .append(twoDigits(seconds))
    } else {
        sb.append(minutes).append(':').append(twoDigits(seconds))
    }
    return sb.toString()
}

private fun twoDigits(value: Long): String = if (value < 10) "0$value" else value.toString()
