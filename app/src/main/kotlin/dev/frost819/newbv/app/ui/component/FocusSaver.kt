package dev.frost819.newbv.app.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import kotlinx.coroutines.delay

/**
 * 焦点恢复器。
 *
 * 保存最后获得焦点的元素 key，在 composition 恢复后（如从详情页返回）
 * 通过 [FocusRequester] 重新请求焦点到对应元素。
 *
 * 统一使用 String key，适用于列表/网格和混合布局（key = `"cover"`、`"like"` 等）。
 * 列表项的 key 要跟着内容走（`"history_${item.stableKey}"`），不要用下标：离开页面期间列表会变，
 * 比如历史页把新看过的视频插到最前面，按下标恢复，焦点就落到被挤到这个位置上的另一条内容上。
 * 内容本身已经不在的情况（删掉的稍后再看、取消的收藏），用 [focusSaverItem] 的 `slotKey`
 * 退回到同一个位置上的那一项。
 *
 * 用法：
 * ```
 * val focusSaver = rememberFocusSaver()
 * focusSaver.RestoreFocus()
 * // 在可聚焦元素上：
 * Card(
 *     modifier = Modifier.focusSaverItem(focusSaver, "cover"),
 * )
 * ```
 *
 * @param savedKey 最后聚焦的元素的 key，跟着组合一起存取（跨导航、配置变更后还在）
 * @param savedSlotKey 最后聚焦的元素所在位置的 key；没有位置 key 的元素为空串
 * @param requestFocusFor 把焦点交给一个 [FocusRequester]，要到了返回 true。默认就是 [FocusRequester.requestFocus]；
 *   拆成参数只是为了在 JVM 上替换掉（没挂在节点上的 requester 在 JVM 上没法真的拿到焦点）
 */
class FocusSaver(
    private val savedKey: MutableState<String>,
    private val savedSlotKey: MutableState<String> = mutableStateOf(""),
    private val requestFocusFor: (FocusRequester) -> Boolean = { it.requestFocus() },
) {
    private val requesters = mutableMapOf<String, FocusRequester>()

    /**
     * 获取指定 key 的 [FocusRequester]。
     * 每个 key 独立一个 requester，在组合恢复后仍有效。
     */
    fun focusRequesterFor(key: String): FocusRequester = requesters.getOrPut(key) { FocusRequester() }

    /**
     * 把一个位置 key 指到 [requester] 上：占着这个位置的是谁，它就指向谁。
     * 同一个位置换了内容时会再登记一次，后登记的覆盖先前的。
     *
     * @param slotKey 位置标识，见 [focusSaverItem]
     * @param requester 那一项的内容 key 对应的 requester
     */
    internal fun registerSlotKey(
        slotKey: String,
        requester: FocusRequester,
    ) {
        requesters[slotKey] = requester
    }

    /**
     * 保存当前聚焦的 key。
     *
     * @param key 元素的内容 key
     * @param slotKey 元素的位置 key，没有就不用传
     */
    fun saveFocusedKey(
        key: String,
        slotKey: String? = null,
    ) {
        savedKey.value = key
        savedSlotKey.value = slotKey ?: ""
    }

    /**
     * 获取当前保存的 key（可能为空）。
     * 用于首次进入页面时判断是否需要手动聚焦默认元素。
     */
    fun savedKeyValue(): String = savedKey.value

    /**
     * 清除保存的焦点 key。
     *
     * 用于首次进入页面时丢弃"启动阶段系统自动聚焦"产生的 key，
     * 避免 [RestoreFocus] 将焦点错误恢复到该元素（如左侧栏头像）。
     */
    fun clearFocusedKey() {
        savedKey.value = ""
        savedSlotKey.value = ""
    }

    /**
     * 恢复焦点到之前保存的 key；内容 key 找不到时退回位置 key。
     *
     * 应在 composition 恢复后调用（通常在屏幕顶层调一次）。
     * 内置 50ms 延迟，确保 LazyRow/LazyColumn 子项完成组合后再请求焦点。
     */
    @Composable
    fun RestoreFocus() {
        val key = savedKey.value
        val slotKey = savedSlotKey.value

        LaunchedEffect(key, slotKey) { restoreFocus() }
    }

    /** [RestoreFocus] 做的事，拆出来是为了能在 JVM 上测。 */
    internal suspend fun restoreFocus() {
        val key = savedKey.value
        if (key.isEmpty()) return
        delay(RESTORE_DELAY_MS)
        if (!requestFocus(key)) requestFocus(savedSlotKey.value)
    }

    /**
     * 把焦点交给 [key] 对应的元素。
     *
     * @return 要到了没有。key 没登记过、或者登记了但那一项还没组合出来（懒列表）时为 false
     */
    internal fun requestFocus(key: String): Boolean {
        val requester = requesters[key] ?: return false
        // 没挂在节点上的 requester 调 requestFocus 会抛 IllegalStateException
        return runCatching { requestFocusFor(requester) }.getOrDefault(false)
    }
}

/**
 * 创建 [FocusSaver]，使用 [rememberSaveable] 持久化焦点 key。
 *
 * 焦点 key 在跨导航（页面移出再恢复 composition）和配置变更（如旋转）后保持。
 */
@Composable
fun rememberFocusSaver(): FocusSaver {
    val savedKey = rememberSaveable { mutableStateOf("") }
    val savedSlotKey = rememberSaveable { mutableStateOf("") }
    return remember { FocusSaver(savedKey, savedSlotKey) }
}

/** 恢复焦点前等懒列表把项组合出来的时间。 */
private const val RESTORE_DELAY_MS = 50L

// region Modifier 扩展

/**
 * 将 [FocusSaver] 绑定到可聚焦元素。
 *
 * 封装 `.focusRequester()` + `.onFocusChanged()` 两行 boilerplate 为一行。
 * 适用于列表/网格和混合布局中所有可聚焦元素的焦点追踪。
 *
 * 用法：
 * ```
 * SmallVideoCard(
 *     modifier =
 *         Modifier.focusSaverItem(
 *             focusSaver,
 *             "history_${item.stableKey}",
 *             slotKey = "history_slot_$index",
 *         ),
 *     ...
 * )
 * ```
 *
 * @param focusSaver 焦点恢复器。
 * @param key 元素的唯一标识，跟着内容走（`"cover"`、`"tag_${tag.id}"`、`"history_${item.stableKey}"`）。
 *   推荐流、热门这类拉取之后内容不会换位的列表，用下标（`"rcmd_$index"`）也没有问题。
 * @param slotKey 这一项在列表里的位置的标识，一般是下标。`key` 对应的内容已经不在列表里时
 *   （删除、取消收藏之后从别的页面回来），焦点退回到占着这个位置的项上。同一个 [FocusSaver] 里，
 *   位置标识要和内容 key 用不同的前缀，免得撞在一起。不传就没有这层退路。
 */
fun Modifier.focusSaverItem(
    focusSaver: FocusSaver,
    key: String,
    slotKey: String? = null,
): Modifier {
    val requester = focusSaver.focusRequesterFor(key)
    if (slotKey != null) focusSaver.registerSlotKey(slotKey, requester)
    return this
        .focusRequester(requester)
        .onFocusChanged { if (it.hasFocus) focusSaver.saveFocusedKey(key, slotKey) }
}

// endregion
