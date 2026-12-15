package dev.frost819.newbv.core.focus

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type

/** 按键事件是否为 KeyDown 类型。 */
fun KeyEvent.isKeyDown(): Boolean = type == KeyEventType.KeyDown

/** 按键事件是否为 KeyUp 类型。 */
fun KeyEvent.isKeyUp(): Boolean = type == KeyEventType.KeyUp

/** 按键是否为 D-Pad 上方向键。 */
fun KeyEvent.isDpadUp(): Boolean = key == Key.DirectionUp

/** 按键是否为 D-Pad 下方向键。 */
fun KeyEvent.isDpadDown(): Boolean = key == Key.DirectionDown

/** 按键是否为 D-Pad 左方向键。 */
fun KeyEvent.isDpadLeft(): Boolean = key == Key.DirectionLeft

/** 按键是否为 D-Pad 右方向键。 */
fun KeyEvent.isDpadRight(): Boolean = key == Key.DirectionRight

/**
 * 确认键：遥控器 OK 键（D-Pad 中心）、键盘 Enter、数字键盘 Enter。
 *
 * 手写按键处理（`onKeyEvent` / `onPreviewKeyEvent`）一律用这一份，不要再各自 `listOf(...)`。
 * 数字键盘 Enter 不能漏：不少飞鼠和带键盘的遥控器，OK 键发的就是它；TV Material 的可点击控件
 * 认它，手写的那几处不认的话，同屏里普通按钮按得动、菜单和播放器没反应。
 * 需要在 `when (key)` 里枚举的用 `in CONFIRM_KEYS`。
 */
val CONFIRM_KEYS: List<Key> = listOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)

/** 播放控制里当确认用的键：[CONFIRM_KEYS] 加空格（空格是播放 / 暂停）。 */
val PLAY_CONTROL_CONFIRM_KEYS: List<Key> = CONFIRM_KEYS + Key.Spacebar

/** 按键是否为确认键（见 [CONFIRM_KEYS]）。 */
fun KeyEvent.isConfirm(): Boolean = key in CONFIRM_KEYS

/** 按键是否为播放控制里的确认键（见 [PLAY_CONTROL_CONFIRM_KEYS]）。 */
fun KeyEvent.isConfirmOrSpace(): Boolean = key in PLAY_CONTROL_CONFIRM_KEYS

/** 按键是否为返回键。 */
fun KeyEvent.isBack(): Boolean = key == Key.Back
