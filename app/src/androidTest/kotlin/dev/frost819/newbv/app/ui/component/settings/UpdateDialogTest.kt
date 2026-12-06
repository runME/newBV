package dev.frost819.newbv.app.ui.component.settings

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.frost819.newbv.app.network.entity.GithubRelease
import dev.frost819.newbv.core.theme.BVTheme
import dev.frost819.newbv.core.theme.ThemeMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [UpdateDialog] 的插桩测试。
 *
 * 用真实的更新弹窗和应用主题（数据源替换成固定 Release）验证：打开时焦点仍在关闭按钮上，
 * 遥控器上键进入更新日志后能逐行读到最后一行，再往下回到「立即更新」（#356 回归）。
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class UpdateDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val lineCount = 30

    private val heading = "本次更新"

    private val updateButtonText = "立即更新"

    private val dismissButtonText = "打死不更"

    private fun lineText(index: Int) = "更新内容第 $index 行：这是一条足够长的说明文字"

    private fun fakeRelease() =
        GithubRelease(
            assets =
                listOf(
                    GithubRelease.Asset(
                        browserDownloadUrl = "https://example.com/newBV.apk",
                        contentType = "application/vnd.android.package-archive",
                        downloadCount = 0,
                        id = 1,
                        name = "newBV_999_9.9.9.r999.abcdef01_release.apk",
                        size = 0,
                        state = "uploaded",
                        url = "https://example.com/newBV.apk",
                    ),
                ),
            assetsUrl = "",
            body = "## $heading\n\n" + (1..lineCount).joinToString("\n") { lineText(it) },
            createdAt = "",
            draft = false,
            htmlUrl = "",
            id = 1,
            name = "newBV 9.9.9.r999.abcdef01",
            prerelease = false,
            publishedAt = "",
            tagName = "v9.9.9",
            tarballUrl = "",
            targetCommitish = "",
            uploadUrl = "",
            url = "",
            zipballUrl = "",
        )

    private fun showDialog() {
        composeRule.setContent {
            BVTheme(themeMode = ThemeMode.Dark, density = LocalDensity.current.density) {
                UpdateDialog(
                    show = true,
                    onHideDialog = {},
                    latestReleaseProvider = { fakeRelease() },
                )
            }
        }
        // 弹窗先显示「获取更新信息中」，拿到 Release 后才出现「立即更新」
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText(updateButtonText).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
    }

    /** 把按键发给当前聚焦的元素（按键总是派发给焦点所在节点，与调用的节点无关）。 */
    private fun press(
        key: Key,
        times: Int = 1,
    ) {
        repeat(times) {
            composeRule.onNodeWithText(updateButtonText).performKeyInput { pressKey(key) }
            composeRule.waitForIdle()
        }
    }

    @Test
    fun opensWithFocusOnDismissButton() {
        showDialog()

        composeRule.onNodeWithText(dismissButtonText).assertIsFocused()
        composeRule.onNodeWithText(updateButtonText).assertIsNotFocused()
        composeRule.onNodeWithText(heading).assertIsNotFocused()
    }

    @Test
    fun dpadUp_fromDismissButton_focusesFirstNoteLine() {
        showDialog()

        press(Key.DirectionUp)

        // 更新日志的第一行（标题）获得焦点，可以从头阅读
        composeRule.onNodeWithText(heading).assertIsFocused()
    }

    @Test
    fun dpadDown_readsToTheLastNoteLine_thenFocusesUpdateButton() {
        showDialog()
        press(Key.DirectionUp)
        composeRule.onNodeWithText(heading).assertIsFocused()
        // 列表只组合可视范围内的行，末尾的行一开始不存在
        composeRule.onNodeWithText(lineText(lineCount)).assertDoesNotExist()

        press(Key.DirectionDown, times = lineCount)

        composeRule.onNodeWithText(lineText(lineCount)).assertIsFocused()
        composeRule.onNodeWithText(lineText(lineCount)).assertIsDisplayed()

        press(Key.DirectionDown)

        composeRule.onNodeWithText(updateButtonText).assertIsFocused()
    }

    @Test
    fun dpadUp_fromUpdateButton_resumesFromLastReadNoteLine() {
        showDialog()
        press(Key.DirectionUp)
        press(Key.DirectionDown, times = lineCount)
        press(Key.DirectionDown)
        composeRule.onNodeWithText(updateButtonText).assertIsFocused()

        press(Key.DirectionUp)

        composeRule.onNodeWithText(lineText(lineCount)).assertIsFocused()
    }
}
