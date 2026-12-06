package dev.frost819.newbv.app.viewmodel.common

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 写操作的单飞守卫：同一个 key 的操作还在进行时，新的调用直接忽略。
 *
 * 遥控器上连按两下确认键、或者长按触发按键重复时，同一个写操作会在上一次请求返回前被再次触发。
 * 「读当前状态再取反」的操作（追番、投币）第二次调用读到的还是旧状态，结果是同样的请求发两遍：
 * 界面状态翻转两次之后与服务端对不上，投币则会多扣硬币。
 *
 * 只在主线程使用，不做同步。
 *
 * @see launchSingleFlight
 */
internal class SingleFlightGuard {
    private val inFlight = mutableSetOf<Any>()

    /** 占住 [key]；已经在进行中时返回 false。 */
    fun begin(key: Any): Boolean = inFlight.add(key)

    /** 归还 [key]，之后同一个操作可以再次执行。 */
    fun end(key: Any) {
        inFlight.remove(key)
    }

    /** [key] 对应的操作是否正在进行。 */
    fun isBusy(key: Any): Boolean = key in inFlight
}

/**
 * 在 [scope] 里启动一个受 [guard] 保护的协程：[key] 对应的操作正在进行时什么都不做。
 *
 * 协程结束（无论成功、失败还是被取消）时自动归还 [key]，调用方不需要手动清理。
 *
 * @param scope 启动协程的作用域，通常是 `viewModelScope`。
 * @param guard 单飞守卫。
 * @param key 操作标识，同一个 key 的操作互斥。
 * @param block 操作内容。
 * @return 新启动的协程；被忽略时返回 null。
 */
internal fun CoroutineScope.launchSingleFlight(
    guard: SingleFlightGuard,
    key: Any,
    block: suspend CoroutineScope.() -> Unit,
): Job? {
    if (!guard.begin(key)) return null
    return launch {
        try {
            block()
        } finally {
            guard.end(key)
        }
    }
}
