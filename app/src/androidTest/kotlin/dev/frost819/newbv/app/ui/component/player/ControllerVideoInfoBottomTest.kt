package dev.frost819.newbv.app.ui.component.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.ui.state.player.SeekerState
import dev.frost819.newbv.app.util.VideoShotImageCache
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.tv.material3.MaterialTheme as TvMaterialTheme

/**
 * [ControllerVideoInfoBottom] 的插桩测试。
 *
 * 重点验证 PGC 播放时隐藏“视频信息 / up主页 / 相关视频”三个按钮，
 * 以及非 PGC 时正常显示；返回按钮对 PGC 与非 PGC 都显示且可点击。
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ControllerVideoInfoBottomTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun setContent(isPgc: Boolean) {
        val seekerState =
            mutableStateOf(SeekerState(totalDuration = 600_000L, currentTime = 120_000L))
        composeRule.setContent {
            TvMaterialTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    ControllerVideoInfoBottom(
                        isSeeking = false,
                        goTime = 0L,
                        seekerState = seekerState,
                        videoShot = null,
                        videoShotCache = VideoShotImageCache(),
                        isPgc = isPgc,
                        danmakuEnabled = true,
                        isLooping = false,
                        onDirectionLeft = {},
                        onDirectionRight = {},
                        onSeekGoTime = {},
                        onSeekToPosition = {},
                        onPlayPause = {},
                        onDanmakuSwitchChange = {},
                        onShowSettings = {},
                        onShowRelatedVideos = {},
                        onGoToVideoInfo = {},
                        onToggleLoop = {},
                        onGoToUpPage = {},
                        onShowInteraction = {},
                        onShowComments = {},
                        onBackButton = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun pgc_hides_video_info_up_and_related_buttons() {
        setContent(isPgc = true)

        composeRule.onNodeWithContentDescription("视频信息").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("up主页").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("相关视频").assertDoesNotExist()
    }

    @Test
    fun dpad_movesBetweenSeekBarAndButtonRow() {
        var playPauseClicks = 0
        val seekerState = mutableStateOf(SeekerState(totalDuration = 600_000L))
        composeRule.setContent {
            TvMaterialTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    ControllerVideoInfoBottom(
                        isSeeking = false,
                        goTime = 0L,
                        seekerState = seekerState,
                        videoShot = null,
                        videoShotCache = VideoShotImageCache(),
                        isPgc = false,
                        danmakuEnabled = true,
                        isLooping = false,
                        onDirectionLeft = {},
                        onDirectionRight = {},
                        onSeekGoTime = {},
                        onSeekToPosition = {},
                        onPlayPause = { playPauseClicks++ },
                        onDanmakuSwitchChange = {},
                        onShowSettings = {},
                        onShowRelatedVideos = {},
                        onGoToVideoInfo = {},
                        onToggleLoop = {},
                        onGoToUpPage = {},
                        onShowInteraction = {},
                        onShowComments = {},
                        onBackButton = {},
                    )
                }
            }
        }
        // 进度条在进入组合 50ms 后请求焦点
        composeRule.mainClock.advanceTimeBy(100)
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("播放/暂停").assertIsNotFocused()

        // 进度条 → 下 → 按钮行第一个按钮
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("播放/暂停").assertIsFocused()

        // → 右 → 下一个按钮（按钮行放不下会换行，方向键仍按阅读顺序移动）
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("弹幕开关").assertIsFocused()

        // → 上 → 回到进度条：此时按确认键触发的是进度条的播放/暂停
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("弹幕开关").assertIsNotFocused()

        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.waitForIdle()

        assertThat(playPauseClicks).isEqualTo(1)
    }

    @Test
    fun back_button_isShownForPgc() {
        setContent(isPgc = true)

        composeRule.onNodeWithContentDescription("返回").assertIsDisplayed()
    }

    @Test
    fun back_button_isShownForNonPgc() {
        setContent(isPgc = false)

        composeRule.onNodeWithContentDescription("返回").assertIsDisplayed()
    }

    @Test
    fun back_button_click_invokesCallback() {
        var backClicks = 0
        val seekerState = mutableStateOf(SeekerState(totalDuration = 600_000L))
        composeRule.setContent {
            TvMaterialTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    ControllerVideoInfoBottom(
                        isSeeking = false,
                        goTime = 0L,
                        seekerState = seekerState,
                        videoShot = null,
                        videoShotCache = VideoShotImageCache(),
                        isPgc = false,
                        danmakuEnabled = true,
                        isLooping = false,
                        onDirectionLeft = {},
                        onDirectionRight = {},
                        onSeekGoTime = {},
                        onSeekToPosition = {},
                        onPlayPause = {},
                        onDanmakuSwitchChange = {},
                        onShowSettings = {},
                        onShowRelatedVideos = {},
                        onGoToVideoInfo = {},
                        onToggleLoop = {},
                        onGoToUpPage = {},
                        onShowInteraction = {},
                        onShowComments = {},
                        onBackButton = { backClicks++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // 车机等触屏场景：没有系统返回键，靠点击屏幕上的返回按钮退出
        composeRule.onNodeWithContentDescription("返回").performTouchInput { click() }

        assertThat(backClicks).isEqualTo(1)
    }

    @Test
    fun non_pgc_shows_video_info_up_and_related_buttons() {
        setContent(isPgc = false)

        composeRule.onNodeWithContentDescription("视频信息").assertExists()
        composeRule.onNodeWithContentDescription("up主页").assertExists()
        composeRule.onNodeWithContentDescription("相关视频").assertExists()
    }

    @Test
    fun pgc_still_shows_play_danmaku_and_settings_buttons() {
        setContent(isPgc = true)

        composeRule.onNodeWithContentDescription("播放/暂停").assertExists()
        composeRule.onNodeWithContentDescription("弹幕开关").assertExists()
        composeRule.onNodeWithContentDescription("打开设置").assertExists()
    }
}
