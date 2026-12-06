package dev.frost819.newbv.biliapi.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

/**
 * 是否是应当向上传播的协程取消。
 *
 * 超时取消（[TimeoutCancellationException]）不算：它是 `withTimeout` 的正常失败结果，
 * 调用方需要按失败处理。
 *
 * 与 `dev.frost819.newbv.core.util.isRegularCancellation` 语义一致。bili-api 是纯 JVM 模块，
 * 依赖不了 Android 模块 core，所以在这里保留一份；两边的实现要一起改。
 */
internal fun Throwable.isRegularCancellation(): Boolean =
    this is CancellationException && this !is TimeoutCancellationException

/**
 * 失败时执行 [action]，但普通取消（非超时）原样抛出。
 *
 * `runCatching` 会把协程取消也当成失败捕获。吞掉取消的后果是取消之后仍然走失败分支，
 * 比如记一条并不存在的失败日志、再发一次注定失败的降级请求，所以取消必须重抛。
 *
 * @param action 非取消失败时执行的回调。
 * @return 原始 [Result]。
 */
internal inline fun <T> Result<T>.onFailureExceptCancellation(action: (Throwable) -> Unit): Result<T> {
    onFailure { error ->
        if (error.isRegularCancellation()) throw error
        action(error)
    }
    return this
}
