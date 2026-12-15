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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.frost819.newbv.app.entity.player.shortcut.PlayerCustomShortcutsStore
import dev.frost819.newbv.app.ui.component.settings.OptionDialog
import dev.frost819.newbv.app.ui.component.settings.SettingListItem
import dev.frost819.newbv.app.ui.component.settings.SettingSwitchListItem
import dev.frost819.newbv.app.ui.component.settings.displayName
import dev.frost819.newbv.app.ui.screen.settings.SettingsMenuNavItem
import dev.frost819.newbv.data.datastore.ActionAfterPlay
import dev.frost819.newbv.data.datastore.Audio
import dev.frost819.newbv.data.datastore.PlaySpeed
import dev.frost819.newbv.data.datastore.Prefs
import dev.frost819.newbv.data.datastore.Resolution
import dev.frost819.newbv.data.datastore.SleepTimerOption
import dev.frost819.newbv.data.datastore.VideoCodec
import dev.frost819.newbv.data.datastore.VideoEnhanceMode

/**
 * 音视频设置页。
 *
 * 画质/编码/音轨/倍速/播放结束动作/快捷键/软解。
 */
@Composable
fun AudioVideoSetting(modifier: Modifier = Modifier) {
    val scrollState = rememberScrollState()

    var showResolutionDialog by remember { mutableStateOf(false) }
    var showAudioCodecDialog by remember { mutableStateOf(false) }
    var showVideoCodecDialog by remember { mutableStateOf(false) }
    var showPlaySpeedDialog by remember { mutableStateOf(false) }
    var showActionAfterPlayDialog by remember { mutableStateOf(false) }
    var showPlayerCustomShortcutsDialog by remember { mutableStateOf(false) }

    var selectedResolution by remember { mutableStateOf(Prefs.defaultQuality) }
    var hdrQualityEnabled by remember { mutableStateOf(Prefs.hdrQualityEnabled) }
    var selectedVideoCodec by remember { mutableStateOf(Prefs.defaultVideoCodec) }
    var selectedAudioCodec by remember { mutableStateOf(Prefs.defaultAudio) }
    var selectedPlaySpeed by remember { mutableStateOf(Prefs.defaultPlaySpeed) }
    var selectedActionAfterPlay by remember { mutableStateOf(Prefs.actionAfterPlay) }
    var skipIntro by remember { mutableStateOf(Prefs.skipIntro) }
    var skipOutro by remember { mutableStateOf(Prefs.skipOutro) }
    var sleepTimer by remember { mutableStateOf(SleepTimerOption.fromMinutes(Prefs.sleepTimerMinutes)) }
    var showSleepTimerDialog by remember { mutableStateOf(false) }
    var playerCustomShortcuts by remember { mutableStateOf(PlayerCustomShortcutsStore.get()) }

    var enableSoftwareVideoDecoder by remember { mutableStateOf(Prefs.enableSoftwareVideoDecoder) }
    var showPlayerDebugInfo by remember { mutableStateOf(Prefs.showPlayerDebugInfo) }
    var autoSelectCdn by remember { mutableStateOf(Prefs.autoSelectCdn) }
    var preferRemaster by remember { mutableStateOf(Prefs.preferRemaster) }
    var videoEnhanceMode by remember { mutableStateOf(Prefs.videoEnhanceMode) }

    var showVideoEnhanceModeDialog by remember { mutableStateOf(false) }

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
            text = SettingsMenuNavItem.AudioVideo.displayName,
            style = MaterialTheme.typography.displaySmall,
        )
        Spacer(modifier = Modifier.height(12.dp))
        SettingListItem(
            title = "默认分辨率",
            supportText = "当前：${selectedResolution.displayName}",
            onClick = { showResolutionDialog = true },
        )
        SettingSwitchListItem(
            title = "HDR 画质",
            supportText = "关闭后不使用 HDR 与杜比视界档位，默认画质取默认分辨率下最好的 SDR 档",
            checked = hdrQualityEnabled,
            onCheckedChange = {
                hdrQualityEnabled = it
                Prefs.hdrQualityEnabled = it
            },
        )
        SettingListItem(
            title = "默认视频编码",
            supportText = "当前：${selectedVideoCodec.displayName}",
            onClick = { showVideoCodecDialog = true },
        )
        SettingListItem(
            title = "默认音频编码",
            supportText = "当前：${selectedAudioCodec.displayName}",
            onClick = { showAudioCodecDialog = true },
        )
        SettingListItem(
            title = "默认播放速度",
            supportText = "当前：${selectedPlaySpeed.displayName}",
            onClick = { showPlaySpeedDialog = true },
        )
        SettingListItem(
            title = "播放结束动作",
            supportText = "当前：${selectedActionAfterPlay.displayName}",
            onClick = { showActionAfterPlayDialog = true },
        )
        SettingListItem(
            title = "定时关闭",
            supportText = "当前：${sleepTimer.displayName}。打开播放器时按它计时，到点暂停播放；播放器的设置菜单里也能随时改",
            onClick = { showSleepTimerDialog = true },
        )
        SettingSwitchListItem(
            title = "跳过番剧片头",
            supportText = "播到片头时自动跳到片头结束；自己拖回去看的话本集不再跳",
            checked = skipIntro,
            onCheckedChange = {
                skipIntro = it
                Prefs.skipIntro = it
            },
        )
        SettingSwitchListItem(
            title = "跳过番剧片尾",
            supportText = "播到片尾时自动跳到片尾结束（通常是连播下一集）",
            checked = skipOutro,
            onCheckedChange = {
                skipOutro = it
                Prefs.skipOutro = it
            },
        )
        SettingListItem(
            title = "自定义播放快捷键",
            supportText = "当前：${playerCustomShortcuts.size} 个绑定",
            onClick = { showPlayerCustomShortcutsDialog = true },
        )
        SettingSwitchListItem(
            title = "软解视频",
            supportText = "使用软件解码器（兼容性更好但性能较低）",
            checked = enableSoftwareVideoDecoder,
            onCheckedChange = {
                enableSoftwareVideoDecoder = it
                Prefs.enableSoftwareVideoDecoder = it
            },
        )
        SettingSwitchListItem(
            title = "优先播放智能修复",
            supportText = "服务端修复后的独立清晰度（需大会员）；不超过默认分辨率时自动选用",
            checked = preferRemaster,
            onCheckedChange = {
                preferRemaster = it
                Prefs.preferRemaster = it
            },
        )
        SettingListItem(
            title = "画质增强",
            supportText = "当前：${videoEnhanceMode.displayName}。用 GPU 放大并锐化，可能使电视自带的运动补偿失效",
            onClick = { showVideoEnhanceModeDialog = true },
        )
        SettingSwitchListItem(
            title = "播放器调试信息",
            supportText = "在播放画面上显示分辨率、编码、码率等信息",
            checked = showPlayerDebugInfo,
            onCheckedChange = {
                showPlayerDebugInfo = it
                Prefs.showPlayerDebugInfo = it
            },
        )
        SettingSwitchListItem(
            title = "自动选择最优 CDN",
            supportText = "起播前对候选节点测速并选择最快者，失败时自动切换；可能略微增加起播等待",
            checked = autoSelectCdn,
            onCheckedChange = {
                autoSelectCdn = it
                Prefs.autoSelectCdn = it
            },
        )
    }

    if (showResolutionDialog) {
        OptionDialog(
            options = Resolution.entries.toTypedArray(),
            selectedOption = selectedResolution,
            onDismiss = { showResolutionDialog = false },
            onSelect = {
                Prefs.defaultQuality = it
                selectedResolution = it
            },
            getDisplayName = { it.displayName },
        )
    }

    if (showVideoCodecDialog) {
        OptionDialog(
            options = VideoCodec.entries.toTypedArray(),
            selectedOption = selectedVideoCodec,
            onDismiss = { showVideoCodecDialog = false },
            onSelect = {
                Prefs.defaultVideoCodec = it
                selectedVideoCodec = it
            },
            getDisplayName = { it.displayName },
        )
    }

    if (showAudioCodecDialog) {
        OptionDialog(
            options = Audio.entries.toTypedArray(),
            selectedOption = selectedAudioCodec,
            onDismiss = { showAudioCodecDialog = false },
            onSelect = {
                Prefs.defaultAudio = it
                selectedAudioCodec = it
            },
            getDisplayName = { it.displayName },
        )
    }

    if (showPlaySpeedDialog) {
        OptionDialog(
            options = PlaySpeed.entries.toTypedArray(),
            selectedOption = selectedPlaySpeed,
            onDismiss = { showPlaySpeedDialog = false },
            onSelect = {
                Prefs.defaultPlaySpeed = it
                selectedPlaySpeed = it
            },
            getDisplayName = { it.displayName },
        )
    }

    if (showActionAfterPlayDialog) {
        OptionDialog(
            options = ActionAfterPlay.entries.toTypedArray(),
            selectedOption = selectedActionAfterPlay,
            onDismiss = { showActionAfterPlayDialog = false },
            onSelect = {
                Prefs.actionAfterPlay = it
                selectedActionAfterPlay = it
            },
            getDisplayName = { it.displayName },
        )
    }

    if (showSleepTimerDialog) {
        OptionDialog(
            options = SleepTimerOption.entries.toTypedArray(),
            selectedOption = sleepTimer,
            onDismiss = { showSleepTimerDialog = false },
            onSelect = {
                Prefs.sleepTimerMinutes = it.minutes
                sleepTimer = it
            },
            getDisplayName = { it.displayName },
        )
    }

    if (showVideoEnhanceModeDialog) {
        OptionDialog(
            options = VideoEnhanceMode.entries.toTypedArray(),
            selectedOption = videoEnhanceMode,
            onDismiss = { showVideoEnhanceModeDialog = false },
            onSelect = {
                Prefs.videoEnhanceMode = it
                videoEnhanceMode = it
            },
            getDisplayName = { it.displayName },
        )
    }

    if (showPlayerCustomShortcutsDialog) {
        PlayerCustomShortcutsDialog(
            onDismiss = { showPlayerCustomShortcutsDialog = false },
            onShortcutsChanged = { playerCustomShortcuts = it },
        )
    }
}
