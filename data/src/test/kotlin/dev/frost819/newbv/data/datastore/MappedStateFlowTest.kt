package dev.frost819.newbv.data.datastore

import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/**
 * [MappedStateFlow] 的单元测试。
 *
 * 验证 value 同步映射源流、collect 先给当前值再给每次更新、replayCache 与 value 一致。
 */
class MappedStateFlowTest {
    @Test
    fun `value is mapped from the source synchronously`() {
        val source = MutableStateFlow(1)
        val mapped = MappedStateFlow(source) { it * 2 }

        assertThat(mapped.value).isEqualTo(2)

        source.value = 5

        assertThat(mapped.value).isEqualTo(10)
    }

    @Test
    fun `collect emits the current value first and then every change`() =
        runTest {
            val source = MutableStateFlow("a")
            val mapped = MappedStateFlow(source) { it.uppercase() }

            mapped.test {
                assertThat(awaitItem()).isEqualTo("A")

                source.value = "b"
                assertThat(awaitItem()).isEqualTo("B")

                source.value = "c"
                assertThat(awaitItem()).isEqualTo("C")
            }
        }

    @Test
    fun `replayCache holds exactly the current value`() {
        val source = MutableStateFlow(3)
        val mapped = MappedStateFlow(source) { it + 1 }

        assertThat(mapped.replayCache).containsExactly(4)

        source.value = 4

        assertThat(mapped.replayCache).containsExactly(5)
    }
}
