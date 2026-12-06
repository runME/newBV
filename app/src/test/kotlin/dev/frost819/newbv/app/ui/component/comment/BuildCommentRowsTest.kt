package dev.frost819.newbv.app.ui.component.comment

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.viewmodel.comment.CommentListState
import dev.frost819.newbv.app.viewmodel.comment.ReplyListState
import dev.frost819.newbv.biliapi.entity.comment.Comment
import org.junit.jupiter.api.Test

/**
 * [buildCommentRows] 的单元测试。
 *
 * 验证楼中楼默认收起时列表里只有根评论；开启预览后收起态展示接口预览；
 * 展开后替换为分页回复（#365）。
 */
class BuildCommentRowsTest {
    private fun comment(
        rpid: Long,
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
            message = "评论 $rpid",
            pictures = emptyList(),
            ctime = 0L,
            likeCount = 0L,
            replyCount = replyCount,
            isLiked = false,
            isUp = false,
        )

    private fun commentList(
        replyList: ReplyListState? = null,
        previews: List<Comment> = emptyList(),
    ) = CommentListState(
        comments = listOf(comment(rpid = 1L, replyCount = 3)),
        replyLists = replyList?.let { mapOf(1L to it) }.orEmpty(),
        replyPreviews = if (previews.isEmpty()) emptyMap() else mapOf(1L to previews),
    )

    private val previews = listOf(comment(11L), comment(12L), comment(13L))

    @Test
    fun `replies stay collapsed by default even when previews exist`() {
        val rows = buildCommentRows(commentList(previews = previews), showReplyPreview = false)

        assertThat(rows.map { it.key }).containsExactly("comment:1", "comment-footer").inOrder()
    }

    @Test
    fun `collapsed replies show previews when enabled`() {
        val rows = buildCommentRows(commentList(previews = previews), showReplyPreview = true)

        assertThat(rows.map { it.key })
            .containsExactly("comment:1", "reply:1:11", "reply:1:12", "reply:1:13", "comment-footer")
            .inOrder()
    }

    @Test
    fun `expanded replies replace previews regardless of the preview setting`() {
        val expanded =
            ReplyListState(rootRpid = 1L, expanded = true, replies = listOf(comment(11L), comment(12L)))
        val previewSettingValues = listOf(false, true)

        previewSettingValues.forEach { showReplyPreview ->
            val rows = buildCommentRows(commentList(expanded, previews), showReplyPreview)

            assertThat(
                rows.map { it.key },
            ).containsExactly("comment:1", "reply:1:11", "reply:1:12", "comment-footer").inOrder()
        }
    }

    @Test
    fun `expanded replies with more pages add a reply footer`() {
        val expanded = ReplyListState(rootRpid = 1L, expanded = true, replies = listOf(comment(11L)), hasMore = true)

        val rows = buildCommentRows(commentList(expanded), showReplyPreview = false)

        assertThat(rows.map { it.key })
            .containsExactly("comment:1", "reply:1:11", "reply-footer:1", "comment-footer")
            .inOrder()
    }

    @Test
    fun `expanded replies that failed to load add a retry footer`() {
        val expanded = ReplyListState(rootRpid = 1L, expanded = true, initialError = true)

        val rows = buildCommentRows(commentList(expanded), showReplyPreview = true)

        assertThat(rows.map { it.key }).containsExactly("comment:1", "reply-footer:1", "comment-footer").inOrder()
    }

    @Test
    fun `comments without replies have no reply rows`() {
        val list = CommentListState(comments = listOf(comment(1L, replyCount = 0)))

        val rows = buildCommentRows(list, showReplyPreview = true)

        assertThat(rows.map { it.key }).containsExactly("comment:1", "comment-footer").inOrder()
    }
}
