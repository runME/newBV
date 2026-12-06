package dev.frost819.newbv.app.ui.component.dialog

import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.layout.LayoutCoordinates

/**
 * 节点首次完成布局后请求一次焦点，之后不再请求。
 *
 * 用作 Dialog 的初始焦点，经 `Modifier.onGloballyPositioned` 挂在对话框内容上：
 * - Dialog 内容在独立的子组合里，比外层的 `LaunchedEffect` 晚应用，在外层请求时
 *   FocusRequester 还没绑定到节点；内容内部的 `LaunchedEffect` 又早于首次布局，
 *   此时经容器回退到「第一个可聚焦后代」的请求不生效。
 * - 无条件地在布局回调里请求，则此后每次重新布局都会把焦点抢回初始位置，遥控器移不走焦点。
 *
 * @param focusRequester 绑定在目标可聚焦节点上；绑定在不可聚焦的容器上时，聚焦它的第一个可聚焦后代
 */
class InitialFocusRequest(
    private val focusRequester: FocusRequester,
) : (LayoutCoordinates) -> Unit {
    private var requested = false

    override fun invoke(coordinates: LayoutCoordinates) {
        if (requested) return
        requested = true
        runCatching { focusRequester.requestFocus() }
    }
}
