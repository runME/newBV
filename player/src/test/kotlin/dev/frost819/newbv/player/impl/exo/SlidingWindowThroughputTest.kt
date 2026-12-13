package dev.frost819.newbv.player.impl.exo

import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.google.common.truth.Truth.assertThat
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/**
 * [SlidingWindowThroughput] 的单元测试。
 *
 * 时钟由测试注入，逐毫秒推进，验证分桶、窗口滑动、衰减与归零的换算；
 * media3 的回调参数（数据源、请求描述）吞吐计并不读取，用宽松 mock 顶上即可。
 */
class SlidingWindowThroughputTest {
    private var nowMs = 0L

    /** 桶长 500ms、6 个桶：窗口 3 秒。 */
    private val meter =
        SlidingWindowThroughput(bucketMs = 500L, bucketCount = 6) { nowMs }

    private val dataSource: DataSource = mockk(relaxed = true)
    private val dataSpec: DataSpec = mockk()

    @Test
    fun `bytesPerSecond is zero before any transfer`() {
        assertThat(meter.bytesPerSecondAt(1_000)).isEqualTo(0L)
    }

    @Test
    fun `bytes within the window are averaged over the elapsed time`() {
        // Given: 第 0.2 秒传了 3000 字节，第 0.5 秒又传了 1000 字节
        meter.record(bytes = 3_000, nowMs = 200)
        meter.record(bytes = 1_000, nowMs = 500)

        // When: 第 0.7 秒读数 — Then: 4000 字节 ÷ 0.7 秒（窗口没填满，按实际时间算）
        assertThat(meter.bytesPerSecondAt(700)).isEqualTo(4_000 * 1_000 / 700)
    }

    @Test
    fun `readings right after the first bytes count at least one full bucket`() {
        meter.record(bytes = 1_000, nowMs = 10)

        // 刚传了 10ms 就读：不能按 10ms 算（会被放大 50 倍），至少按一个桶（500ms）算
        assertThat(meter.bytesPerSecondAt(20)).isEqualTo(2_000L)
    }

    @Test
    fun `readings decay while no new bytes arrive and drop to zero when the window has passed`() {
        meter.record(bytes = 500, nowMs = 100)

        // 字节没变、时间在走：读数随流逝时间衰减
        assertThat(meter.bytesPerSecondAt(1_000)).isEqualTo(500L)
        assertThat(meter.bytesPerSecondAt(2_999)).isEqualTo(500 * 1_000 / 2_999)

        // 周期 0（0~500ms）滑出 6 个桶的窗口：归零
        assertThat(meter.bytesPerSecondAt(3_000)).isEqualTo(0L)
    }

    @Test
    fun `only the bytes inside the sliding window are counted`() {
        // 每 100ms 传 100 字节，持续 3 秒：周期 0~5 各 500 字节
        for (timeMs in 0 until 3_000 step 100) {
            meter.record(bytes = 100, nowMs = timeMs.toLong())
        }

        // 第 3.1 秒读数：周期 0 已滑出，剩周期 1~5 的 2500 字节，从周期 1 的起点（500ms）起算
        assertThat(meter.bytesPerSecondAt(3_100)).isEqualTo(2_500 * 1_000 / 2_600)
    }

    @Test
    fun `an expired bucket slot is reused for new bytes`() {
        meter.record(bytes = 1_000, nowMs = 100) // 周期 0
        meter.record(bytes = 2_000, nowMs = 3_100) // 周期 6：与周期 0 共用同一个槽位

        // 周期 0 已作废，不能与周期 6 的字节混在一起；从周期 6 的起点（3 秒）到 3.5 秒
        assertThat(meter.bytesPerSecondAt(3_500)).isEqualTo(4_000L)
    }

    @Test
    fun `non-network and empty transfers are ignored`() {
        meter.onBytesTransferred(dataSource, dataSpec, isNetwork = false, bytesTransferred = 10_000)
        meter.onBytesTransferred(dataSource, dataSpec, isNetwork = true, bytesTransferred = 0)

        assertThat(meter.bytesPerSecondAt(100)).isEqualTo(0L)
    }

    @Test
    fun `network transfers are fed from the listener callback`() {
        meter.onBytesTransferred(dataSource, dataSpec, isNetwork = true, bytesTransferred = 1_000)

        assertThat(meter.bytesPerSecondAt(500)).isEqualTo(2_000L)
    }

    @Test
    fun `bytesPerSecond reads the injected clock`() {
        meter.record(bytes = 1_000, nowMs = 100)
        nowMs = 1_100

        // 从周期 0 的起点到现在 1.1 秒
        assertThat(meter.bytesPerSecond()).isEqualTo(1_000 * 1_000 / 1_100)
    }

    @Test
    fun `non-positive bucket configuration is rejected`() {
        assertThrows(IllegalArgumentException::class.java) { SlidingWindowThroughput(bucketMs = 0) }
        assertThrows(IllegalArgumentException::class.java) { SlidingWindowThroughput(bucketCount = 0) }
    }
}
