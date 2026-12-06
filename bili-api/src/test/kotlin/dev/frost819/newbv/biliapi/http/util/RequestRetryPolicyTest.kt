package dev.frost819.newbv.biliapi.http.util

import com.google.common.truth.Truth.assertThat
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.http.HttpMethod
import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * [shouldRetryOnException] 的单元测试。
 *
 * 验证只有幂等请求在普通网络异常时重试：POST（投币、发评论、发验证码）、超时、取消都不重试。
 */
class RequestRetryPolicyTest {
    private fun shouldRetry(
        method: HttpMethod,
        cause: Throwable,
    ): Boolean {
        val request = HttpRequestBuilder()
        request.method = method
        return shouldRetryOnException(request, cause)
    }

    @Test
    fun `get request is retried on a network error`() {
        assertThat(shouldRetry(HttpMethod.Get, IOException("connection reset"))).isTrue()
    }

    @Test
    fun `delete request is retried on a network error`() {
        assertThat(shouldRetry(HttpMethod.Delete, IOException("connection reset"))).isTrue()
    }

    @Test
    fun `post request is never retried`() {
        assertThat(shouldRetry(HttpMethod.Post, IOException("connection reset"))).isFalse()
    }

    @Test
    fun `socket timeout is not retried`() {
        assertThat(shouldRetry(HttpMethod.Get, SocketTimeoutException("read timed out"))).isFalse()
    }

    @Test
    fun `connect timeout is not retried`() {
        val cause = ConnectTimeoutException("connect timed out", IOException("cause"))

        assertThat(shouldRetry(HttpMethod.Get, cause)).isFalse()
    }

    @Test
    fun `request timeout is not retried`() {
        val cause = HttpRequestTimeoutException(HttpRequestBuilder())

        assertThat(shouldRetry(HttpMethod.Get, cause)).isFalse()
    }

    @Test
    fun `cancellation is not retried`() {
        assertThat(shouldRetry(HttpMethod.Get, CancellationException("cancelled"))).isFalse()
    }
}
