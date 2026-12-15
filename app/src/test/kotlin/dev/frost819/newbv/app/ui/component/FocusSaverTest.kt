package dev.frost819.newbv.app.ui.component

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/**
 * [FocusSaver] 恢复顺序的单元测试。
 *
 * 真的请求焦点要有节点，JVM 上没有；这里把「把焦点交给 requester」换成记录器，只看它挑了谁、按什么顺序挑。
 * 规则：内容 key 还在就回原内容；不在了退回同一个位置；位置也没了就算了。
 */
class FocusSaverTest {
    /** 被请求过焦点的 requester，按请求顺序。 */
    private val requested = mutableListOf<FocusRequester>()

    /** 这些 requester 当作「还没组合出来」：请求了也拿不到焦点。 */
    private val notComposed = mutableSetOf<FocusRequester>()

    private fun saver(
        savedKey: MutableState<String> = mutableStateOf(""),
        savedSlotKey: MutableState<String> = mutableStateOf(""),
    ): FocusSaver =
        FocusSaver(
            savedKey,
            savedSlotKey,
            requestFocusFor = { requester ->
                requested.add(requester)
                requester !in notComposed
            },
        )

    @Test
    fun `focus goes back to the same content after the list shifted`() =
        runTest {
            val saver = saver()
            saver.saveFocusedKey("history_b", "history_slot_1")
            saver.focusRequesterFor("history_b")
            // 列表前面插了一条，位置 1 上现在是另一条内容
            saver.registerSlotKey("history_slot_1", saver.focusRequesterFor("history_a"))

            saver.restoreFocus()

            assertThat(requested).containsExactly(saver.focusRequesterFor("history_b"))
        }

    @Test
    fun `when the content is gone focus falls back to whatever holds its slot now`() =
        runTest {
            val saver = saver()
            saver.saveFocusedKey("favorite_7", "favorite_slot_2")
            // 第 7 条被取消收藏，后面的往前挪：位置 2 上是原来的第 9 条
            saver.registerSlotKey("favorite_slot_2", saver.focusRequesterFor("favorite_9"))

            saver.restoreFocus()

            assertThat(requested).containsExactly(saver.focusRequesterFor("favorite_9"))
        }

    @Test
    fun `nothing is requested when the content and its slot are both gone`() =
        runTest {
            val saver = saver()
            saver.saveFocusedKey("toview_watched_5", "toview_watched_slot_9")
            saver.focusRequesterFor("toview_watched_8")

            saver.restoreFocus()

            assertThat(requested).isEmpty()
        }

    @Test
    fun `an item that is not composed yet counts as missing`() =
        runTest {
            val saver = saver()
            saver.saveFocusedKey("follow_3", "follow_slot_3")
            val content = saver.focusRequesterFor("follow_3")
            notComposed.add(content)
            saver.registerSlotKey("follow_slot_3", saver.focusRequesterFor("follow_4"))

            saver.restoreFocus()

            assertThat(requested).containsExactly(content, saver.focusRequesterFor("follow_4")).inOrder()
        }

    @Test
    fun `without a slot key only the content key is tried`() =
        runTest {
            val saver = saver()
            saver.saveFocusedKey("cover")
            saver.focusRequesterFor("cover")
            saver.registerSlotKey("history_slot_0", saver.focusRequesterFor("history_a"))

            saver.restoreFocus()

            assertThat(requested).containsExactly(saver.focusRequesterFor("cover"))
        }

    @Test
    fun `saving without a slot key drops the previous one`() =
        runTest {
            val saver = saver()
            saver.saveFocusedKey("follow_3", "follow_slot_3")
            saver.registerSlotKey("follow_slot_3", saver.focusRequesterFor("follow_4"))
            // 焦点从列表移到了没有位置 key 的区域（如顶栏）
            saver.saveFocusedKey("tab_follow")
            requested.clear()

            saver.restoreFocus()

            // 没有登记过的 tab_follow 拿不到焦点；旧的位置 key 也不该再用
            assertThat(requested).isEmpty()
        }

    @Test
    fun `clearing forgets both keys`() =
        runTest {
            val saver = saver()
            saver.saveFocusedKey("history_b", "history_slot_1")
            saver.focusRequesterFor("history_b")
            saver.registerSlotKey("history_slot_1", saver.focusRequesterFor("history_a"))
            requested.clear()

            saver.clearFocusedKey()
            assertThat(saver.savedKeyValue()).isEmpty()
            saver.restoreFocus()

            assertThat(requested).isEmpty()
        }

    @Test
    fun `nothing is requested while no key was ever saved`() =
        runTest {
            val saver = saver()
            saver.focusRequesterFor("history_b")

            saver.restoreFocus()

            assertThat(requested).isEmpty()
        }

    @Test
    fun `an item points its slot key at its own requester`() {
        val saver = saver()

        Modifier.focusSaverItem(saver, "history_a", slotKey = "history_slot_0")

        assertThat(saver.focusRequesterFor("history_slot_0")).isSameInstanceAs(saver.focusRequesterFor("history_a"))
    }

    @Test
    fun `the item that takes a slot re-points the slot key at itself`() {
        val saver = saver()
        Modifier.focusSaverItem(saver, "history_a", slotKey = "history_slot_0")
        val first = saver.focusRequesterFor("history_slot_0")

        Modifier.focusSaverItem(saver, "history_c", slotKey = "history_slot_0")

        assertThat(saver.focusRequesterFor("history_slot_0")).isSameInstanceAs(saver.focusRequesterFor("history_c"))
        assertThat(saver.focusRequesterFor("history_slot_0")).isNotSameInstanceAs(first)
    }

    @Test
    fun `an item without a slot key is still restored by its content key`() {
        val saver = saver()

        Modifier.focusSaverItem(saver, "cover")

        assertThat(saver.requestFocus("cover")).isTrue()
        assertThat(requested).containsExactly(saver.focusRequesterFor("cover"))
    }
}
