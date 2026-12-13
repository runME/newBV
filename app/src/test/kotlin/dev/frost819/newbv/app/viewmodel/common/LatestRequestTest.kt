package dev.frost819.newbv.app.viewmodel.common

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * [LatestRequest] 的单元测试。
 *
 * 验证「新一轮作废上一轮」的两步：取消上一轮的 Job，以及按代次核对迟到的结果。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LatestRequestTest {
    private val testDispatcher = StandardTestDispatcher()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `restart cancels the round still in flight`() =
        runTest(testDispatcher) {
            val request = LatestRequest()
            val firstGate = CompletableDeferred<Unit>()
            var finished = 0
            val scope = CoroutineScope(Dispatchers.Main + Job())

            request.restart(scope) { firstGate.await() }
            runCurrent()
            assertThat(request.isActive).isTrue()

            request.restart(scope) { finished++ }
            runCurrent()

            // Given: 上一轮还挂在门槛上，新一轮已经在跑
            assertThat(finished).isEqualTo(1)
            firstGate.complete(Unit)
            runCurrent()

            // Then: 上一轮被取消，没有继续往下走
            assertThat(request.isActive).isFalse()
            scope.cancel()
        }

    @Test
    fun `isCurrent rejects the generation of a superseded round`() =
        runTest(testDispatcher) {
            val request = LatestRequest()
            val gate = CompletableDeferred<Unit>()
            val generations = mutableListOf<Int>()
            val scope = CoroutineScope(Dispatchers.Main + Job())

            request.restart(scope) { generation ->
                gate.await()
                generations.add(generation)
            }
            runCurrent()
            request.restart(scope) { generation -> generations.add(generation) }
            runCurrent()
            gate.complete(Unit)
            runCurrent()

            assertThat(generations).hasSize(1)
            scope.cancel()
        }

    @Test
    fun `cancel invalidates the round without starting a new one`() =
        runTest(testDispatcher) {
            val request = LatestRequest()
            val gate = CompletableDeferred<Unit>()
            var finished = false
            val scope = CoroutineScope(Dispatchers.Main + Job())

            request.restart(scope) {
                gate.await()
                finished = true
            }
            val generationAtStart = 1
            request.cancel()
            gate.complete(Unit)
            runCurrent()

            // Given: 这一轮挂在门槛上时被作废
            // Then: 门槛放开后它也不往下走了，代次核对同样过不了
            assertThat(finished).isFalse()
            assertThat(request.isCurrent(generationAtStart)).isFalse()
            assertThat(request.isActive).isFalse()
            scope.cancel()
        }

    @Test
    fun `a superseded generation is no longer current`() =
        runTest(testDispatcher) {
            val request = LatestRequest()
            val scope = CoroutineScope(Dispatchers.Main + Job())
            var firstGeneration = 0

            request.restart(scope) { generation -> firstGeneration = generation }
            runCurrent()

            // Given: 第一轮还在时它是当前这一轮
            assertThat(request.isCurrent(firstGeneration)).isTrue()

            // When: 新一轮开始（取消上一轮、代次递增）
            request.restart(scope) { }

            // Then: 旧代次即使此刻才返回，核对也过不了
            assertThat(request.isCurrent(firstGeneration)).isFalse()
            runCurrent()
            request.cancel()
            assertThat(request.isCurrent(firstGeneration)).isFalse()
            scope.cancel()
        }
}
