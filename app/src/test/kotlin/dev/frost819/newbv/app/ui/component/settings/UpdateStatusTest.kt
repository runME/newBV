package dev.frost819.newbv.app.ui.component.settings

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/**
 * [UpdateStatus] 枚举的单元测试。
 */
class UpdateStatusTest {
    @Test
    fun enum_hasTenEntries() {
        // InstallCancelled：调起过安装器、回到应用时却没装上，见 UpdateStatusExt.afterInstallerClosed
        assertThat(UpdateStatus.entries).hasSize(10)
    }

    @Test
    fun enum_containsExpectedStates() {
        assertThat(UpdateStatus.entries).containsAtLeast(
            UpdateStatus.UpdatingInfo,
            UpdateStatus.Ready,
            UpdateStatus.Downloading,
            UpdateStatus.Installing,
            UpdateStatus.NoAvailableUpdate,
            UpdateStatus.CheckError,
            UpdateStatus.DownloadError,
            UpdateStatus.InstallError,
            UpdateStatus.InstallPermissionRequired,
            UpdateStatus.InstallCancelled,
        )
    }
}
