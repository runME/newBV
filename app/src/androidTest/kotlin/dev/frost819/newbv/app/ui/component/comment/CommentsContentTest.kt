package dev.frost819.newbv.app.ui.component.comment

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.ui.component.dialog.InitialFocusRequest
import dev.frost819.newbv.app.viewmodel.comment.CommentListState
import dev.frost819.newbv.app.viewmodel.comment.CommentSort
import dev.frost819.newbv.app.viewmodel.comment.CommentUiState
import dev.frost819.newbv.biliapi.entity.comment.Comment
import dev.frost819.newbv.core.theme.BVTheme
import dev.frost819.newbv.core.theme.ThemeMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [CommentsContent] 的插桩测试。
 *
 * 验证楼中楼默认收起、开启预览后展示预览，以及长评论展开后能在列表里逐段读完
 * 而不是直接跳到卡片底部（#365 回归）。
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class CommentsContentTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val firstPreviewText = "预览回复一"

    private val longMessage = (1..14).joinToString("\n") { "第 $it 段：这是一段比较长的评论内容，用来模拟展开后超出屏幕的长评论。" }

    private fun comment(
        rpid: Long,
        message: String,
        likeCount: Long,
        replyCount: Int = 0,
    ): Comment =
        Comment(
            rpid = rpid,
            oid = 1L,
            type = 1,
            mid = 100L,
            rootRpid = 0L,
            parentRpid = 0L,
            userName = "用户$rpid",
            avatar = "",
            level = 5,
            message = message,
            pictures = emptyList(),
            ctime = 0L,
            likeCount = likeCount,
            replyCount = replyCount,
            isLiked = false,
            isUp = false,
        )

    /**
     * 按播放器模式渲染评论列表：第一条评论带两条回复预览，第二条是长评论，第三条是普通评论。
     * 初始焦点与真实弹窗一致，落在内容区的第一个可聚焦元素上。
     */
    private fun setContent(showReplyPreview: Boolean) {
        val comments =
            listOf(
                comment(rpid = 1, message = "第一条评论", likeCount = 1, replyCount = 2),
                comment(rpid = 2, message = longMessage, likeCount = 2),
                comment(rpid = 3, message = "第三条评论", likeCount = 3),
            )
        val previews = listOf(comment(11, firstPreviewText, likeCount = 0), comment(12, "预览回复二", likeCount = 0))
        val state =
            CommentUiState(
                aid = 1L,
                commentLists =
                    mapOf(
                        CommentSort.Hot to
                            CommentListState(
                                comments = comments,
                                page = 1,
                                total = 3,
                                hasMore = false,
                                loaded = true,
                                replyPreviews = mapOf(1L to previews),
                            ),
                    ),
                sort = CommentSort.Hot,
            )
        composeRule.setContent {
            BVTheme(themeMode = ThemeMode.Dark, density = LocalDensity.current.density) {
                val entryFocusRequester = remember { FocusRequester() }
                val initialFocus = remember { InitialFocusRequest(entryFocusRequester) }
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .width(520.dp)
                            .focusRequester(entryFocusRequester)
                            .onGloballyPositioned(initialFocus),
                ) {
                    CommentsContent(
                        state = state,
                        mode = CommentDialogMode.Player,
                        showReplyPreview = showReplyPreview,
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
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("热门").assertIsFocused()
    }

    private fun press(key: Key) {
        composeRule.onNodeWithText("热门").performKeyInput { pressKey(key) }
        composeRule.waitForIdle()
    }

    /** 当前聚焦节点上的文字（合并语义树），用来断言焦点落在哪里。 */
    private fun focusedTexts(): List<String> =
        composeRule
            .onAllNodes(isFocused())
            .fetchSemanticsNodes()
            .flatMap { node ->
                node.config
                    .getOrNull(SemanticsProperties.Text)
                    ?.map { it.text }
                    .orEmpty()
            }

    /** 长评论展开后的正文容器：可聚焦、且包含这段文字的节点。 */
    private fun longMessageContainer(): SemanticsNodeInteraction {
        val isFocusable = SemanticsMatcher.keyIsDefined(SemanticsActions.RequestFocus)
        val containsMessage = hasAnyDescendant(hasText(longMessage))
        return composeRule.onNode(isFocusable.and(containsMessage), useUnmergedTree = true)
    }

    private fun longMessageTop(): Float =
        composeRule
            .onNodeWithText(longMessage, useUnmergedTree = true)
            .fetchSemanticsNode()
            .positionInRoot
            .y

    @Test
    fun repliesStayCollapsedByDefault() {
        setContent(showReplyPreview = false)

        composeRule.onNodeWithText(firstPreviewText).assertDoesNotExist()
        composeRule.onNodeWithText("展开 2 条回复").assertIsDisplayed()
    }

    @Test
    fun previewsAreShownWhenEnabled() {
        setContent(showReplyPreview = true)

        composeRule.onNodeWithText(firstPreviewText).assertIsDisplayed()
        composeRule.onNodeWithText("共 2 条回复").assertIsDisplayed()
    }

    @Test
    fun expandedLongComment_isReadByScrollingItsText_notBySkippingToTheBottom() {
        setContent(showReplyPreview = false)

        // 遥控器走到长评论的「展开」并按确认键
        press(Key.DirectionDown)
        assertThat(focusedTexts()).containsExactly("赞 1")
        press(Key.DirectionDown)
        assertThat(focusedTexts()).containsExactly("赞 2")
        press(Key.DirectionRight)
        assertThat(focusedTexts()).containsExactly("展开")
        press(Key.DirectionCenter)
        composeRule.waitForIdle()
        assertThat(focusedTexts()).containsExactly("收起")

        // 展开后正文成为独立的焦点停靠点，从按钮往上进入正文
        press(Key.DirectionUp)
        longMessageContainer().assertIsFocused()
        val topBefore = longMessageTop()

        press(Key.DirectionDown)

        // 按下滚动的是正文，焦点还在正文上，不会直接跳到卡片底部
        longMessageContainer().assertIsFocused()
        assertThat(longMessageTop()).isLessThan(topBefore)

        // 滚到头之后焦点才离开正文，落到这条评论底部的按钮上
        var presses = 1
        while (presses < MAX_PRESSES &&
            longMessageContainer().fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) == true
        ) {
            press(Key.DirectionDown)
            presses++
        }
        assertThat(focusedTexts()).hasSize(1)
        assertThat(focusedTexts().single()).isAnyOf("赞 2", "收起")
        assertThat(presses).isGreaterThan(1)
    }

    companion object {
        private const val MAX_PRESSES = 80
    }
}
