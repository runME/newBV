package dev.frost819.newbv.app.ui.screen.settings

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/**
 * [SettingsMenuNavItem] 枚举的单元测试。
 */
class SettingsMenuNavItemTest {
    @Test
    fun enum_hasEightEntries() {
        assertThat(SettingsMenuNavItem.entries).hasSize(9)
    }

    @Test
    fun enum_entriesInExpectedOrder() {
        assertThat(SettingsMenuNavItem.entries[0]).isEqualTo(SettingsMenuNavItem.AudioVideo)
        assertThat(SettingsMenuNavItem.entries[1]).isEqualTo(SettingsMenuNavItem.SponsorBlock)
        assertThat(SettingsMenuNavItem.entries[2]).isEqualTo(SettingsMenuNavItem.UI)
        assertThat(SettingsMenuNavItem.entries[3]).isEqualTo(SettingsMenuNavItem.Other)
        assertThat(SettingsMenuNavItem.entries[4]).isEqualTo(SettingsMenuNavItem.Block)
        assertThat(SettingsMenuNavItem.entries[5]).isEqualTo(SettingsMenuNavItem.Backup)
        assertThat(SettingsMenuNavItem.entries[6]).isEqualTo(SettingsMenuNavItem.Storage)
        assertThat(SettingsMenuNavItem.entries[7]).isEqualTo(SettingsMenuNavItem.Info)
        assertThat(SettingsMenuNavItem.entries[8]).isEqualTo(SettingsMenuNavItem.About)
    }

    @Test
    fun displayNames_allNonEmpty() {
        SettingsMenuNavItem.entries.forEach { item ->
            assertThat(item.displayName).isNotEmpty()
        }
    }

    @Test
    fun displayNames_knownValues() {
        assertThat(SettingsMenuNavItem.AudioVideo.displayName).isEqualTo("播放设置")
        assertThat(SettingsMenuNavItem.SponsorBlock.displayName).isEqualTo("空降助手")
        assertThat(SettingsMenuNavItem.UI.displayName).isEqualTo("界面设置")
        assertThat(SettingsMenuNavItem.Other.displayName).isEqualTo("更多设置")
        assertThat(SettingsMenuNavItem.Block.displayName).isEqualTo("屏蔽管理")
        assertThat(SettingsMenuNavItem.Backup.displayName).isEqualTo("备份与恢复")
        assertThat(SettingsMenuNavItem.Storage.displayName).isEqualTo("存储管理")
        assertThat(SettingsMenuNavItem.Info.displayName).isEqualTo("设备信息")
        assertThat(SettingsMenuNavItem.About.displayName).isEqualTo("关于")
    }
}
