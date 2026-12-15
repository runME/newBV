package dev.frost819.newbv.app.ui.screen.settings.content

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import dev.frost819.newbv.app.ui.component.settings.OptionDialog
import dev.frost819.newbv.app.ui.component.settings.SettingListItem
import dev.frost819.newbv.app.ui.component.settings.SettingSwitchListItem
import dev.frost819.newbv.app.ui.component.settings.displayName
import dev.frost819.newbv.app.ui.screen.settings.SettingsMenuNavItem
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorBlockServer
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorCategory
import dev.frost819.newbv.data.datastore.Prefs
import dev.frost819.newbv.data.datastore.SponsorBlockMode
import java.net.URI

/**
 * 空降助手设置页。
 *
 * 跳过恰饭片段用的分段由社区节点提供（原空降助手项目已经停运，这里只查询、不提交）。
 * 默认关闭；开着的话每播一个视频，把 BV 号和分 P 号发给所选节点查一次，不带账号信息。
 */
@Composable
fun SponsorBlockSetting(modifier: Modifier = Modifier) {
    var mode by remember { mutableStateOf(Prefs.sponsorBlockMode) }
    var categoryMask by remember { mutableStateOf(Prefs.sponsorBlockCategoryMask) }
    var server by remember { mutableStateOf(Prefs.sponsorBlockServer) }
    var showModeDialog by remember { mutableStateOf(false) }
    var showServerDialog by remember { mutableStateOf(false) }

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = SettingsMenuNavItem.SponsorBlock.displayName,
            style = MaterialTheme.typography.displaySmall,
        )
        Spacer(modifier = Modifier.height(12.dp))
        // 联网的对象与发送的内容写在最前面：这是一个默认关闭、要用户知情才打开的功能
        Text(
            modifier = Modifier.fillMaxWidth(),
            text =
                "跳过恰饭片段用的分段由社区节点提供。开启后每播一个视频，会把 BV 号和分 P 号发给所选节点查询一次，" +
                    "不带账号信息；只查询，不提交。默认关闭。",
            style = MaterialTheme.typography.bodyMedium,
        )
        SettingListItem(
            title = "跳过方式",
            supportText = "当前：${mode.displayName}。手动提示时播到分段出提示，按确认键才跳",
            onClick = { showModeDialog = true },
        )
        SponsorCategory.entries.forEach { category ->
            val enabled = categoryMask and category.mask != 0
            SettingSwitchListItem(
                title = category.displayName,
                supportText = category.description,
                checked = enabled,
                onCheckedChange = {
                    // 位掩码跟着枚举的序号走，只动这一位
                    categoryMask = if (it) categoryMask or category.mask else categoryMask and category.mask.inv()
                    Prefs.sponsorBlockCategoryMask = categoryMask
                },
            )
        }
        SettingListItem(
            title = "社区节点",
            supportText = "当前：${server.displayName}（${server.host}）。主节点连不上时换一个试试",
            onClick = { showServerDialog = true },
        )
    }

    if (showModeDialog) {
        OptionDialog(
            options = SponsorBlockMode.entries.toTypedArray(),
            selectedOption = mode,
            onDismiss = { showModeDialog = false },
            onSelect = {
                Prefs.sponsorBlockMode = it
                mode = it
            },
            getDisplayName = { it.displayName },
        )
    }

    if (showServerDialog) {
        OptionDialog(
            options = SponsorBlockServer.entries.toTypedArray(),
            selectedOption = server,
            onDismiss = { showServerDialog = false },
            onSelect = {
                Prefs.sponsorBlockServer = it
                server = it
            },
            getDisplayName = { "${it.displayName}（${it.host}）" },
        )
    }
}

/** 节点地址里的主机名，给设置页显示用。 */
private val SponsorBlockServer.host: String
    get() = runCatching { URI(baseUrl).host }.getOrNull() ?: baseUrl

/** 各类别在设置里的说明。 */
private val SponsorCategory.description: String
    get() =
        when (this) {
            SponsorCategory.Sponsor -> "视频里插入的广告、口播带货"
            SponsorCategory.Intro -> "正片开始前的铺垫"
            SponsorCategory.Outro -> "求三连、订阅之类的收尾"
            SponsorCategory.SelfPromo -> "宣传自己的商品、课程或其它频道"
            SponsorCategory.Interaction -> "三连、关注、点赞提醒"
            SponsorCategory.Preview -> "前情回顾、下集预告"
            SponsorCategory.MusicOffTopic -> "音乐视频里的开场白、幕后花絮"
            SponsorCategory.Filler -> "凑时长的无意义内容"
            SponsorCategory.ExclusiveAccess -> "会员专享、充电专属的提示"
        }
