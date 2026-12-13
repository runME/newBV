package dev.frost819.newbv.player

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ExtendsTest {
    @Test
    fun `formatMinSec formats milliseconds correctly`() {
        assertEquals("00:00", 0L.formatMinSec())
        assertEquals("00:01", 1000L.formatMinSec())
        assertEquals("00:59", 59000L.formatMinSec())
        assertEquals("01:00", 60000L.formatMinSec())
        assertEquals("01:30", 90000L.formatMinSec())
        assertEquals("10:00", 600000L.formatMinSec())
        assertEquals("59:59", 3599000L.formatMinSec())
        assertEquals("60:00", 3600000L.formatMinSec())
        assertEquals("99:59", 5999000L.formatMinSec())
    }

    @Test
    fun `formatMinSec returns dots for negative values`() {
        assertEquals("...", (-1L).formatMinSec())
        assertEquals("...", (-1000L).formatMinSec())
    }

    @Test
    fun `formatBitrateKbps converts bps to kbps`() {
        assertEquals("192 kbps", 192_000.formatBitrateKbps())
        assertEquals("1000 kbps", 1_000_000.formatBitrateKbps())
        assertEquals("0 kbps", 999.formatBitrateKbps())
    }

    @Test
    fun `formatBitrateKbps returns unknown for missing value`() {
        assertEquals("未知", 0.formatBitrateKbps())
        assertEquals("未知", (-1).formatBitrateKbps())
    }

    @Test
    fun `formatBytesPerSecond switches to MB per second above 1024 KB`() {
        assertThat(0L.formatBytesPerSecond()).isEqualTo("0 KB/s")
        assertThat(1_024L.formatBytesPerSecond()).isEqualTo("1 KB/s")
        // 356000 / 1024 = 347.66，不带小数
        assertThat(356_000L.formatBytesPerSecond()).isEqualTo("348 KB/s")
        // 1200000 / 1024 / 1024 = 1.14
        assertThat(1_200_000L.formatBytesPerSecond()).isEqualTo("1.1 MB/s")
        assertThat((5L * 1024 * 1024).formatBytesPerSecond()).isEqualTo("5.0 MB/s")
    }
}
