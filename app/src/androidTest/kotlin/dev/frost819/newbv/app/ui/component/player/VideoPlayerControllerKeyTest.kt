package dev.frost819.newbv.app.ui.component.player

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.ui.state.player.PlayerState
import dev.frost819.newbv.app.ui.state.player.PlayerUiState
import dev.frost819.newbv.app.ui.state.player.SeekerState
import dev.frost819.newbv.app.util.VideoShotImageCache
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorCategory
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorSegment
import dev.frost819.newbv.core.theme.BVTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

/**
 * [VideoPlayerController] 里播放类按键的插桩测试。
 *
 * 确认键、播放键在预览阶段就被控制器消费，到不了错误层上聚焦的「重试」按钮。
 * 回归的是这样一个场景：视频加载失败，遥控器用户按确定键想重试，结果毫无反应，
 * 只能退出重进。出错时这些按键必须等同于「重试」，其余状态下的行为不变。
 */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class VideoPlayerControllerKeyTest {
    @get:Rule
    val composeRule = createComposeRule()

    /** 各回调被调用的次数。 */
    private class CallCounts {
        val play = AtomicInteger()
        val retry = AtomicInteger()
        val goTime = AtomicInteger()
        val backToStart = AtomicInteger()
        val skipSponsor = AtomicInteger()
    }

    private fun setContent(
        playerState: PlayerState,
        seeker: SeekerState = SeekerState(),
        uiState: PlayerUiState = PlayerUiState(playerState = playerState),
    ): CallCounts {
        val counts = CallCounts()
        composeRule.setContent {
            BVTheme {
                VideoPlayerController(
                    isPgc = false,
                    isLooping = false,
                    videoShotCache = VideoShotImageCache(),
                    uiState = uiState,
                    seekerState = mutableStateOf(seeker),
                    onPlay = { counts.play.incrementAndGet() },
                    onPause = {},
                    onExit = {},
                    onBackButton = {},
                    onRetry = { counts.retry.incrementAndGet() },
                    onGoTime = { counts.goTime.incrementAndGet() },
                    onBackToStart = { counts.backToStart.incrementAndGet() },
                    onSkipSponsorSegment = { counts.skipSponsor.incrementAndGet() },
                    onCancelSkipToNextEp = {},
                    onPlayNewVideo = {},
                    onPlayPrevious = {},
                    onPlayNext = {},
                    onToggleLoop = {},
                    onToggleSubtitle = {},
                    onGoToUpPage = {},
                    onGoToVideoDetail = {},
                    onShowInteraction = {},
                    onShowComments = {},
                    onMediaProfileSettingChange = {},
                    onAspectRatioChange = {},
                    onPlaySpeedChange = {},
                    onDanmakuSettingChange = {},
                    onSubtitleChange = {},
                    onSubtitleSettingChange = {},
                    onRelatedVideoClicked = {},
                    onToggleDanmaku = {},
                    onShowShortcutTip = {},
                    content = {},
                )
            }
        }
        composeRule.waitForIdle()
        return counts
    }

    @Test
    fun error_confirmKey_retriesInsteadOfPlayPause() {
        val counts = setContent(PlayerState.Error("网络连接失败"))
        composeRule.onNodeWithText("重试").assertIsFocused()

        composeRule.onNodeWithText("重试").performKeyInput { pressKey(Key.DirectionCenter) }

        assertThat(counts.retry.get()).isEqualTo(1)
        assertThat(counts.play.get()).isEqualTo(0)
    }

    @Test
    fun error_mediaPlayKey_retries() {
        val counts = setContent(PlayerState.Error("网络连接失败"))

        composeRule.onNodeWithText("重试").performKeyInput { pressKey(Key.MediaPlay) }

        assertThat(counts.retry.get()).isEqualTo(1)
        assertThat(counts.play.get()).isEqualTo(0)
    }

    @Test
    fun paused_confirmKey_plays() {
        val counts = setContent(PlayerState.Paused)
        // 暂停态没有会自己抢焦点的子节点，像真机上进入播放页那样先让界面拿到焦点
        composeRule.onAllNodes(isFocusable()).onFirst().requestFocus()

        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }

        assertThat(counts.play.get()).isEqualTo(1)
        assertThat(counts.retry.get()).isEqualTo(0)
    }

    @Test
    fun ready_withoutTimeline_leftRightKeys_doNotSeekOrTogglePlayback() {
        // 刚切集、首帧未到：进度条是 0/0。上一集的时间轴要是还在，左右键会拿它去 seek 新视频
        val counts =
            setContent(
                PlayerState.Ready,
                seeker = SeekerState(currentTime = 30_000L, totalDuration = 0L),
            )
        composeRule.onAllNodes(isFocusable()).onFirst().requestFocus()

        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()

        assertThat(counts.goTime.get()).isEqualTo(0)
        assertThat(counts.play.get()).isEqualTo(0)
    }

    @Test
    fun paused_leftKey_seeksAndResumesPlayback() {
        // 用户自己按停的：拖动之后要恢复播放
        val counts =
            setContent(
                PlayerState.Paused,
                seeker = SeekerState(currentTime = 120_000L, totalDuration = 600_000L),
            )
        composeRule.onAllNodes(isFocusable()).onFirst().requestFocus()

        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionLeft) }
        // 左右键是「停一秒再落」的 seek：把这一秒推过去
        composeRule.mainClock.advanceTimeBy(1_500)
        composeRule.waitForIdle()

        assertThat(counts.goTime.get()).isEqualTo(1)
        assertThat(counts.play.get()).isEqualTo(1)
    }

    @Test
    fun ready_withTimeline_leftKey_seeksWithoutTogglingPlayback() {
        // 起播阶段（还没进入 Playing）按左键：只 seek。这时调 onPlay 是「切换」语义，会把正在起播的视频按停
        val counts =
            setContent(
                PlayerState.Ready,
                seeker = SeekerState(currentTime = 120_000L, totalDuration = 600_000L),
            )
        composeRule.onAllNodes(isFocusable()).onFirst().requestFocus()

        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionLeft) }
        // 左右键是「停一秒再落」的 seek：把这一秒推过去
        composeRule.mainClock.advanceTimeBy(1_500)
        composeRule.waitForIdle()

        assertThat(counts.goTime.get()).isEqualTo(1)
        assertThat(counts.play.get()).isEqualTo(0)
    }

    @Test
    fun sponsorPrompt_confirmKey_skipsTheSegmentInsteadOfPausing() {
        // 手动提示模式下确认键先轮到「跳过恰饭」：用户正看着不想要的片段，暂停不是这时最想做的事
        val counts =
            setContent(
                PlayerState.Playing,
                uiState =
                    PlayerUiState(
                        playerState = PlayerState.Playing,
                        sponsorSkipPrompt = SponsorSegment("a", SponsorCategory.Sponsor, 10_000L, 20_000L),
                    ),
            )
        composeRule.onAllNodes(isFocusable()).onFirst().requestFocus()
        composeRule.onNodeWithText("恰饭/赞助广告片段，按确认键跳过").isDisplayed()

        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }

        assertThat(counts.skipSponsor.get()).isEqualTo(1)
        assertThat(counts.play.get()).isEqualTo(0)
        assertThat(counts.backToStart.get()).isEqualTo(0)
    }

    @Test
    fun sponsorPromptAndBackToStart_confirmKey_skipsTheSegmentFirst() {
        val counts =
            setContent(
                PlayerState.Playing,
                uiState =
                    PlayerUiState(
                        playerState = PlayerState.Playing,
                        showBackToStart = true,
                        sponsorSkipPrompt = SponsorSegment("a", SponsorCategory.Sponsor, 10_000L, 20_000L),
                    ),
            )
        composeRule.onAllNodes(isFocusable()).onFirst().requestFocus()

        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }

        assertThat(counts.skipSponsor.get()).isEqualTo(1)
        assertThat(counts.backToStart.get()).isEqualTo(0)
        assertThat(counts.play.get()).isEqualTo(0)
    }

    @Test
    fun noSponsorPrompt_confirmKey_neverSkips() {
        val counts = setContent(PlayerState.Paused)
        composeRule.onAllNodes(isFocusable()).onFirst().requestFocus()

        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }

        assertThat(counts.skipSponsor.get()).isEqualTo(0)
        assertThat(counts.play.get()).isEqualTo(1)
    }
}
