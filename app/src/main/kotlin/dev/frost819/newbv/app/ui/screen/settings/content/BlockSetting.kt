package dev.frost819.newbv.app.ui.screen.settings.content

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.frost819.newbv.app.ui.component.settings.SettingListItem
import dev.frost819.newbv.app.ui.screen.settings.SettingsMenuNavItem
import dev.frost819.newbv.app.viewmodel.settings.BlockViewModel

/**
 * 屏蔽管理页：用户黑名单与屏蔽规则的备份。
 *
 * 黑名单只存本机，推荐 / 热门 / 搜索 / 相关视频里不再出现这些 UP；备份文件同时装着账号的云端弹幕规则，
 * 导入时逐条加回服务端（需要登录）。拉黑入口在播放器的交互弹窗（「屏蔽TA」）。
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
    val busy by viewModel.busy.collectAsState()
    val importLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let(viewModel::importBackup)
        }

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
            title = if (busy) "正在处理…" else "导出屏蔽备份",
            supportText = "黑名单和账号的弹幕屏蔽规则写成一个 JSON 文件，放在本应用的下载目录里",
            onClick = { viewModel.exportBackup() },
        )

        SettingListItem(
            title = "导入屏蔽备份",
            supportText = "从 U 盘或文件管理器里选一个备份文件；弹幕规则需要登录后才能加回账号",
            onClick = {
                importLauncher.launch(
                    arrayOf("application/json", "text/plain", "application/octet-stream", "*/*"),
                )
            },
        )

        Spacer(modifier = Modifier.height(12.dp))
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
}
