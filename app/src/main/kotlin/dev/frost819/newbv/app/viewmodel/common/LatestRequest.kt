package dev.frost819.newbv.app.viewmodel.common

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 「新一轮请求作废上一轮」：同一个数据源的发起点共用一个实例，它记住上一轮的 Job 和递增的代次。
 *
 * 用户可以快速连续触发同一类请求（刷新、切 Tab、切筛选），响应先后不受控：迟到的旧响应会把新状态盖掉，
 * 或者把已经重置的分页游标改回去。两步都要做（AGENTS.md §6.4.3）：
 * - [restart] 取消上一轮的 Job；
 * - 写状态之前用 [isCurrent] 核对代次——被取消的请求在不可取消的调用段里仍然可能返回。
 *
 * 只在主线程使用，不做同步。
 *
 * @see dev.frost819.newbv.app.viewmodel.home.HomeViewModel.loadRecommend
 */
internal class LatestRequest {
    private var job: Job? = null
    private var generation = 0

    /**
     * 取消上一轮并开始新一轮。
     *
     * @param scope 启动协程的作用域，通常是 `viewModelScope`
     * @param block 这一轮的内容，收到自己的代次；写状态之前用 [isCurrent] 核对它
     */
    fun restart(
        scope: CoroutineScope,
        block: suspend CoroutineScope.(generation: Int) -> Unit,
    ) {
        job?.cancel()
        // 代次在启动之前定下来：协程排队期间又来了新一轮的话，启动时读到的已经是别人的代次
        val mine = ++generation
        job = scope.launch { block(mine) }
    }

    /** 作废上一轮：之后它即使返回也不再是当前这一轮。 */
    fun cancel() {
        job?.cancel()
        job = null
        generation++
    }

    /** [generation] 是否仍是当前这一轮。 */
    fun isCurrent(generation: Int): Boolean = generation == this.generation

    /** 当前是否有请求在进行。 */
    val isActive: Boolean
        get() = job?.isActive == true
}
