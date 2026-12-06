package dev.frost819.newbv.app.ui.component.dialog

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.FilterChip
import dev.frost819.newbv.biliapi.entity.FavoriteFolderMetadata
import dev.frost819.newbv.core.focus.touchClickable

/**
 * 选择收藏夹对话框。
 *
 * 打开时焦点落在第一个收藏夹，之后完全交给遥控器方向键移动。
 *
 * @param folders 全部收藏夹
 * @param selectedFolderIds 视频当前已收藏到的收藏夹
 * @param onDismiss 关闭回调
 * @param onUpdate 选中集合变化回调
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun FavoriteFolderDialog(
    folders: List<FavoriteFolderMetadata>,
    selectedFolderIds: Set<Long>,
    onDismiss: () -> Unit,
    onUpdate: (List<Long>) -> Unit,
) {
    val selectedIds = remember { mutableStateListOf<Long>() }
    val firstChipFocusRequester = remember { FocusRequester() }
    val initialFocus = remember { InitialFocusRequest(firstChipFocusRequester) }

    LaunchedEffect(selectedFolderIds) {
        selectedIds.clear()
        selectedIds.addAll(selectedFolderIds)
    }

    fun toggle(folderId: Long) {
        if (!selectedIds.remove(folderId)) {
            selectedIds.add(folderId)
        }
        onUpdate(selectedIds.toList())
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier =
                Modifier
                    // 打开时把焦点放到第一个收藏夹，且只请求这一次
                    .onGloballyPositioned(initialFocus)
                    .width(500.dp)
                    .clip(MaterialTheme.shapes.large)
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(20.dp),
        ) {
            Column {
                Text(
                    text = "选择收藏夹",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(bottom = 16.dp),
                )

                FlowRow(
                    modifier =
                        Modifier
                            .heightIn(max = 300.dp)
                            .verticalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    folders.forEachIndexed { index, folder ->
                        val selected = selectedIds.contains(folder.id)
                        val chipModifier =
                            if (index == 0) {
                                Modifier.focusRequester(firstChipFocusRequester)
                            } else {
                                Modifier
                            }
                        FilterChip(
                            selected = selected,
                            onClick = { toggle(folder.id) },
                            modifier = chipModifier.touchClickable(onClick = { toggle(folder.id) }),
                        ) {
                            Text(
                                text = folder.title,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }
        }
    }
}
