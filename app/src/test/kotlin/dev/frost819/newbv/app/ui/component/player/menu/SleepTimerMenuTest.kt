package dev.frost819.newbv.app.ui.component.player.menu

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.data.datastore.SleepTimerOption
import org.junit.jupiter.api.Test

/**
 * 定时关闭面板文案的单元测试。
 */
class SleepTimerMenuTest {
    @Test
    fun `formatRemaining shows minutes and seconds under an hour`() {
        assertThat(formatRemaining(900_000L)).isEqualTo("15:00")
        assertThat(formatRemaining(899_001L)).isEqualTo("15:00")
        assertThat(formatRemaining(61_000L)).isEqualTo("1:01")
        assertThat(formatRemaining(59_999L)).isEqualTo("1:00")
        assertThat(formatRemaining(1_001L)).isEqualTo("0:02")
    }

    @Test
    fun `formatRemaining shows hours above an hour and never below zero`() {
        assertThat(formatRemaining(3_600_000L)).isEqualTo("1:00:00")
        // 向上取整：还剩 30 毫秒也显示为下一秒
        assertThat(formatRemaining(5_399_970L)).isEqualTo("1:30:00")
        assertThat(formatRemaining(5_400_030L)).isEqualTo("1:30:01")
        assertThat(formatRemaining(0L)).isEqualTo("0:00")
        assertThat(formatRemaining(-5_000L)).isEqualTo("0:00")
    }

    @Test
    fun `label is the plain option name unless this countdown option is running`() {
        assertThat(sleepTimerLabel(SleepTimerOption.M30, running = SleepTimerOption.M30, remainingMs = null))
            .isEqualTo("30 分钟")
        assertThat(sleepTimerLabel(SleepTimerOption.M30, running = SleepTimerOption.M30, remainingMs = 1_721_000L))
            .isEqualTo("30 分钟 · 28:41")
        // 剩余时间只跟在正在倒计时的那一档后面
        assertThat(sleepTimerLabel(SleepTimerOption.M15, running = SleepTimerOption.M30, remainingMs = 1_721_000L))
            .isEqualTo("15 分钟")
        assertThat(
            sleepTimerLabel(
                SleepTimerOption.END_OF_EPISODE,
                running = SleepTimerOption.END_OF_EPISODE,
                remainingMs = 1_721_000L,
            ),
        ).isEqualTo("播完本集")
        assertThat(sleepTimerLabel(SleepTimerOption.OFF, running = SleepTimerOption.OFF, remainingMs = 1_721_000L))
            .isEqualTo("关闭")
        assertThat(sleepTimerLabel(SleepTimerOption.M60, running = null, remainingMs = 1_721_000L)).isEqualTo("60 分钟")
    }
}
