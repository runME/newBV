package dev.frost819.newbv.app.ui.component.comment

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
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
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.biliapi.entity.comment.Comment
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.tv.material3.MaterialTheme as TvMaterialTheme

/**
 * 展开后的长评论正文的插桩测试。
 *
 * 长评论展开后比弹窗还高，正文需要成为独立的焦点停靠点：上下键先在正文内滚动，
 * 滚到头才把焦点交给相邻元素；全文放得下时不额外占用一次方向键（#365 回归）。
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class CommentCardScrollTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val topButtonText = "上一条"

    private val likeButtonText = "赞 0"

    private val longMessage = "这是一条很长的评论内容，".repeat(80)

    private fun fakeComment(message: String): Comment =
        Comment(
            rpid = 1L,
            oid = 1L,
            type = 1,
            mid = 100L,
            rootRpid = 0L,
            parentRpid = 0L,
            userName = "测试用户",
            avatar = "",
            level = 5,
            message = message,
            pictures = emptyList(),
            ctime = 0L,
            likeCount = 0L,
            replyCount = 0,
            isLiked = false,
            isUp = false,
        )

    /** 卡片上下各放一个按钮作参照，初始焦点在上面的按钮上。 */
    private fun setContent(message: String) {
        composeRule.setContent {
            val topFocusRequester = remember { FocusRequester() }
            LaunchedEffect(Unit) { topFocusRequester.requestFocus() }
            TvMaterialTheme {
                Column(modifier = Modifier.fillMaxSize().width(480.dp)) {
                    Button(onClick = {}, modifier = Modifier.focusRequester(topFocusRequester)) {
                        Text(text = topButtonText)
                    }
                    CommentCard(
                        comment = fakeComment(message),
                        compact = false,
                        isLiking = false,
                        showReplyButton = false,
                        isExpanded = false,
                        isLoadingReplies = false,
                        isTextExpanded = true,
                        onToggleTextExpand = {},
                        onToggleReplies = {},
                        onToggleLike = {},
                        onImageClick = { _, _ -> },
                    )
                    Button(onClick = {}) {
                        Text(text = "下一条")
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(topButtonText).assertIsFocused()
    }

    /** 展开的正文容器：可聚焦、且包含这段文字的节点。 */
    private fun textContainer(message: String): SemanticsNodeInteraction {
        val isFocusable = SemanticsMatcher.keyIsDefined(SemanticsActions.RequestFocus)
        val containsMessage = hasAnyDescendant(hasText(message))
        return composeRule.onNode(isFocusable.and(containsMessage), useUnmergedTree = true)
    }

    /**
     * 正文文字顶部相对根布局的位置。文字在限高的容器里向上滚动时，这个值变小。
     * 容器本身不动，所以要量容器里的文字节点。
     */
    private fun textTop(message: String): Float =
        composeRule
            .onNodeWithText(message, useUnmergedTree = true)
            .fetchSemanticsNode()
            .positionInRoot
            .y

    private fun pressDown(times: Int = 1) {
        repeat(times) {
            composeRule.onNodeWithText(topButtonText).performKeyInput { pressKey(Key.DirectionDown) }
            composeRule.waitForIdle()
        }
    }

    private fun pressUp(times: Int = 1) {
        repeat(times) {
            composeRule.onNodeWithText(topButtonText).performKeyInput { pressKey(Key.DirectionUp) }
            composeRule.waitForIdle()
        }
    }

    /** 从正文里一路按下，直到焦点落到「赞」上，返回按下的次数。 */
    private fun pressDownUntilLikeButtonFocused(message: String): Int {
        var presses = 0
        while (presses < MAX_PRESSES &&
            composeRule.onAllNodes(hasText(likeButtonText) and isFocused()).fetchSemanticsNodes().isEmpty()
        ) {
            pressDown()
            presses++
        }
        composeRule.onNodeWithText(likeButtonText).assertIsFocused()
        return presses
    }

    @Test
    fun longExpandedComment_isAFocusStopBeforeTheLikeButton() {
        setContent(longMessage)

        pressDown()

        textContainer(longMessage).assertIsFocused()
    }

    @Test
    fun dpadDown_scrollsInsideTheText_beforeMovingFocusToTheLikeButton() {
        setContent(longMessage)
        pressDown()
        val topBefore = textTop(longMessage)

        pressDown()

        // 第二次按下滚动的是正文，焦点仍在正文上
        textContainer(longMessage).assertIsFocused()
        assertThat(textTop(longMessage)).isLessThan(topBefore)

        // 滚到头之后焦点才交给「赞」
        val presses = pressDownUntilLikeButtonFocused(longMessage)
        assertThat(presses).isGreaterThan(1)
    }

    @Test
    fun dpadUp_fromLikeButton_returnsToTheText_andScrollsBackUp() {
        setContent(longMessage)
        pressDown()
        pressDownUntilLikeButtonFocused(longMessage)
        val topAtEnd = textTop(longMessage)

        pressUp()

        textContainer(longMessage).assertIsFocused()
        assertThat(textTop(longMessage)).isEqualTo(topAtEnd)

        pressUp()

        textContainer(longMessage).assertIsFocused()
        assertThat(textTop(longMessage)).isGreaterThan(topAtEnd)
    }

    @Test
    fun shortExpandedComment_isNotAFocusStop() {
        setContent("这是一条评论内容")

        pressDown()

        composeRule.onNodeWithText(likeButtonText).assertIsFocused()
    }

    companion object {
        private const val MAX_PRESSES = 80
    }
}
