package dev.frost819.newbv.app.ui.screen.personal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.navigation.NavController
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import dev.frost819.newbv.app.entity.player.PlayQueueOrder
import dev.frost819.newbv.app.ui.component.dialog.InitialFocusRequest
import dev.frost819.newbv.app.ui.navigation.VideoPlayerRoute
import dev.frost819.newbv.app.ui.navigation.navigateToVideoPlayer
import dev.frost819.newbv.app.viewmodel.personal.PersonalUiEffect
import dev.frost819.newbv.core.focus.focusInvertedColors
import dev.frost819.newbv.core.focus.touchClickable

/**
 * 列表顶部的「播放全部」入口：选中后弹出顺序选择（[PlayAllOrderDialog]）。
 *
 * 稍后再看与收藏页共用。放在网格的第一个整行里，从上方的 Tab / 收藏夹栏按下键就落在它上面。
 *
 * @param count 当前列表里的视频数，显示在按钮上
 * @param onClick 选中后的回调
 * @param modifier 焦点恢复等修饰，由调用方加在上面
 */
@Composable
internal fun PlayAllHeader(
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.touchClickable(onClick = onClick),
        shape = ClickableSurfaceDefaults.shape(shape = RoundedCornerShape(50)),
        colors =
            focusInvertedColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = "播放全部 ($count)",
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

/**
 * 「播放全部」的播放顺序弹窗：顺序、倒序、随机，选中即开始播放并关闭。
 *
 * 用 [Dialog] 而不是叠层，方向键不会漏到下面的列表（§11.2.1）；初始焦点在第一项上，
 * 且只在首次布局后请求一次（§11.2.6）。
 *
 * @param onSelect 选中某个顺序
 * @param onDismiss 关闭
 */
@Composable
internal fun PlayAllOrderDialog(
    onSelect: (PlayQueueOrder) -> Unit,
    onDismiss: () -> Unit,
) {
    val firstOptionFocus = remember { FocusRequester() }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(48.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier =
                    Modifier
                        .width(400.dp)
                        .onGloballyPositioned(InitialFocusRequest(firstOptionFocus)),
                shape = MaterialTheme.shapes.large,
                colors =
                    SurfaceDefaults.colors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ),
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "播放全部",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    PlayQueueOrder.entries.forEachIndexed { index, order ->
                        Surface(
                            onClick = { onSelect(order) },
                            modifier =
                                (if (index == 0) Modifier.focusRequester(firstOptionFocus) else Modifier)
                                    .fillMaxWidth()
                                    .touchClickable(onClick = { onSelect(order) }),
                            shape = ClickableSurfaceDefaults.shape(shape = RoundedCornerShape(8.dp)),
                            colors =
                                focusInvertedColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                    contentColor = MaterialTheme.colorScheme.onSurface,
                                ),
                        ) {
                            Text(
                                text = order.displayName,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 「播放全部」建好队列后直接进播放器。
 *
 * 不经详情页：详情页会把它自己那一个视频的列表写回播放列表，刚建好的队列就被顶掉了。
 *
 * @param effect 带着第一项的播放事件
 */
internal fun NavController.openPlayerFromPlayAll(effect: PersonalUiEffect.OpenPlayer) {
    navigateToVideoPlayer(
        VideoPlayerRoute(
            aid = effect.aid,
            cid = effect.cid,
            bvid = effect.bvid,
            epid = effect.epid?.toLong(),
            title = effect.title,
            cover = effect.cover,
        ),
    )
}
