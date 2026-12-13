package dev.frost819.newbv.app.ui.component.comment

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import dev.frost819.newbv.app.entity.player.shortcut.PlayerCustomShortcutAction
import dev.frost819.newbv.app.ui.component.BiliImage
import dev.frost819.newbv.app.ui.component.ListFooterTip
import dev.frost819.newbv.app.ui.component.player.playerCustomShortcutKeyInterceptor
import dev.frost819.newbv.app.util.ToastUtils
import dev.frost819.newbv.app.util.formatCommentTime
import dev.frost819.newbv.app.viewmodel.comment.CommentListState
import dev.frost819.newbv.app.viewmodel.comment.CommentSort
import dev.frost819.newbv.app.viewmodel.comment.CommentUiEffect
import dev.frost819.newbv.app.viewmodel.comment.CommentUiState
import dev.frost819.newbv.app.viewmodel.comment.CommentViewModel
import dev.frost819.newbv.app.viewmodel.comment.ReplyListState
import dev.frost819.newbv.biliapi.entity.comment.Comment
import dev.frost819.newbv.core.focus.isDpadDown
import dev.frost819.newbv.core.focus.isDpadLeft
import dev.frost819.newbv.core.focus.isDpadRight
import dev.frost819.newbv.core.focus.isDpadUp
import dev.frost819.newbv.core.focus.isKeyDown
import dev.frost819.newbv.core.focus.touchClickable
import dev.frost819.newbv.core.theme.BVTheme
import dev.frost819.newbv.data.datastore.Prefs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** 楼中楼回复相对根评论的左侧缩进。 */
private val REPLY_INDENT = 40.dp

/**
 * 展开后的评论正文限高，约为电视屏高的一半。
 *
 * 长评论展开后卡片可能比弹窗还高，限高后正文可以在卡片内滚动，上下还能留出相邻评论作参照。
 */
private val EXPANDED_TEXT_MAX_HEIGHT = 260.dp

/** 聚焦展开的正文时，每按一次上下键滚动的距离，相对正文可视高度的比例（留一点重叠）。 */
private const val TEXT_SCROLL_PAGE_FRACTION = 0.8f

/** 评论弹窗展示模式。 */
enum class CommentDialogMode {
    /** 详情页展示，使用更宽的弹窗。 */
    Detail,

    /** 播放器展示，使用右侧窄弹窗。 */
    Player,
}

/**
 * 评论弹窗 LazyColumn 的扁平化行模型。
 *
 * 主评论、楼中楼回复与各自分页 footer 使用稳定 key，便于分页追加时维持焦点与滚动位置。
 */
internal sealed interface CommentRow {
    /** 稳定且全局唯一的 LazyColumn key。 */
    val key: String

    /** 主评论行。 */
    data class MainComment(
        val comment: Comment,
    ) : CommentRow {
        override val key: String get() = "comment:${comment.rpid}"
    }

    /** 楼中楼回复行（收起态预览与展开后的分页回复共用同一套渲染）。 */
    data class Reply(
        val rootRpid: Long,
        val comment: Comment,
    ) : CommentRow {
        override val key: String get() = "reply:$rootRpid:${comment.rpid}"
    }

    /** 某个根评论的楼中楼分页 footer。 */
    data class ReplyFooter(
        val rootRpid: Long,
    ) : CommentRow {
        override val key: String get() = "reply-footer:$rootRpid"
    }

    /** 主评论分页 footer。 */
    data object MainFooter : CommentRow {
        override val key: String get() = "comment-footer"
    }
}

/**
 * 将当前排序的评论分页状态扁平化为 LazyColumn 行。
 *
 * 楼中楼收起时展示接口自带的预览（条数已由数据层限制）；展开后替换为真实分页回复
 * 与 footer，footer 内的「更多」按钮每次触发一页加载（不随滚动自动加载）。
 *
 * 楼中楼默认收起，只保留「展开 N 条回复」按钮；开启「楼中楼预览」后，收起态会直接展示接口
 * 自带的预览（条数已由数据层限制）。
 *
 * @param commentList 当前排序的评论分页状态
 * @param showReplyPreview 收起态是否展示楼中楼预览（对应设置「楼中楼预览」）
 */
internal fun buildCommentRows(
    commentList: CommentListState,
    showReplyPreview: Boolean,
): List<CommentRow> =
    buildList {
        commentList.comments.forEach { root ->
            add(CommentRow.MainComment(root))
            val replyList = commentList.replyList(root.rpid)
            if (replyList?.expanded == true) {
                replyList.replies.forEach { reply ->
                    add(CommentRow.Reply(rootRpid = root.rpid, comment = reply))
                }
                val showFooter =
                    replyList.initialLoading ||
                        replyList.initialError ||
                        replyList.loadingMore ||
                        replyList.loadMoreError ||
                        replyList.hasMore
                if (showFooter) add(CommentRow.ReplyFooter(root.rpid))
            } else if (root.replyCount > 0 && showReplyPreview) {
                // 收起态直接展示接口预览，避免为预览额外请求第一页
                commentList.replyPreview(root.rpid).forEach { preview ->
                    add(CommentRow.Reply(rootRpid = root.rpid, comment = preview))
                }
            }
        }
        add(CommentRow.MainFooter)
    }

/**
 * 视频评论弹窗。
 *
 * 详情页和播放器共用该组件，不创建独立评论路由。主评论热门/最新各自缓存，楼中楼
 * 默认收起（可在设置「界面 → 楼中楼预览」开启收起态预览）；展开时加载第一页，后续分页由
 * footer 的「更多」按钮手动触发，不随滚动自动加载。
 *
 * @param aid 视频 AV 号
 * @param mode 弹窗展示模式
 * @param viewModel 评论状态 ViewModel
 * @param onDismiss 关闭回调
 * @param onShortcutAction 弹窗内自定义快捷键动作回调，返回 true 表示已处理；
 *   为 null 时（如详情页）不拦截任何按键。Dialog 是独立窗口，按键不会回到播放器根节点，
 *   需要由弹窗自行识别才能实现「同一个键再次按下关闭」。
 */
@Composable
fun CommentsDialog(
    aid: Long,
    mode: CommentDialogMode,
    viewModel: CommentViewModel,
    onDismiss: () -> Unit,
    onShortcutAction: ((PlayerCustomShortcutAction) -> Boolean)? = null,
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    var imageViewerPictures by remember { mutableStateOf<List<String>?>(null) }
    var imageViewerIndex by remember { mutableIntStateOf(0) }

    LaunchedEffect(aid) {
        viewModel.load(aid)
    }

    LaunchedEffect(Unit) {
        viewModel.uiEffect.collect { effect ->
            when (effect) {
                is CommentUiEffect.ShowToast -> ToastUtils.show(context, effect.message)
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BackHandler(onBack = onDismiss)

        val focusRequester = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            delay(50)
            runCatching { focusRequester.requestFocus() }
        }

        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.62f))
                    .then(
                        if (onShortcutAction != null) {
                            Modifier.playerCustomShortcutKeyInterceptor(onShortcutAction)
                        } else {
                            Modifier
                        },
                    ),
        ) {
            Surface(
                modifier =
                    Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .width(if (mode == CommentDialogMode.Player) 520.dp else 680.dp)
                        .focusRequester(focusRequester),
                shape = RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp),
                colors =
                    SurfaceDefaults.colors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ),
            ) {
                CommentsContent(
                    state = state,
                    mode = mode,
                    showReplyPreview = Prefs.showCommentReplyPreview,
                    onRefresh = viewModel::refresh,
                    onSortChange = viewModel::changeSort,
                    onLoadMoreComments = viewModel::loadMoreComments,
                    onToggleReplies = viewModel::toggleReplies,
                    onRetryReplies = viewModel::retryReplies,
                    onLoadMoreReplies = viewModel::loadMoreReplies,
                    onToggleLike = viewModel::toggleLike,
                    onImageClick = { pictures, index ->
                        imageViewerPictures = pictures
                        imageViewerIndex = index
                    },
                )
            }

            imageViewerPictures?.let { pictures ->
                CommentImageOverlay(
                    pictures = pictures,
                    currentIndex = imageViewerIndex,
                    onDismiss = { imageViewerPictures = null },
                    onIndexChange = { imageViewerIndex = it },
                )
            }
        }
    }
}

/**
 * 评论弹窗的内容区：标题、排序按钮和评论列表。
 *
 * @param state 评论 UI 状态
 * @param mode 弹窗展示模式，决定列表宽度与卡片是否紧凑
 * @param showReplyPreview 楼中楼收起时是否展示接口预览
 * @param onRefresh 刷新评论
 * @param onSortChange 切换排序
 * @param onLoadMoreComments 加载下一页主评论
 * @param onToggleReplies 展开/收起某个根评论的楼中楼
 * @param onRetryReplies 重试加载失败的楼中楼
 * @param onLoadMoreReplies 加载楼中楼的下一页
 * @param onToggleLike 点赞/取消点赞
 * @param onImageClick 查看评论图片
 */
@Composable
internal fun CommentsContent(
    state: CommentUiState,
    mode: CommentDialogMode,
    showReplyPreview: Boolean,
    onRefresh: () -> Unit,
    onSortChange: (CommentSort) -> Unit,
    onLoadMoreComments: () -> Unit,
    onToggleReplies: (Long) -> Unit,
    onRetryReplies: (Long) -> Unit,
    onLoadMoreReplies: (Long) -> Unit,
    onToggleLike: (Long) -> Unit,
    onImageClick: (List<String>, Int) -> Unit,
) {
    // 热门与最新各自维护滚动状态：共用一个 LazyListState 时，Compose 会按首个可见 item 的
    // key 在新列表中重新定位，导致切换排序后上一条排序的评论被锚定在顶部
    val hotListState = rememberLazyListState()
    val latestListState = rememberLazyListState()
    val listState = if (state.sort == CommentSort.Hot) hotListState else latestListState
    val rows =
        remember(state.commentList, showReplyPreview) {
            buildCommentRows(state.commentList, showReplyPreview)
        }

    // 评论文本展开状态：纯 UI 态，按 rpid 记录，切换排序/分页重排时保持
    val expandedCommentIds = remember { mutableStateMapOf<Long, Boolean>() }

    /** 切换单条评论正文的展开/收起状态。 */
    fun toggleCommentText(rpid: Long) {
        expandedCommentIds[rpid] = expandedCommentIds[rpid] != true
    }

    // 主评论滚动接近末尾时自动加载下一页
    LaunchedEffect(listState, state.hasMore, state.loadingMore, state.loadMoreError, rows.size) {
        snapshotFlow {
            listState.layoutInfo.visibleItemsInfo
                .lastOrNull()
                ?.index ?: 0
        }.distinctUntilChanged()
            .collectLatest { lastVisibleIndex ->
                if (state.hasMore &&
                    !state.loadingMore &&
                    !state.loadMoreError &&
                    lastVisibleIndex >= rows.size - 3
                ) {
                    onLoadMoreComments()
                }
            }
    }

    // 楼中楼分页不随滚动自动加载：由 footer 的「更多」按钮手动触发，避免展开后
    // 一次性拉取全部回复（也便于用户按需控制请求）

    Column(modifier = Modifier.fillMaxSize().padding(20.dp)) {
        Text(
            text = "评论${state.total.takeIf { it > 0 }?.let { " ($it)" } ?: ""}",
            style = MaterialTheme.typography.headlineSmall,
        )

        Row(
            modifier = Modifier.padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SortButton(CommentSort.Hot, state.sort, onSortChange)
            SortButton(CommentSort.Latest, state.sort, onSortChange)
        }

        when {
            state.loading -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("评论加载中…")
                }
            }
            state.error && state.comments.isEmpty() -> {
                val retryFocusRequester = remember { FocusRequester() }
                LaunchedEffect(Unit) {
                    runCatching { retryFocusRequester.requestFocus() }
                }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("评论加载失败")
                        Spacer(Modifier.height(12.dp))
                        DialogActionButton(
                            text = "重试",
                            icon = Icons.Outlined.Refresh,
                            onClick = onRefresh,
                            focusRequester = retryFocusRequester,
                        )
                    }
                }
            }
            state.comments.isEmpty() -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("暂无评论")
                }
            }
            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(rows, key = { it.key }) { row ->
                        when (row) {
                            is CommentRow.MainComment -> {
                                val comment = row.comment
                                val rpid = comment.rpid
                                val replyList = state.commentList.replyList(rpid)
                                CommentCard(
                                    comment = comment,
                                    compact = mode == CommentDialogMode.Player,
                                    isLiking = rpid in state.likingIds,
                                    showReplyButton = comment.replyCount > 0,
                                    isExpanded = replyList?.expanded == true,
                                    isLoadingReplies = replyList?.initialLoading == true,
                                    previewReplyCount =
                                        if (showReplyPreview) {
                                            state.commentList.replyPreview(rpid).size
                                        } else {
                                            0
                                        },
                                    isTextExpanded = expandedCommentIds[rpid] == true,
                                    onToggleTextExpand = { toggleCommentText(rpid) },
                                    onToggleReplies = { onToggleReplies(rpid) },
                                    onToggleLike = { onToggleLike(rpid) },
                                    onImageClick = onImageClick,
                                )
                            }
                            is CommentRow.Reply -> {
                                val comment = row.comment
                                val rpid = comment.rpid
                                ReplyCommentCard(
                                    comment = comment,
                                    isLiking = rpid in state.likingIds,
                                    isTextExpanded = expandedCommentIds[rpid] == true,
                                    onToggleTextExpand = { toggleCommentText(rpid) },
                                    onToggleLike = { onToggleLike(rpid) },
                                    onImageClick = onImageClick,
                                )
                            }
                            is CommentRow.ReplyFooter -> {
                                state.commentList.replyList(row.rootRpid)?.let { replyList ->
                                    ReplyFooterRow(
                                        replyList = replyList,
                                        onRetry = { onRetryReplies(row.rootRpid) },
                                        onLoadMore = { onLoadMoreReplies(row.rootRpid) },
                                    )
                                }
                            }
                            CommentRow.MainFooter -> {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    ListFooterTip(
                                        isLoading = state.loadingMore,
                                        isError = state.loadMoreError,
                                        hasMore = state.hasMore,
                                        itemsIsEmpty = state.comments.isEmpty(),
                                        onRetry = onLoadMoreComments,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 楼中楼回复卡片（已加载回复与收起态预览共用）。
 *
 * 回复行统一紧凑样式、带左缩进，且不展示「回复」展开按钮。
 */
@Composable
private fun ReplyCommentCard(
    comment: Comment,
    isLiking: Boolean,
    isTextExpanded: Boolean,
    onToggleTextExpand: () -> Unit,
    onToggleLike: () -> Unit,
    onImageClick: (List<String>, Int) -> Unit,
) {
    CommentCard(
        comment = comment,
        compact = true,
        isLiking = isLiking,
        showReplyButton = false,
        isExpanded = false,
        isLoadingReplies = false,
        isTextExpanded = isTextExpanded,
        onToggleTextExpand = onToggleTextExpand,
        onToggleReplies = {},
        onToggleLike = onToggleLike,
        onImageClick = onImageClick,
        indent = REPLY_INDENT,
    )
}

/**
 * 单条评论卡片。
 *
 * 主评论与楼中楼回复共用；[showReplyButton] 为 false 时（回复行）不展示回复展开按钮。
 * 评论文本超出最大行数时可展开全文，仅在实际溢出时展示"展开/收起"按钮。
 *
 * @param previewReplyCount 收起态已经展示的楼中楼预览条数；大于 0 时回复按钮文案
 *   变为「共 N 条回复」，提示点击后进入完整分页列表；为 0 时文案是「展开 N 条回复」
 */
@Composable
internal fun CommentCard(
    comment: Comment,
    compact: Boolean,
    isLiking: Boolean,
    showReplyButton: Boolean,
    isExpanded: Boolean,
    isLoadingReplies: Boolean,
    isTextExpanded: Boolean,
    onToggleTextExpand: () -> Unit,
    onToggleReplies: () -> Unit,
    onToggleLike: () -> Unit,
    onImageClick: (List<String>, Int) -> Unit,
    indent: Dp = 0.dp,
    previewReplyCount: Int = 0,
) {
    // 记录文本在折叠状态下是否溢出；溢出过一次后按钮常驻，避免展开后回落到 false 导致按钮消失
    var isTextOverflowing by remember(comment.rpid) { mutableStateOf(false) }
    // 展开后的限高与滚动由 CommentMessage 处理，这里只决定折叠时显示几行
    val collapsedMaxLines = if (compact) 4 else 8
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = indent)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(12.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BiliImage(
                url = comment.avatar,
                contentDescription = "${comment.userName}头像",
                modifier = Modifier.size(if (compact) 32.dp else 40.dp).clip(MaterialTheme.shapes.small),
                contentScale = ContentScale.Crop,
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        modifier = Modifier.weight(1f),
                        text =
                            buildString {
                                append(comment.userName)
                                if (comment.level > 0) append("  Lv.${comment.level}")
                                if (comment.isUp) append("  UP主")
                            },
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                    )
                    val timeText = remember(comment.ctime) { comment.ctime.formatCommentTime() }
                    if (timeText.isNotEmpty()) {
                        Text(
                            text = timeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                CommentMessage(
                    text = comment.message,
                    isTextExpanded = isTextExpanded,
                    collapsedMaxLines = collapsedMaxLines,
                    onTextOverflow = { isTextOverflowing = true },
                    modifier = Modifier.padding(top = 4.dp).animateContentSize(),
                )
                if (comment.pictures.isNotEmpty()) {
                    Row(
                        modifier = Modifier.padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        comment.pictures.forEachIndexed { index, url ->
                            val picFocusRequester = remember { FocusRequester() }
                            Surface(
                                modifier =
                                    Modifier
                                        .size(if (compact) 60.dp else 80.dp)
                                        .focusRequester(picFocusRequester)
                                        .touchClickable(onClick = { onImageClick(comment.pictures, index) }),
                                onClick = { onImageClick(comment.pictures, index) },
                                shape = ClickableSurfaceDefaults.shape(shape = MaterialTheme.shapes.small),
                                border =
                                    ClickableSurfaceDefaults.border(
                                        focusedBorder =
                                            Border(
                                                border =
                                                    androidx.compose.foundation.BorderStroke(
                                                        2.dp,
                                                        MaterialTheme.colorScheme.border,
                                                    ),
                                                shape = MaterialTheme.shapes.small,
                                            ),
                                    ),
                            ) {
                                BiliImage(
                                    url = url,
                                    contentDescription = "评论图片 ${index + 1}",
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop,
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DialogActionButton(
                        text = "赞 ${comment.likeCount}",
                        icon = if (comment.isLiked) Icons.Rounded.ThumbUp else Icons.Outlined.ThumbUp,
                        onClick = onToggleLike,
                        enabled = !isLiking,
                    )
                    if (showReplyButton) {
                        val replyActionText =
                            when {
                                isLoadingReplies -> "加载中"
                                isExpanded -> "收起"
                                // 收起态已有接口预览时，点击按钮进入完整分页列表
                                previewReplyCount > 0 -> "共 ${comment.replyCount} 条回复"
                                else -> "展开 ${comment.replyCount} 条回复"
                            }
                        DialogActionButton(
                            text = replyActionText,
                            icon = if (isExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            onClick = onToggleReplies,
                            enabled = !isLoadingReplies,
                        )
                    }
                    if (isTextOverflowing) {
                        DialogActionButton(
                            text = if (isTextExpanded) "收起" else "展开",
                            icon = if (isTextExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            onClick = onToggleTextExpand,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 评论正文。
 *
 * 折叠时限行显示；展开后若全文仍然放不下（超过 [EXPANDED_TEXT_MAX_HEIGHT]），正文限高并成为独立的
 * 焦点停靠点：聚焦后上下键先在正文内滚动，滚到头再把焦点交给上/下一个元素。否则长评论展开后卡片
 * 比弹窗还高，焦点会从上一条评论直接落到这条评论底部的按钮上，中间的内容看不到（#365）。
 * 全文放得下时正文不可聚焦，不额外占用一次方向键。
 *
 * @param text 评论内容
 * @param isTextExpanded 是否展开全文
 * @param collapsedMaxLines 折叠时的最大行数
 * @param onTextOverflow 折叠状态下文本被截断时回调，用于显示「展开」按钮
 * @param modifier 修饰符
 */
@Composable
private fun CommentMessage(
    text: String,
    isTextExpanded: Boolean,
    collapsedMaxLines: Int,
    onTextOverflow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!isTextExpanded) {
        Text(
            text = text,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = collapsedMaxLines,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { result -> if (result.hasVisualOverflow) onTextOverflow() },
            modifier = modifier,
        )
        return
    }

    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    var focused by remember { mutableStateOf(false) }
    // 首次布局后才知道全文是否放得下
    val scrollable = scrollState.maxValue > 0
    // focusable 必须包在 verticalScroll 外面：焦点节点的范围要是限高后的可视区域。
    // 放在里面的话节点范围是整篇全文，方向搜索时它和下方按钮在纵向上重叠，会被判定为「不在上方」
    // 而被直接略过（焦点从下面的按钮往上走时进不到正文）。
    Box(
        modifier =
            modifier
                .heightIn(max = EXPANDED_TEXT_MAX_HEIGHT)
                .clip(MaterialTheme.shapes.small)
                .background(
                    if (focused) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)
                    } else {
                        Color.Transparent
                    },
                ).onPreviewKeyEvent { event ->
                    // 只处理 KeyDown：把焦点移进来的那一次按键（KeyDown 派发给上一个焦点）不会重复触发滚动
                    if (!event.isKeyDown()) return@onPreviewKeyEvent false
                    val page = scrollState.viewportSize * TEXT_SCROLL_PAGE_FRACTION
                    val distance =
                        when {
                            event.isDpadDown() -> page
                            event.isDpadUp() -> -page
                            else -> return@onPreviewKeyEvent false
                        }
                    // 滚动方向上还有内容才消费按键；到头后交给列表移动焦点
                    val canScroll =
                        if (distance > 0) {
                            scrollState.value < scrollState.maxValue
                        } else {
                            scrollState.value > 0
                        }
                    if (!canScroll) return@onPreviewKeyEvent false
                    scope.launch {
                        if (event.nativeKeyEvent.repeatCount == 0) {
                            scrollState.animateScrollBy(distance)
                        } else {
                            // 按住不放时系统连发 KeyDown，逐行推进
                            scrollState.scrollBy(distance / 8f)
                        }
                    }
                    true
                }.onFocusChanged { focused = it.isFocused }
                .focusable(enabled = scrollable),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState),
        ) {
            Text(text = text, color = MaterialTheme.colorScheme.onSurface)
        }
        // 下方还有没读到的内容时给出提示，读到底后消失
        if (scrollState.value < scrollState.maxValue) {
            Icon(
                imageVector = Icons.Outlined.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .align(Alignment.BottomEnd)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 4.dp),
            )
        }
    }
}

/**
 * 楼中楼分页 footer。
 *
 * 第一页由展开自动加载，后续页仅在用户点击「更多」时加载一页，
 * 加载中/失败分别展示状态与重试入口。
 */
@Composable
internal fun ReplyFooterRow(
    replyList: ReplyListState,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = REPLY_INDENT + 8.dp, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            replyList.initialError -> {
                Text(
                    text = "回复加载失败",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.labelMedium,
                )
                DialogActionButton(text = "重试", icon = Icons.Outlined.Refresh, onClick = onRetry)
            }
            replyList.loadMoreError -> {
                Text(
                    text = "加载失败",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.labelMedium,
                )
                DialogActionButton(text = "重试", icon = Icons.Outlined.Refresh, onClick = onLoadMore)
            }
            replyList.initialLoading || replyList.loadingMore -> {
                Text(text = "回复加载中…", style = MaterialTheme.typography.labelMedium)
            }
            else -> {
                DialogActionButton(text = "更多回复", icon = Icons.Outlined.ExpandMore, onClick = onLoadMore)
            }
        }
    }
}

@Composable
private fun SortButton(
    sort: CommentSort,
    selected: CommentSort,
    onClick: (CommentSort) -> Unit,
) {
    Surface(
        modifier = Modifier.touchClickable(onClick = { onClick(sort) }),
        onClick = { onClick(sort) },
        shape = ClickableSurfaceDefaults.shape(shape = MaterialTheme.shapes.small),
        colors =
            ClickableSurfaceDefaults.colors(
                containerColor =
                    if (sort ==
                        selected
                    ) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                contentColor =
                    if (sort ==
                        selected
                    ) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
            ),
        border =
            ClickableSurfaceDefaults.border(
                focusedBorder =
                    Border(
                        border = androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.border),
                        shape = MaterialTheme.shapes.small,
                    ),
            ),
    ) {
        Text(sort.displayName, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
    }
}

@Composable
private fun DialogActionButton(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    enabled: Boolean = true,
    focusRequester: FocusRequester? = null,
) {
    Surface(
        modifier =
            Modifier
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                .touchClickable(onClick = onClick),
        onClick = onClick,
        enabled = enabled,
        shape = ClickableSurfaceDefaults.shape(shape = MaterialTheme.shapes.small),
        colors =
            ClickableSurfaceDefaults.colors(
                containerColor = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(imageVector = icon, contentDescription = text, modifier = Modifier.size(18.dp))
            Text(text, style = MaterialTheme.typography.labelMedium)
        }
    }
}

/**
 * 图片查看覆盖层。
 *
 * 使用独立 Dialog 创建独立焦点窗口，D-Pad 左右翻页，上下键被消费以避免焦点逃逸，
 * 关闭后回到评论列表的缩略图焦点。
 *
 * @param pictures 图片 URL 列表
 * @param currentIndex 当前显示的图片索引
 * @param onDismiss 关闭回调
 * @param onIndexChange 图片切换回调
 */
@Composable
private fun CommentImageOverlay(
    pictures: List<String>,
    currentIndex: Int,
    onDismiss: () -> Unit,
    onIndexChange: (Int) -> Unit,
) {
    val focusRequester = remember { FocusRequester() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BackHandler(onBack = onDismiss)

        LaunchedEffect(Unit) {
            runCatching { focusRequester.requestFocus() }
        }

        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.5f))
                    .focusRequester(focusRequester)
                    .focusable()
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyUp) return@onPreviewKeyEvent false
                        when {
                            event.isDpadLeft() && currentIndex > 0 -> {
                                onIndexChange(currentIndex - 1)
                                true
                            }
                            event.isDpadRight() && currentIndex < pictures.lastIndex -> {
                                onIndexChange(currentIndex + 1)
                                true
                            }
                            event.isDpadUp() || event.isDpadDown() -> true
                            else -> false
                        }
                    },
            contentAlignment = Alignment.Center,
        ) {
            BiliImage(
                url = pictures[currentIndex],
                contentDescription = "评论图片 ${currentIndex + 1}/${pictures.size}",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
            if (pictures.size > 1) {
                Text(
                    text = "${currentIndex + 1} / ${pictures.size}",
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White.copy(alpha = 0.8f),
                    modifier =
                        Modifier
                            .align(Alignment.BottomCenter)
                            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

// region Previews

private fun fakeComment(
    rpid: Long = 1L,
    userName: String = "用户名",
    message: String = "这是一条评论内容",
    likeCount: Long = 42,
    replyCount: Int = 3,
    isLiked: Boolean = false,
    isUp: Boolean = false,
    level: Int = 5,
): Comment =
    Comment(
        rpid = rpid,
        oid = 1L,
        type = 1,
        mid = 100L,
        rootRpid = 0L,
        parentRpid = 0L,
        userName = userName,
        avatar = "",
        level = level,
        message = message,
        pictures = emptyList(),
        ctime = System.currentTimeMillis() / 1000,
        likeCount = likeCount,
        replyCount = replyCount,
        isLiked = isLiked,
        isUp = isUp,
    )

@Preview(device = "id:tv_1080p", showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun CommentsContentPreview() {
    BVTheme {
        val comments =
            listOf(
                fakeComment(
                    rpid = 1,
                    userName = "测试用户A",
                    message = "这个视频做得太好了，学到了很多！",
                    likeCount = 128,
                    replyCount = 5,
                    level = 6,
                ),
                fakeComment(
                    rpid = 2,
                    userName = "UP主本人",
                    message = "感谢大家的支持！下期视频已经在做了。",
                    likeCount = 56,
                    replyCount = 12,
                    isUp = true,
                    level = 6,
                ),
                fakeComment(
                    rpid = 3,
                    userName = "路人乙",
                    message = "沙发沙发，第一次这么靠前",
                    likeCount = 3,
                    replyCount = 0,
                    level = 2,
                ),
            )
        CommentsContent(
            state =
                CommentUiState(
                    aid = 1L,
                    commentLists =
                        mapOf(
                            CommentSort.Hot to
                                dev.frost819.newbv.app.viewmodel.comment.CommentListState(
                                    comments = comments,
                                    page = 1,
                                    total = 328,
                                    hasMore = false,
                                    loaded = true,
                                ),
                        ),
                    sort = CommentSort.Hot,
                ),
            mode = CommentDialogMode.Player,
            showReplyPreview = true,
            onRefresh = {},
            onSortChange = {},
            onLoadMoreComments = {},
            onToggleReplies = {},
            onRetryReplies = {},
            onLoadMoreReplies = {},
            onToggleLike = {},
            onImageClick = { _, _ -> },
        )
    }
}

// endregion
