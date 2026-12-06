package dev.frost819.newbv.app.ui.component.search

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.biliapi.repositories.SearchFilterDuration
import dev.frost819.newbv.biliapi.repositories.SearchFilterOrderType
import dev.frost819.newbv.core.theme.BVTheme
import dev.frost819.newbv.core.theme.ThemeMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [SearchResultFilter] 的插桩测试。
 *
 * 验证弹窗展示当前的筛选条件、遥控器能在选项间移动，以及点「确定」时带回所选条件（#359）。
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class SearchResultFilterTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var confirmed: Pair<SearchFilterOrderType, SearchFilterDuration>? = null

    private fun setContent() {
        composeRule.setContent {
            BVTheme(themeMode = ThemeMode.Dark, density = LocalDensity.current.density) {
                SearchResultFilter(
                    selectedOrder = SearchFilterOrderType.ComprehensiveSort,
                    selectedDuration = SearchFilterDuration.All,
                    onConfirm = { order, duration -> confirmed = order to duration },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun showsCurrentFiltersAsSelectedChips() {
        setContent()

        composeRule.onNodeWithText("综合排序").assertIsSelected()
        composeRule.onNodeWithText("全部时长").assertIsSelected()
        composeRule.onNodeWithText("最多点击").assertIsNotSelected()
    }

    @Test
    fun dpadRight_movesFocusToTheNextChip() {
        setContent()
        composeRule.onNodeWithText("综合排序").assertIsFocused()

        composeRule.onNodeWithText("综合排序").performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("最多点击").assertIsFocused()
    }

    @Test
    fun confirm_passesThePickedFilters() {
        setContent()

        composeRule.onNodeWithText("最多点击").performClick()
        composeRule.onNodeWithText("60分钟以上").performClick()
        composeRule.onNodeWithText("确定").performClick()

        assertThat(confirmed)
            .isEqualTo(SearchFilterOrderType.MostClicks to SearchFilterDuration.MoreThan60Minutes)
    }
}
