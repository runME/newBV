package dev.frost819.newbv.app.ui.component.dialog

import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.tv.material3.MaterialTheme as TvMaterialTheme

/**
 * [EpisodeListDialog] 的插桩测试。
 *
 * 验证对话框打开时焦点落在内部（分页 Tab 或首个分集），而不是没有任何元素获得焦点、
 * 遥控器第一次按键无效。
 */
@RunWith(AndroidJUnit4::class)
class EpisodeListDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun setContent(
        entries: List<Int>,
        pageSize: Int,
    ) {
        composeRule.setContent {
            TvMaterialTheme {
                EpisodeListDialog(
                    title = "分集",
                    entries = entries,
                    pageSize = pageSize,
                    keyOf = { it },
                    titleOf = { "第${it}集" },
                    durationOf = { 100 },
                    playedOf = { 0 },
                    isCurrentOf = { it == 1 },
                    tabLabelOf = { start, end -> "$start-$end" },
                    onDismiss = {},
                    onSelect = {},
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun opensWithFocusOnFirstPageTab() {
        setContent(entries = (1..5).toList(), pageSize = 2)

        composeRule.onNodeWithText("1-2").assertIsFocused()
    }

    @Test
    fun opensWithFocusOnFirstEntry_whenThereIsOnlyOnePage() {
        setContent(entries = listOf(1, 2, 3), pageSize = 10)

        composeRule.onNodeWithText("第1集").assertIsFocused()
    }
}
