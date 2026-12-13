package dev.frost819.newbv.app.ui.screen.ugc

import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.navigation.NavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.frost819.newbv.app.ui.component.rememberFocusSaver
import dev.frost819.newbv.app.ui.screen.pgc.PgcContent
import dev.frost819.newbv.app.viewmodel.pgc.PgcUiState
import dev.frost819.newbv.app.viewmodel.pgc.PgcViewModel
import dev.frost819.newbv.app.viewmodel.ugc.UgcUiState
import dev.frost819.newbv.app.viewmodel.ugc.UgcViewModel
import dev.frost819.newbv.biliapi.entity.pgc.PgcType
import dev.frost819.newbv.biliapi.entity.ugc.UgcTypeV2
import dev.frost819.newbv.core.theme.BVTheme
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 分区页「进程被回收后重进」的插桩测试。
 *
 * Tab 高亮靠 `rememberSaveable` 恢复，ViewModel 却是新实例、只认识默认分区。
 * 用 [StateRestorationTester] 模拟「saved state 恢复 + 换一个新的 ViewModel」，
 * 钉住首帧把恢复出来的 Tab 同步给 ViewModel：否则高亮的是「游戏」、列表装的是「动画」。
 * ViewModel 是 final 类，设备上用 mockk-android 打桩（`uiState` 给一个空的 StateFlow）。
 *
 * 选中 Tab 走真实的遥控器路径：先聚焦第一个 Tab，再按右键移到下一个。
 * 直接对非首个 Tab `requestFocus()` 落不下焦点（TabRow 的 focusRestorer 还没接管），测不出东西。
 */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class RegionTabRestoreTest {
    @get:Rule
    val composeRule = createComposeRule()

    /** 不是 TestRule：拿 [composeRule] 直接构造，用它的 setContent / emulateSavedInstanceStateRestore。 */
    private val restorationTester = StateRestorationTester(composeRule)

    @Test
    fun ugc_restoredTab_isSyncedToTheNewViewModel() {
        val firstViewModel = fakeUgcViewModel()
        var currentViewModel = firstViewModel
        restorationTester.setContent {
            BVTheme {
                UgcContent(
                    navFocusRequester = remember { FocusRequester() },
                    navController = remember { mockk<NavController>(relaxed = true) },
                    focusSaver = rememberFocusSaver(),
                    viewModel = currentViewModel,
                )
            }
        }

        // 遥控器把焦点移到「游戏」：Tab 选中并通知第一个 ViewModel
        composeRule.onNodeWithText("动画").requestFocus()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        verify(exactly = 1) { firstViewModel.switchType(UgcTypeV2.Game) }

        // 进程被回收后重进：ViewModel 是新实例，Tab 高亮随 saved state 恢复
        val secondViewModel = fakeUgcViewModel()
        currentViewModel = secondViewModel
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        verify(exactly = 1) { secondViewModel.switchType(UgcTypeV2.Game) }
        verify(exactly = 1) { secondViewModel.switchType(any()) }
    }

    @Test
    fun ugc_defaultTab_isNotPushedToTheViewModelAgain() {
        val viewModel = fakeUgcViewModel()
        var currentViewModel = viewModel
        restorationTester.setContent {
            BVTheme {
                UgcContent(
                    navFocusRequester = remember { FocusRequester() },
                    navController = remember { mockk<NavController>(relaxed = true) },
                    focusSaver = rememberFocusSaver(),
                    viewModel = currentViewModel,
                )
            }
        }

        // 停在默认分区「动画」：ViewModel 自己就会加载它，不需要再同步一次（否则白白发一次请求）
        val afterRestore = fakeUgcViewModel()
        currentViewModel = afterRestore
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        verify(exactly = 0) { afterRestore.switchType(any()) }
    }

    @Test
    fun pgc_restoredTab_isSyncedToTheNewViewModel() {
        val firstViewModel = fakePgcViewModel()
        var currentViewModel = firstViewModel
        restorationTester.setContent {
            BVTheme {
                PgcContent(
                    navFocusRequester = remember { FocusRequester() },
                    navController = remember { mockk<NavController>(relaxed = true) },
                    focusSaver = rememberFocusSaver(),
                    viewModel = currentViewModel,
                )
            }
        }

        composeRule.onNodeWithText("番剧").requestFocus()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        verify(exactly = 1) { firstViewModel.switchType(PgcType.GuoChuang) }

        val secondViewModel = fakePgcViewModel()
        currentViewModel = secondViewModel
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        verify(exactly = 1) { secondViewModel.switchType(PgcType.GuoChuang) }
        verify(exactly = 1) { secondViewModel.switchType(any()) }
    }

    private fun fakeUgcViewModel(): UgcViewModel =
        mockk<UgcViewModel>(relaxed = true) {
            every { uiState } returns MutableStateFlow(UgcUiState()).asStateFlow()
        }

    private fun fakePgcViewModel(): PgcViewModel =
        mockk<PgcViewModel>(relaxed = true) {
            every { uiState } returns MutableStateFlow(PgcUiState()).asStateFlow()
        }
}
