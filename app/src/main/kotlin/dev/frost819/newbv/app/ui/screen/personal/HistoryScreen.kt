package dev.frost819.newbv.app.ui.screen.personal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.navigation.NavController
import dev.frost819.newbv.app.ui.component.FocusSaver
import dev.frost819.newbv.app.ui.component.ListFooterTip
import dev.frost819.newbv.app.ui.component.TvLazyVerticalGrid
import dev.frost819.newbv.app.ui.component.focusSaverItem
import dev.frost819.newbv.app.ui.component.search.InPageSearchButton
import dev.frost819.newbv.app.ui.component.search.InPageSearchDialog
import dev.frost819.newbv.app.ui.component.videocard.SmallVideoCard
import dev.frost819.newbv.app.ui.component.videocard.VideoCardData
import dev.frost819.newbv.app.ui.navigation.UserSpaceRoute
import dev.frost819.newbv.app.ui.navigation.navigateFromVideoCard
import dev.frost819.newbv.app.util.formatHourMinSec
import dev.frost819.newbv.app.util.stableKey
import dev.frost819.newbv.app.viewmodel.common.CollectWatchLaterEffects
import dev.frost819.newbv.app.viewmodel.common.WatchLaterViewModel
import dev.frost819.newbv.app.viewmodel.personal.PersonalViewModel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter

/**
 * 历史记录页面。
 *
 * 4 列网格 + 无限滚动，距离底部 20 条时触发加载更多。
 * 卡片底部显示播放进度条（progress/duration）。
 * 网格第一行是页内搜索（[InPageSearchButton]）：按关键词搜云端历史记录，服务端搜，结果替换掉列表。
 *
 * @param viewModel 个人页 ViewModel。
 * @param navController 导航控制器。
 * @param focusSaver 焦点恢复器（由 MainScreen 共享传入）。
 */
@Composable
fun HistoryScreen(
    modifier: Modifier = Modifier,
    viewModel: PersonalViewModel,
    navController: NavController,
    focusSaver: FocusSaver,
) {
    val state by viewModel.uiState.collectAsState()
    val gridState = rememberLazyGridState()
    val watchLaterViewModel: WatchLaterViewModel = hiltViewModel()
    var showSearch by rememberSaveable { mutableStateOf(false) }

    CollectWatchLaterEffects(watchLaterViewModel)

    // 回到页面（看完视频返回、切回该 Tab）时增量同步：只补新记录、更新进度，不清空列表，
    // 焦点与滚动位置不受影响。页内搜索生效时 ViewModel 那边不会真的同步
    LifecycleResumeEffect(Unit) {
        viewModel.syncHistory()
        onPauseOrDispose {
            // 无需在暂停时处理
        }
    }

    // 空列表的提示放在网格里，不像原来那样整页只剩一句话：搜索按钮得一直是同一个节点。
    // 聚焦的节点一被移除，整棵焦点树都会被清空——搜不到东西、再取消搜索时列表整批换掉，遥控器就没处去了
    val showEmptyTip = state.historyItems.isEmpty() && !state.historyLoading && !state.historyError

    LaunchedEffect(gridState) {
        snapshotFlow {
            gridState.layoutInfo.visibleItemsInfo
                .lastOrNull()
                ?.index
        }.distinctUntilChanged()
            .filter { index ->
                index != null && index >= state.historyItems.size - 20
            }.collect {
                viewModel.loadHistory()
            }
    }

    TvLazyVerticalGrid(
        modifier = modifier,
        state = gridState,
        columns = GridCells.Fixed(4),
        contentPadding = PaddingValues(24.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }, key = "history_search") {
            // 外面套一层 Row：整行的 item 会把按钮拉满一行，套住后它只占内容那么宽
            Row {
                InPageSearchButton(
                    keyword = state.historyKeyword,
                    onClick = { showSearch = true },
                    modifier = Modifier.focusSaverItem(focusSaver, "history_search"),
                )
            }
        }

        if (showEmptyTip) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "history_empty") {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(320.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    androidx.tv.material3.Text(
                        text =
                            if (state.historyKeyword.isEmpty()) {
                                "没有观看记录"
                            } else {
                                "没有匹配「${state.historyKeyword}」的记录"
                            },
                        color = androidx.tv.material3.MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }

        itemsIndexed(
            items = state.historyItems,
            // 稳定 key：增量同步在头部插入记录时，网格按 key 锚定视口，已有卡片节点不被重建
            key = { _, item -> item.stableKey },
        ) { index, item ->
            val cardData =
                remember(item) {
                    val durationMs = item.duration * 1000L
                    val progressRatio =
                        if (item.progress == -1) {
                            1f
                        } else if (item.duration > 0) {
                            item.progress.toFloat() / item.duration.toFloat()
                        } else {
                            null
                        }
                    val timeString =
                        if (item.progress == -1) {
                            "已看完 / ${durationMs.formatHourMinSec()}"
                        } else if (item.progress > 0 && item.duration > 0) {
                            "${(item.progress * 1000L).formatHourMinSec()} / ${durationMs.formatHourMinSec()}"
                        } else {
                            durationMs.formatHourMinSec()
                        }
                    VideoCardData(
                        avid = item.oid,
                        bvid = item.bvid,
                        cid = item.cid,
                        epid = item.epid,
                        title = item.title,
                        cover = item.cover,
                        playString = "",
                        danmakuString = "",
                        timeString = timeString,
                        upName = item.author,
                        upMid = item.mid,
                        progress = progressRatio,
                    )
                }
            SmallVideoCard(
                modifier =
                    Modifier.focusSaverItem(
                        focusSaver,
                        "history_${item.stableKey}",
                        slotKey = "history_slot_$index",
                    ),
                data = cardData,
                onClick = {
                    navController.navigateFromVideoCard(cardData)
                },
                onGoToDetailPage = {
                    navController.navigateFromVideoCard(cardData, forceDetail = true)
                },
                onGoToUpPage =
                    item.mid?.let { mid ->
                        { navController.navigate(UserSpaceRoute(mid = mid, name = item.author)) }
                    },
                onAddWatchLater = { watchLaterViewModel.addToView(aid = item.oid) },
            )
        }

        item(span = { GridItemSpan(maxLineSpan) }) {
            ListFooterTip(
                isLoading = state.historyLoading,
                isError = state.historyError,
                hasMore = state.historyHasMore,
                itemsIsEmpty = state.historyItems.isEmpty(),
                onRetry = { viewModel.loadHistory() },
            )
        }
    }

    if (showSearch) {
        InPageSearchDialog(
            title = "搜索历史记录",
            appliedKeyword = state.historyKeyword,
            // 空白的词等于取消搜索，ViewModel 那边分好了
            onApply = { keyword ->
                showSearch = false
                viewModel.searchHistory(keyword)
            },
            onDismiss = { showSearch = false },
        )
    }
}
