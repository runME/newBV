package dev.frost819.newbv.data.datastore

import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow

/**
 * 把「存储值」[StateFlow] 映射成「业务值」[StateFlow]，不启动协程。
 *
 * [value] 同步从源流换算，第一次读到的就是当前值；[collect] 直接复用源流的收集，
 * 没有额外的协程作用域或收集器需要管理。
 *
 * 相比 `map(...).stateIn(scope, SharingStarted.Eagerly, initial)`：后者每调用一次就新建一条
 * 常驻的收集链（泄漏收集器），而且在首个值到达之前只能给出调用方传入的 `initial`，不一定是当前值。
 *
 * @param S 源流的值类型（持久化形式）。
 * @param T 映射后的值类型（业务形式）。
 * @property source 源流。
 * @property transform 存储值到业务值的转换。
 */
internal class MappedStateFlow<S, T>(
    private val source: StateFlow<S>,
    private val transform: (S) -> T,
) : StateFlow<T> {
    override val value: T
        get() = transform(source.value)

    override val replayCache: List<T>
        get() = listOf(value)

    override suspend fun collect(collector: FlowCollector<T>): Nothing {
        source.collect { collector.emit(transform(it)) }
        // StateFlow 的 collect 不会正常返回，这里只是为了满足返回类型
        error("StateFlow.collect returned normally")
    }
}
