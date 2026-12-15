package dev.frost819.newbv.app.entity.player

import kotlin.random.Random

/**
 * 「播放全部」的播放顺序。
 *
 * @property displayName 选项弹窗里的显示名称
 */
enum class PlayQueueOrder(
    val displayName: String,
) {
    /** 按列表里的顺序。 */
    Sequential("顺序播放"),

    /** 从列表末尾往前。 */
    Reverse("倒序播放"),

    /** 打乱后播。 */
    Shuffle("随机播放"),
}

/**
 * 按「播放全部」选定的顺序排列列表。
 *
 * 顺序与倒序都不改动传入的列表；随机只是打乱次序，不丢不重。
 *
 * @param items 列表里的条目，按界面上的顺序
 * @param order 播放顺序
 * @param random 随机顺序用的随机源，测试里传入固定的
 * @return 排好的列表
 */
internal fun <T> orderForPlayQueue(
    items: List<T>,
    order: PlayQueueOrder,
    random: Random = Random.Default,
): List<T> =
    when (order) {
        PlayQueueOrder.Sequential -> items
        PlayQueueOrder.Reverse -> items.asReversed()
        PlayQueueOrder.Shuffle -> items.shuffled(random)
    }

/**
 * 一次「播放全部」的队列。
 *
 * 队列里的视频在 [dev.frost819.newbv.app.data.VideoInfoRepository.videoList] 里，和别的播放列表是同一份；
 * 这里只管它叫什么、按什么顺序、怎么往后补页（收藏夹是分页的，稍后再看一次给全）。
 *
 * @property title 队列的名字（收藏夹名、「稍后再看」）
 * @property order 播放顺序
 * @property canLoadMore 还能不能往后补页
 * @param loadMore 取下一页；没有下一页时返回 null。不传表示列表已经给全
 */
class PlayQueue internal constructor(
    val title: String,
    val order: PlayQueueOrder,
    private val loadMore: (suspend () -> List<VideoListItem>?)? = null,
) {
    private var exhausted = loadMore == null

    /** 还没取到底、并且配了补页的加载器。 */
    val canLoadMore: Boolean get() = !exhausted

    /**
     * 取下一页。
     *
     * 加载器给出的空页、null（它把请求失败吞掉之后）都当作到底了：不为一个不存在的下一页反复重试。
     *
     * @return 这一页的条目；已经取完时为 null
     * @throws kotlinx.coroutines.CancellationException 协程被取消时原样抛出
     */
    internal suspend fun nextBatch(): List<VideoListItem>? {
        if (exhausted) return null
        val loader = loadMore ?: return null
        val batch = loader()
        if (batch.isNullOrEmpty()) {
            exhausted = true
            return null
        }
        return batch
    }
}
