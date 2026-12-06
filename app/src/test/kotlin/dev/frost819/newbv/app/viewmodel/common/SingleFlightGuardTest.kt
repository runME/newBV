package dev.frost819.newbv.app.viewmodel.common

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import java.io.IOException

/**
 * [SingleFlightGuard] / [launchSingleFlight] 的单元测试。
 *
 * 验证同一个 key 的操作进行中时被忽略，结束后（成功、失败、超时）可以再次执行，不同 key 互不影响。
 */
class SingleFlightGuardTest {
    private val testDispatcher = StandardTestDispatcher()

    private enum class Action {
        Coin,
        Follow,
    }

    @Test
    fun `second call with the same key is ignored while the first is running`() =
        runTest(testDispatcher) {
            val guard = SingleFlightGuard()
            val gate = CompletableDeferred<Unit>()
            var started = 0

            val first =
                launchSingleFlight(guard, Action.Coin) {
                    started++
                    gate.await()
                }
            val second = launchSingleFlight(guard, Action.Coin) { started++ }
            runCurrent()

            assertThat(first).isNotNull()
            assertThat(second).isNull()
            assertThat(started).isEqualTo(1)
            assertThat(guard.isBusy(Action.Coin)).isTrue()

            gate.complete(Unit)
            runCurrent()

            assertThat(started).isEqualTo(1)
            assertThat(guard.isBusy(Action.Coin)).isFalse()
        }

    @Test
    fun `key is released after the action completes so it can run again`() =
        runTest(testDispatcher) {
            val guard = SingleFlightGuard()
            var runs = 0

            launchSingleFlight(guard, Action.Coin) { runs++ }
            runCurrent()
            launchSingleFlight(guard, Action.Coin) { runs++ }
            runCurrent()

            assertThat(runs).isEqualTo(2)
        }

    @Test
    fun `key is released when the action throws`() =
        runTest(testDispatcher) {
            val guard = SingleFlightGuard()
            val uncaught = mutableListOf<Throwable>()
            val scope =
                CoroutineScope(
                    testDispatcher + SupervisorJob() + CoroutineExceptionHandler { _, error -> uncaught += error },
                )

            // 失败之后必须能重试，否则一次网络错误会让按钮永久点不动
            scope.launchSingleFlight(guard, Action.Coin) { throw IOException("network error") }
            runCurrent()

            assertThat(uncaught).hasSize(1)
            assertThat(guard.isBusy(Action.Coin)).isFalse()

            var retried = false
            val retry = scope.launchSingleFlight(guard, Action.Coin) { retried = true }
            runCurrent()

            assertThat(retry).isNotNull()
            assertThat(retried).isTrue()
        }

    @Test
    fun `key is released when the action times out`() =
        runTest(testDispatcher) {
            val guard = SingleFlightGuard()

            launchSingleFlight(guard, Action.Coin) {
                withTimeout(1_000) { CompletableDeferred<Unit>().await() }
            }
            advanceTimeBy(1_000)
            runCurrent()

            assertThat(guard.isBusy(Action.Coin)).isFalse()
        }

    @Test
    fun `different keys do not block each other`() =
        runTest(testDispatcher) {
            val guard = SingleFlightGuard()
            val gate = CompletableDeferred<Unit>()
            var followStarted = false

            launchSingleFlight(guard, Action.Coin) { gate.await() }
            launchSingleFlight(guard, Action.Follow) { followStarted = true }
            runCurrent()

            assertThat(followStarted).isTrue()
            assertThat(guard.isBusy(Action.Coin)).isTrue()
            assertThat(guard.isBusy(Action.Follow)).isFalse()

            gate.complete(Unit)
        }
}
