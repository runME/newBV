package dev.frost819.newbv.app.util

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.data.datastore.PersonalTopNavItem
import dev.frost819.newbv.data.datastore.PersonalTopNavItem.Favorite
import dev.frost819.newbv.data.datastore.PersonalTopNavItem.FollowingSeason
import dev.frost819.newbv.data.datastore.PersonalTopNavItem.History
import dev.frost819.newbv.data.datastore.PersonalTopNavItem.ToView
import org.junit.jupiter.api.Test

/**
 * [orderPersonalTabs] 的单元测试。
 *
 * 验证置顶的 Tab 在最左、收藏和历史始终相邻、四个 Tab 各出现一次。
 */
class PersonalTabOrderTest {
    @Test
    fun `toView pinned keeps toView first and puts history right after favorite`() {
        assertThat(orderPersonalTabs(ToView)).containsExactly(ToView, Favorite, History, FollowingSeason).inOrder()
    }

    @Test
    fun `favorite pinned keeps favorite first with history next to it`() {
        assertThat(orderPersonalTabs(Favorite)).containsExactly(Favorite, History, FollowingSeason, ToView).inOrder()
    }

    @Test
    fun `history pinned puts history first and favorite right behind`() {
        // 置顶的必须在最左，收藏没法再排在历史左边；两个仍然挨着
        assertThat(orderPersonalTabs(History)).containsExactly(History, Favorite, FollowingSeason, ToView).inOrder()
    }

    @Test
    fun `followingSeason pinned keeps favorite and history together at the end`() {
        assertThat(
            orderPersonalTabs(FollowingSeason),
        ).containsExactly(FollowingSeason, ToView, Favorite, History).inOrder()
    }

    @Test
    fun `every pinned tab yields each tab exactly once with favorite and history adjacent`() {
        PersonalTopNavItem.entries.forEach { first ->
            val ordered = orderPersonalTabs(first)

            assertThat(ordered.first()).isEqualTo(first)
            assertThat(ordered).containsExactlyElementsIn(PersonalTopNavItem.entries)
            // 收藏和历史始终相邻：历史在收藏后一个；只有历史被置顶时反过来，它在收藏前一个
            val offset = if (first == History) -1 else 1
            assertThat(ordered.indexOf(History) - ordered.indexOf(Favorite)).isEqualTo(offset)
        }
    }
}
