package dev.frost819.newbv.app.ui.component.player.menu

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/**
 * AI 总结面板的纯逻辑：提纲时间前缀的格式。
 */
class AiSummaryMenuTest {
    @Test
    fun `outline timestamp is mm ss below an hour and h mm ss above`() {
        assertThat(formatOutlineTimestamp(0L)).isEqualTo("00:00")
        assertThat(formatOutlineTimestamp(59L)).isEqualTo("00:59")
        assertThat(formatOutlineTimestamp(61L)).isEqualTo("01:01")
        assertThat(formatOutlineTimestamp(3_599L)).isEqualTo("59:59")
        assertThat(formatOutlineTimestamp(3_600L)).isEqualTo("1:00:00")
        assertThat(formatOutlineTimestamp(3_661L)).isEqualTo("1:01:01")
    }

    @Test
    fun `negative outline timestamps are shown as zero`() {
        assertThat(formatOutlineTimestamp(-5L)).isEqualTo("00:00")
    }
}
