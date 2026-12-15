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
import androidx.compose.runtime.LaunchedEffect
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
import dev.frost819.newbv.app.ui.component.settings.SettingListItem
import dev.frost819.newbv.app.ui.screen.settings.SettingsMenuNavItem
import dev.frost819.newbv.app.viewmodel.settings.BackupViewModel

/**
 * 备份与恢复页：把设置、黑名单和弹幕屏蔽规则导出到一个文件，或从文件导回来。
 *
 * 文件写在应用的外部下载目录里，电视上用文件管理器能直接看到；导入可以从 U 盘选。
 * 登录凭证和本机身份不进备份，恢复之后要重新登录；个别设置重启应用后才生效。
 *
 * 结果提示留在页面上而不是只弹一下：导出路径有一长串，电视上 Toast 显示不全。
 *
 * @param modifier 修饰符
 * @param viewModel 页面 ViewModel
 */
@Composable
fun BackupSetting(
    modifier: Modifier = Modifier,
    viewModel: BackupViewModel = hiltViewModel(),
) {
    val scrollState = rememberScrollState()
    val busy by viewModel.busy.collectAsState()
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    val importLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let(viewModel::importBackup)
        }

    LaunchedEffect(viewModel) {
        viewModel.uiEffect.collect { message = it }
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
            text = SettingsMenuNavItem.Backup.displayName,
            style = MaterialTheme.typography.displaySmall,
        )
        Spacer(modifier = Modifier.height(12.dp))

        SettingListItem(
            title = if (busy) "正在处理…" else "导出备份",
            supportText = "全部设置、黑名单和账号的弹幕屏蔽规则写成一个 JSON 文件，放在本应用的下载目录里",
            onClick = { viewModel.exportBackup() },
        )

        SettingListItem(
            title = "导入备份",
            supportText = "从 U 盘或文件管理器里选一个备份文件：设置会被覆盖，黑名单和弹幕规则合并进来",
            onClick = {
                importLauncher.launch(
                    arrayOf("application/json", "text/plain", "application/octet-stream", "*/*"),
                )
            },
        )

        message?.let {
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "备份里不带登录凭证和本机标识：换设备恢复后要重新登录。弹幕规则需要登录后才能加回账号，个别设置重启应用后才生效。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
