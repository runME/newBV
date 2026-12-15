package dev.frost819.newbv.app.ui.component.player

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/**
 * 长按倍速目标值的单元测试：在当前倍速上翻倍，有上下限。
 */
class LongPressSpeedTest {
    @Test
    fun `doubles the current speed`() {
        assertThat(longPressSpeed(1f)).isEqualTo(2f)
        assertThat(longPressSpeed(1.25f)).isEqualTo(2.5f)
        assertThat(longPressSpeed(1.5f)).isEqualTo(3f)
        assertThat(longPressSpeed(2f)).isEqualTo(4f)
    }

    @Test
    fun `never goes below 1x or above the cap`() {
        // 0.5x、0.75x 的人长按至少回到常速
        assertThat(longPressSpeed(0.5f)).isEqualTo(1f)
        assertThat(longPressSpeed(0.75f)).isEqualTo(1.5f)
        // 超过 2x 的当前倍速长按也只到 4x
        assertThat(longPressSpeed(3f)).isEqualTo(4f)
        assertThat(longPressSpeed(4f)).isEqualTo(4f)
    }
}
