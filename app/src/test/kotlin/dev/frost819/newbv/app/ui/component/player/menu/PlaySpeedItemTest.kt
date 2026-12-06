package dev.frost819.newbv.app.ui.component.player.menu

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.data.datastore.PlaySpeed
import org.junit.jupiter.api.Test

/**
 * [PlaySpeedItem] 的单元测试。
 *
 * 验证倍速菜单的预设顺序、按倍速匹配，以及与持久化枚举 [PlaySpeed] 的一致性。
 */
class PlaySpeedItemTest {
    @Test
    fun `entries are listed from fastest to slowest`() {
        val speeds = PlaySpeedItem.entries.map { it.speed }

        assertThat(speeds).isInOrder(Comparator.reverseOrder<Float>())
    }

    @Test
    fun `0_75x sits between 1_0x and 0_5x`() {
        val names = PlaySpeedItem.entries.map { it.displayName }

        assertThat(names).containsExactly("2.0x", "1.5x", "1.25x", "1.0x", "0.75x", "0.5x").inOrder()
    }

    @Test
    fun `fromSpeed matches every preset`() {
        PlaySpeedItem.entries.forEach { item ->
            assertThat(PlaySpeedItem.fromSpeed(item.speed)).isEqualTo(item)
        }
    }

    @Test
    fun `fromSpeed falls back to 1x for unknown speed`() {
        assertThat(PlaySpeedItem.fromSpeed(3f)).isEqualTo(PlaySpeedItem.X1)
    }

    @Test
    fun `codes are unique and agree with persisted PlaySpeed`() {
        val codes = PlaySpeedItem.entries.map { it.code }

        assertThat(codes.toSet()).hasSize(codes.size)
        PlaySpeedItem.entries.forEach { item ->
            assertThat(PlaySpeed.fromCode(item.code).speed).isEqualTo(item.speed)
        }
    }
}
