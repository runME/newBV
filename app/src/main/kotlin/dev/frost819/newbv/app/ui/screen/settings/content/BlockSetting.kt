package dev.frost819.newbv.app.ui.screen.settings.content

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.frost819.newbv.app.ui.component.dialog.PhoneInputDialog
import dev.frost819.newbv.app.ui.component.settings.SettingListItem
import dev.frost819.newbv.app.ui.screen.settings.SettingsMenuNavItem
import dev.frost819.newbv.app.viewmodel.common.RemoteInputViewModel
import dev.frost819.newbv.app.viewmodel.settings.BlockViewModel

/**
 * 屏蔽管理页：用户黑名单。
 *
 * 黑名单只存本机，推荐 / 热门 / 搜索 / 相关视频里不再出现这些 UP。拉黑入口在播放器的交互弹窗（「屏蔽TA」）；
 * 黑名单和设置的备份在「备份与恢复」页。
 *
 * 遥控器上只能取消屏蔽，要拉黑得在播放器里对着视频操作。「用手机管理」给一个二维码，手机扫码后在网页里
 * 按 UID 拉黑、取消屏蔽，改动立刻反映到下面的列表里（见 `RemoteInputService`）。
 *
 * @param modifier 修饰符
 * @param viewModel 页面 ViewModel
 */
@Composable
fun BlockSetting(
    modifier: Modifier = Modifier,
    viewModel: BlockViewModel = hiltViewModel(),
) {
    val scrollState = rememberScrollState()
    val blockedUsers by viewModel.blockedUsers.collectAsState()
    val remoteInput: RemoteInputViewModel = hiltViewModel()
    var showPhoneInput by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(horizontal = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = SettingsMenuNavItem.Block.displayName,
            style = MaterialTheme.typography.displaySmall,
        )
        Spacer(modifier = Modifier.height(12.dp))

        SettingListItem(
            title = "用手机管理",
            supportText = "扫码后在手机上按 UID 拉黑、取消屏蔽；和搜索页的「手机输入」共用同一个局域网服务",
            onClick = { showPhoneInput = true },
        )

        Text(
            text = "已屏蔽的 UP（${blockedUsers.size}）",
            style = MaterialTheme.typography.titleMedium,
        )

        if (blockedUsers.isEmpty()) {
            Text(
                text = "还没有屏蔽任何人：在播放器的「视频交互」弹窗（自定义快捷键「打开视频交互」）里点「屏蔽TA」",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        blockedUsers.forEach { user ->
            SettingListItem(
                title = user.name.ifBlank { "UID ${user.mid}" },
                supportText = "UID ${user.mid}；点按取消屏蔽，刷新后视频会重新出现",
                onClick = { viewModel.unblock(user.mid) },
            )
        }
    }

    if (showPhoneInput) {
        PhoneInputDialog(
            viewModel = remoteInput,
            onDismiss = { showPhoneInput = false },
        )
    }
}
