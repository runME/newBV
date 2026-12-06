package dev.frost819.newbv.app.ui.component.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.tv.material3.MaterialTheme as TvMaterialTheme

/**
 * [ReleaseNotes] 的插桩测试。
 *
 * 验证遥控器能在较长的更新日志里逐行移动焦点，并且列表会把聚焦行滚动进可视区域（#356 回归）。
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ReleaseNotesTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val lineCount = 30

    private fun lineText(index: Int) = "更新内容第 $index 行：这是一条足够长的说明文字"

    /** 模拟更新对话框：更新日志在上，「立即更新」按钮在下，初始焦点在按钮上。 */
    private fun setContent() {
        composeRule.setContent {
            TvMaterialTheme {
                val buttonFocusRequester = remember { FocusRequester() }
                LaunchedEffect(Unit) { buttonFocusRequester.requestFocus() }
                Column(modifier = Modifier.fillMaxSize()) {
                    ReleaseNotes(body = (1..lineCount).joinToString("\n") { lineText(it) })
                    Button(
                        onClick = {},
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .focusRequester(buttonFocusRequester),
                    ) {
                        Text(text = "立即更新")
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("立即更新").assertIsFocused()
    }

    private fun press(
        key: Key,
        times: Int = 1,
    ) {
        repeat(times) {
            composeRule.onRoot().performKeyInput { pressKey(key) }
            composeRule.waitForIdle()
        }
    }

    @Test
    fun dpadUp_fromUpdateButton_focusesFirstLine() {
        setContent()

        press(Key.DirectionUp)

        // 从下方进入列表时落在第一行，可以从头阅读
        composeRule.onNodeWithText(lineText(1)).assertIsFocused()
    }

    @Test
    fun dpadDown_walksToTheLastLine_andScrollsItIntoView() {
        setContent()
        press(Key.DirectionUp)
        composeRule.onNodeWithText(lineText(1)).assertIsFocused()
        // 列表只组合可视范围内的行，末尾的行一开始不存在
        composeRule.onNodeWithText(lineText(lineCount)).assertDoesNotExist()

        press(Key.DirectionDown, times = lineCount - 1)

        composeRule.onNodeWithText(lineText(lineCount)).assertIsFocused()
        composeRule.onNodeWithText(lineText(lineCount)).assertIsDisplayed()
    }

    @Test
    fun dpadDown_fromLastLine_returnsToUpdateButton() {
        setContent()
        press(Key.DirectionUp)
        press(Key.DirectionDown, times = lineCount - 1)
        composeRule.onNodeWithText(lineText(lineCount)).assertIsFocused()

        press(Key.DirectionDown)

        composeRule.onNodeWithText("立即更新").assertIsFocused()
    }

    @Test
    fun dpadUp_onFirstLine_keepsFocus() {
        setContent()
        press(Key.DirectionUp)
        composeRule.onNodeWithText(lineText(1)).assertIsFocused()

        press(Key.DirectionUp)

        composeRule.onNodeWithText(lineText(1)).assertIsFocused()
    }
}
