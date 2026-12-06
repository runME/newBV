package dev.frost819.newbv.biliapi.util

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * [isRegularCancellation] / [onFailureExceptCancellation] 的单元测试。
 *
 * 验证普通取消被重新抛出，超时取消与其他异常交给失败回调（与 core 中同名函数的行为一致）。
 */
class ResultExtTest {
    /** 真实的超时取消异常：构造函数是 internal，只能从 withTimeout 拿到。 */
    private suspend fun timeoutCancellation(): TimeoutCancellationException {
        val error =
            runCatching {
                withTimeout(1) { delay(10_000) }
            }.exceptionOrNull()
        return error as? TimeoutCancellationException ?: error("expected a timeout, got $error")
    }

    @Test
    fun `regular cancellation is rethrown instead of reaching the failure callback`() {
        val handled = mutableListOf<Throwable>()

        val error =
            assertThrows<CancellationException> {
                Result
                    .failure<Unit>(CancellationException("cancelled"))
                    .onFailureExceptCancellation { handled += it }
            }

        assertThat(error).hasMessageThat().isEqualTo("cancelled")
        assertThat(handled).isEmpty()
    }

    @Test
    fun `timeout cancellation reaches the failure callback`() {
        runTest {
            val handled = mutableListOf<Throwable>()

            val result =
                Result
                    .failure<Unit>(timeoutCancellation())
                    .onFailureExceptCancellation { handled += it }

            assertThat(handled).hasSize(1)
            assertThat(result.exceptionOrNull()).isInstanceOf(TimeoutCancellationException::class.java)
        }
    }

    @Test
    fun `other failures reach the failure callback and keep the result`() {
        val handled = mutableListOf<Throwable>()

        val result =
            Result
                .failure<Unit>(IllegalStateException("failed"))
                .onFailureExceptCancellation { handled += it }

        assertThat(handled).hasSize(1)
        assertThat(result.exceptionOrNull()).hasMessageThat().isEqualTo("failed")
    }

    @Test
    fun `success result is untouched`() {
        var called = false

        val result = Result.success("ok").onFailureExceptCancellation { called = true }

        assertThat(called).isFalse()
        assertThat(result.getOrThrow()).isEqualTo("ok")
    }
}
