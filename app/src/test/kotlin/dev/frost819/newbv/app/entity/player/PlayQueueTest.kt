package dev.frost819.newbv.app.entity.player

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.random.Random

/**
 * [orderForPlayQueue] 与 [PlayQueue] 的单元测试。
 *
 * 验证三种播放顺序的排列结果，以及队列往后补页时的到位判定。
 */
class PlayQueueTest {
    private val items = listOf("a", "b", "c", "d")

    @Test
    fun `sequential keeps the list as it is`() {
        assertThat(orderForPlayQueue(items, PlayQueueOrder.Sequential)).isSameInstanceAs(items)
    }

    @Test
    fun `reverse starts from the end of the list`() {
        assertThat(orderForPlayQueue(items, PlayQueueOrder.Reverse)).containsExactly("d", "c", "b", "a").inOrder()
    }

    @Test
    fun `shuffle plays every item exactly once`() {
        // 项数多一点，随机之后恰好还是原顺序的可能性可以忽略
        val many = (1..10).map { "v$it" }
        val shuffled = orderForPlayQueue(many, PlayQueueOrder.Shuffle, Random(7))

        assertThat(shuffled).containsExactlyElementsIn(many)
        assertThat(shuffled).isNotEqualTo(many)
        // 不改动传入的列表
        assertThat(many.first()).isEqualTo("v1")
        assertThat(many[1]).isEqualTo("v2")
    }

    @Test
    fun `a queue without a loader has nothing more to load`() =
        runTest {
            val queue = PlayQueue(title = "稍后再看", order = PlayQueueOrder.Sequential)

            assertThat(queue.canLoadMore).isFalse()
            assertThat(queue.nextBatch()).isNull()
            assertThat(queue.title).isEqualTo("稍后再看")
            assertThat(queue.order).isEqualTo(PlayQueueOrder.Sequential)
        }

    @Test
    fun `a queue hands out pages until the loader has nothing left`() =
        runTest {
            var calls = 0
            val queue =
                PlayQueue(title = "收藏夹", order = PlayQueueOrder.Shuffle) {
                    calls += 1
                    // 第三次才说没有下一页
                    if (calls < 3) listOf(VideoListItem(aid = calls.toLong(), cid = 0L, title = "第 $calls 页")) else null
                }

            assertThat(queue.nextBatch()?.map { it.aid }).containsExactly(1L)
            assertThat(queue.nextBatch()?.map { it.aid }).containsExactly(2L)
            assertThat(queue.canLoadMore).isTrue()
            assertThat(queue.nextBatch()).isNull()
            // 到底之后不再去问加载器
            assertThat(queue.nextBatch()).isNull()
            assertThat(calls).isEqualTo(3)
            assertThat(queue.canLoadMore).isFalse()
        }

    @Test
    fun `an empty page ends the queue`() =
        runTest {
            var calls = 0
            val queue =
                PlayQueue(title = "收藏夹", order = PlayQueueOrder.Reverse) {
                    calls += 1
                    emptyList()
                }

            assertThat(queue.nextBatch()).isNull()
            assertThat(queue.nextBatch()).isNull()
            assertThat(calls).isEqualTo(1)
        }
}
