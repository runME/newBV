package dev.frost819.newbv.app.ui.component.settings

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/**
 * [afterInstallerClosed] / [UpdateStatus.dismissAction] 的单元测试。
 *
 * 这两个判定决定更新弹窗在「从安装器回到前台」和「按返回键」时的走向：
 * 前者不能让弹窗永远停在「安装中」，后者不能让下载中的误触直接丢掉下载。
 */
class UpdateStatusExtTest {
    @Test
    fun `coming back from the installer while installing means the install did not finish`() {
        assertThat(UpdateStatus.Installing.afterInstallerClosed()).isEqualTo(UpdateStatus.InstallCancelled)
    }

    @Test
    fun `coming back to the foreground in any other status changes nothing`() {
        // 授权后回到前台时还停在「需要安装权限」，用户要点重试；其余状态也不该被回到前台打断
        UpdateStatus.entries
            .filter { it != UpdateStatus.Installing }
            .forEach { status ->
                assertThat(status.afterInstallerClosed()).isEqualTo(status)
            }
    }

    @Test
    fun `back press during download needs a second press`() {
        assertThat(UpdateStatus.Downloading.dismissAction()).isEqualTo(UpdateDismissAction.ConfirmClose)
    }

    @Test
    fun `back press in any other status closes immediately`() {
        UpdateStatus.entries
            .filter { it != UpdateStatus.Downloading }
            .forEach { status ->
                assertThat(status.dismissAction()).isEqualTo(UpdateDismissAction.Close)
            }
    }
}
