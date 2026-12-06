package dev.frost819.newbv.app.ui.component.dialog

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.frost819.newbv.biliapi.entity.FavoriteFolderMetadata
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.tv.material3.MaterialTheme as TvMaterialTheme

/**
 * [FavoriteFolderDialog] 的插桩测试。
 *
 * 验证打开时焦点落在第一个收藏夹，以及遥控器方向键能在收藏夹之间移动、
 * 焦点不会被打回第一个收藏夹（#354 回归）。
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class FavoriteFolderDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun setContent(folders: List<FavoriteFolderMetadata>) {
        composeRule.setContent {
            TvMaterialTheme {
                FavoriteFolderDialog(
                    folders = folders,
                    selectedFolderIds = setOf(1L),
                    onDismiss = {},
                    onUpdate = {},
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun fakeFolder(id: Long) =
        FavoriteFolderMetadata(
            id = id,
            fid = id,
            mid = 1L,
            title = "收藏夹$id",
            cover = null,
            videoInThisFav = false,
            mediaCount = 10,
        )

    private fun pressFrom(
        title: String,
        key: Key,
    ) {
        composeRule.onNodeWithText(title).performKeyInput { pressKey(key) }
        composeRule.waitForIdle()
    }

    @Test
    fun opensWithFirstFolderFocused() {
        setContent(listOf(fakeFolder(1), fakeFolder(2)))

        composeRule.onNodeWithText("收藏夹1").assertIsFocused()
    }

    @Test
    fun dpadRight_movesFocusToNextFolder() {
        setContent((1L..5L).map { fakeFolder(it) })

        pressFrom("收藏夹1", Key.DirectionRight)

        composeRule.onNodeWithText("收藏夹2").assertIsFocused()
        composeRule.onNodeWithText("收藏夹1").assertIsNotFocused()
    }

    @Test
    fun focusFollowsRemoteAcrossMultipleMoves() {
        setContent((1L..5L).map { fakeFolder(it) })

        pressFrom("收藏夹1", Key.DirectionRight)
        pressFrom("收藏夹2", Key.DirectionRight)
        composeRule.onNodeWithText("收藏夹3").assertIsFocused()

        pressFrom("收藏夹3", Key.DirectionLeft)
        composeRule.onNodeWithText("收藏夹2").assertIsFocused()
    }

    @Test
    fun relayoutAfterFocusMoved_doesNotPullFocusBackToFirstFolder() {
        // 部分电视 ROM 上按键会引起对话框重新布局，这里用收藏夹列表变长（对话框变高）模拟同类的重新布局
        var folders by mutableStateOf(listOf(fakeFolder(1), fakeFolder(2)))
        composeRule.setContent {
            TvMaterialTheme {
                FavoriteFolderDialog(
                    folders = folders,
                    selectedFolderIds = setOf(1L),
                    onDismiss = {},
                    onUpdate = {},
                )
            }
        }
        composeRule.waitForIdle()

        pressFrom("收藏夹1", Key.DirectionRight)
        composeRule.onNodeWithText("收藏夹2").assertIsFocused()

        folders = folders + (3L..12L).map { fakeFolder(it) }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("收藏夹2").assertIsFocused()
        composeRule.onNodeWithText("收藏夹1").assertIsNotFocused()
    }
}
