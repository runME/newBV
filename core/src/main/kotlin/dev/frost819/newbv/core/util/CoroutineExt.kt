package dev.frost819.newbv.core.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

/**
 * 是否为「普通取消」：协程作用域被取消（页面销毁、任务被新任务替代），而不是请求超时。
 *
 * 普通取消不是业务失败，捕获后必须原样抛出，否则会破坏结构化并发，还会被当成
 * 加载失败写进日志、把界面置成错误态。超时取消（[TimeoutCancellationException]）
 * 是 `withTimeout` 到期的结果，按失败处理。
 */
fun Throwable.isRegularCancellation(): Boolean = this is CancellationException && this !is TimeoutCancellationException

/**
 * [Result.onFailure] 的变体：普通取消原样抛出，其余异常才交给 [action]。
 *
 * `runCatching` 会把 [CancellationException] 一起捕获。用它包裹挂起调用时，
 * 失败分支一律改用本函数，免得每个调用点各写一遍判断（写漏了就吞掉取消）。
 *
 * @param action 处理非取消异常的回调
 * @return 原始 [Result]，便于链式调用
 */
inline fun <T> Result<T>.onFailureExceptCancellation(action: (Throwable) -> Unit): Result<T> {
    onFailure { error ->
        if (error.isRegularCancellation()) {
            throw error
        }
        action(error)
    }
    return this
}
