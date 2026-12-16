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
 * 验证默认顺序是收藏、历史、追番、稍后再看；置顶的 Tab 在最左、其余保持默认顺序；收藏和历史始终相邻；
 * 四个 Tab 各出现一次。
 */
class PersonalTabOrderTest {
    @Test
    fun `the default order is favorite then history then followingSeason then toView`() {
        assertThat(defaultPersonalTabOrder).containsExactly(Favorite, History, FollowingSeason, ToView).inOrder()

        // 默认置顶的就是收藏：这时排出来就是默认顺序
        assertThat(orderPersonalTabs(Favorite)).containsExactly(Favorite, History, FollowingSeason, ToView).inOrder()
    }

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
    fun `followingSeason pinned leaves toView last`() {
        // 先后以默认顺序为准：稍后再看排在追番后面，不会因为置顶了追番就跑到收藏前面
        assertThat(
            orderPersonalTabs(FollowingSeason),
        ).containsExactly(FollowingSeason, Favorite, History, ToView).inOrder()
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
            // 除了置顶的那个，其余的先后和默认顺序一致
            assertThat(ordered.drop(1))
                .containsExactlyElementsIn(defaultPersonalTabOrder.filter { it != first })
                .inOrder()
        }
    }
}
