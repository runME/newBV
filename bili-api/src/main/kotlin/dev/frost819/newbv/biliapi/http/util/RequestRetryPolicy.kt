package dev.frost819.newbv.biliapi.http.util

import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.http.HttpMethod
import kotlinx.coroutines.CancellationException
import java.net.SocketTimeoutException

/**
 * 网络异常后的重试策略：只重试幂等请求，超时和取消不重试。
 *
 * POST 不重试：请求可能已经被服务端执行，只是响应没回来。投币、发评论、发弹幕、
 * 发短信验证码这类接口重试一次就等于重复提交一次。失败直接交给调用方，由用户决定是否重发。
 *
 * 超时与取消同理：拿不到响应不等于没执行；而且 Ktor 的请求超时（20 秒）长于调用方的
 * 超时保护（10 秒），真超时的时候调用方多半已经放弃这次请求了。
 *
 * @param request 抛出异常的那次请求。
 * @param cause 网络异常。
 * @return 是否重试。
 */
internal fun shouldRetryOnException(
    request: HttpRequestBuilder,
    cause: Throwable,
): Boolean =
    request.method != HttpMethod.Post &&
        cause !is CancellationException &&
        !cause.isTimeout()

/** 整个请求的超时（毫秒），由 Ktor 兜底；连接超时继承共享的 OkHttpClient。 */
internal const val REQUEST_TIMEOUT_MS = 20_000L

/** 单次套接字读写的超时（毫秒）。 */
internal const val SOCKET_TIMEOUT_MS = 20_000L

/** 网络异常后的重试次数（只重试幂等请求，见 [shouldRetryOnException]）。 */
internal const val REQUEST_RETRY_COUNT = 2

/** 是否是连接、读写或整体请求超时。 */
private fun Throwable.isTimeout(): Boolean =
    this is SocketTimeoutException ||
        this is ConnectTimeoutException ||
        this is HttpRequestTimeoutException
