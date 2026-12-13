package dev.frost819.newbv.app.harness

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import android.view.WindowManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.requestFocus
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [SecondaryDisplay] 夹具自身的端到端验证。
 *
 * 这个夹具存在的意义是「盒子有人在看电视时也能跑界面测试」，所以逐条钉住它承诺的每件事：
 * - 主界面确实起在虚拟副屏上，而不是落回主屏；
 * - 主屏的焦点窗口在起界面之前与之后完全一致（遥控器不会被副屏抢走）——仅 Android 10 起验证，
 *   Android 9 没有按屏幕划分的输入焦点，焦点应用一到副屏全系统都没有焦点窗口，见 [SecondaryDisplay] 的说明；
 * - 真实的遥控器按键（经输入系统注入）不会漏进副屏上的界面——同上，仅 Android 10 起；
 * - 不经输入系统、直接派发给 Activity 的按键能被 Compose 处理并移动焦点；
 * - 截图拿到的是副屏的实时画面（不是黑屏，且界面变化后截图跟着变）。
 *
 * 不要在这里加会起播的用例：硬解通常只有一个会话，会把别人正在看的视频挤掉。
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class SecondaryDisplayHarnessTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    // 界面由夹具自己启动，不由测试规则托管，所以用「空规则」只接管 Compose 的同步与语义树
    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var display: SecondaryDisplay

    @Before
    fun setUp() {
        hiltRule.inject()
        display = SecondaryDisplay()
        display.start()
    }

    @After
    fun tearDown() {
        display.close()
    }

    @Test
    fun `mainActivity_resumes_onSecondaryDisplay_and_leavesMainDisplayFocusAlone`() {
        assumeInputFocusIsPerDisplay()

        // Given: 记下主屏当前的焦点窗口
        val focusBefore = stableFocusedWindow()

        // When
        val activity = display.launchMainActivity()
        SystemClock.sleep(REAL_KEY_SETTLE_MS)
        logFocusDiagnostics("after-launch")

        // Then: 界面在副屏上
        assertThat(display.displayId).isNotEqualTo(Display.DEFAULT_DISPLAY)
        var decorDisplayId = Display.DEFAULT_DISPLAY
        var notFocusable = false
        var hasWindowFocus = true
        instrumentation.runOnMainSync {
            decorDisplayId = activity.window.decorView.display.displayId
            notFocusable = activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0
            hasWindowFocus = activity.hasWindowFocus()
        }
        assertThat(decorDisplayId).isEqualTo(display.displayId)
        assertThat(notFocusable).isTrue()
        assertThat(hasWindowFocus).isFalse()

        // Then: 主屏焦点窗口没有变，副屏上的界面也没有成为焦点窗口
        val focusAfter = stableFocusedWindow()
        assertThat(focusAfter).isEqualTo(focusBefore)
        assertThat(focusAfter).doesNotContain(activity.javaClass.simpleName)
    }

    @Test
    fun `keys_dispatchedInProcess_areHandledByCompose_onSecondaryDisplay`() {
        // Given: 副屏上的首页已显示，且 Compose 里的初始焦点已经落定
        display.launchMainActivity()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("推荐").assertIsDisplayed()
        ensureInitialFocus()
        val focusBefore = focusedNodes()
        assertThat(focusBefore).hasSize(1)

        // When: 依次尝试四个方向键，总有一个能把焦点挪开（初始焦点可能在任意位置）
        val moved =
            DPAD_KEYS.any { keyCode ->
                display.pressKey(keyCode)
                composeRule.waitForIdle()
                focusedNodes() != focusBefore
            }

        // Then
        assertThat(moved).isTrue()
        assertThat(focusedNodes()).hasSize(1)
    }

    @Test
    fun `realRemoteKeys_doNotReach_secondaryDisplay`() {
        assumeInputFocusIsPerDisplay()

        // Given: 副屏上的首页已显示，且 Compose 里的初始焦点已经落定
        display.launchMainActivity()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("推荐").assertIsDisplayed()
        ensureInitialFocus()
        val focusBefore = focusedNodes()
        logFocusDiagnostics("before-inject")

        // When: 真实的按键经输入系统注入——输入系统只会交给主屏上的焦点窗口
        DPAD_KEYS.forEach { keyCode -> injectKey(keyCode) }
        SystemClock.sleep(REAL_KEY_SETTLE_MS)
        composeRule.waitForIdle()

        // Then: 副屏上的焦点纹丝不动
        assertThat(focusedNodes()).isEqualTo(focusBefore)
    }

    @Test
    fun `screenshot_capturesLiveContent_ofSecondaryDisplay`() {
        // Given: 副屏上的首页已显示
        display.launchMainActivity()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("推荐").assertIsDisplayed()
        ensureInitialFocus()
        val home = display.screenshot("harness_home")

        // Then: 是一张有内容的 1080p 画面，不是黑屏
        assertThat(home.length()).isGreaterThan(MIN_SCREENSHOT_BYTES)
        val bitmap = BitmapFactory.decodeFile(home.path)
        assertThat(bitmap.width).isEqualTo(SCREENSHOT_WIDTH)
        assertThat(bitmap.height).isEqualTo(SCREENSHOT_HEIGHT)
        assertThat(distinctColors(bitmap)).isAtLeast(MIN_DISTINCT_COLORS)

        // When: 界面变了（四个方向键各按一次，焦点挪走）
        DPAD_KEYS.forEach { keyCode ->
            display.pressKey(keyCode)
            composeRule.waitForIdle()
        }
        val after = display.screenshot("harness_after_keys")

        // Then: 截图跟着变，说明拿到的是实时画面而不是卡住的一帧
        assertThat(after.readBytes()).isNotEqualTo(home.readBytes())
    }

    /** Android 9 没有按屏幕划分的输入焦点，「主屏焦点不受影响」在那里不成立，相关用例直接跳过。 */
    private fun assumeInputFocusIsPerDisplay() {
        assumeTrue(
            "输入焦点按显示设备划分、多 resumed 都是 Android 10 才有的；Android 9 上副屏会让全系统失去焦点窗口",
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
        )
    }

    /**
     * 保证 Compose 里有一个焦点节点。
     *
     * 正常启动时 Compose 在窗口获得系统焦点后自动聚焦第一个可聚焦项，首页自己那次 `requestFocus` 又发得太早
     * （被 `runCatching` 吞掉）；副屏上的窗口从头就不可聚焦，Android 14 上两条路都不会发生
     * （Android 9 的盒子会在窗口挂上前短暂拿到焦点，所以那边反而有）。等一小会儿还没有，
     * 就用测试 API 替用户「点」一下第一个可聚焦项。
     */
    private fun ensureInitialFocus() {
        composeRule.waitForIdle()
        runCatching {
            composeRule.waitUntil(NATURAL_FOCUS_TIMEOUT_MS) { focusedNodes().isNotEmpty() }
        }
        // 带焦点语义的节点里混着不可聚焦的容器（focusGroup），逐个试到有一个接住焦点为止
        val candidates = composeRule.onAllNodes(isFocusable())
        for (index in 0 until candidates.fetchSemanticsNodes().size) {
            if (focusedNodes().isNotEmpty()) break
            candidates[index].requestFocus()
            composeRule.waitForIdle()
        }
        assertThat(focusedNodes()).hasSize(1)
    }

    /** 当前带有 Compose 焦点的节点：文本 | 内容描述 | 位置，用来判断焦点有没有挪动。 */
    private fun focusedNodes(): List<String> =
        composeRule.onAllNodes(isFocused()).fetchSemanticsNodes().map { node ->
            val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text } ?: ""
            val description = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() ?: ""
            "$text|$description|${node.boundsInRoot}"
        }

    /**
     * 读 `dumpsys window` 里的 mCurrentFocus，连读两次一致才返回。
     *
     * 主屏上的应用可能在切窗口，单次读数会撞上过渡态。
     */
    private fun stableFocusedWindow(): String {
        var previous = focusedWindow()
        val deadline = SystemClock.uptimeMillis() + FOCUS_SETTLE_MS
        while (SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(FOCUS_POLL_MS)
            val current = focusedWindow()
            if (current == previous) return current
            previous = current
        }
        return previous
    }

    private fun focusedWindow(): String {
        val descriptor = instrumentation.uiAutomation.executeShellCommand("dumpsys window")
        val dump = ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
        val match = FOCUSED_WINDOW_REGEX.find(dump) ?: error("mCurrentFocus not found in dumpsys window")
        return match.groupValues[1].trim()
    }

    /**
     * 把 WMS 与 InputDispatcher 眼里的焦点、以及本应用窗口的标志位打进日志，排查焦点到底落在哪。
     *
     * 用 `adb logcat -s HarnessDiag` 看。
     */
    private fun logFocusDiagnostics(where: String) {
        val lines = mutableListOf<String>()
        val windowDump = shellLines("dumpsys window windows")
        windowDump.filter { FOCUS_DIAG_WINDOW_REGEX.containsMatchIn(it) }.take(8).forEach(lines::add)
        // 本应用窗口的头行与紧随其后的属性行（标志位在这里）
        windowDump.indices
            .filter { windowDump[it].contains("Window #") && windowDump[it].contains(TEST_PACKAGE) }
            .take(4)
            .forEach { index ->
                lines += windowDump[index]
                lines += windowDump.drop(index + 1).firstOrNull { it.contains("mAttrs=") } ?: "(no mAttrs)"
            }
        shellLines("dumpsys input").filter { FOCUS_DIAG_INPUT_REGEX.containsMatchIn(it) }.take(12).forEach(lines::add)
        lines.forEach { Log.i(DIAG_TAG, "[$where] ${it.trim().take(220)}") }
    }

    private fun shellLines(command: String): List<String> {
        val descriptor = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readLines() }
    }

    /**
     * 经输入系统注入一次真实的按键（按下 + 抬起），等价于用户按了一下遥控器。
     *
     * 不等派发完成（sync=false）：同步等待时若焦点落在不可聚焦的窗口上，事件永远收不到「已处理」，
     * 测试线程会被卡到 ANR；派发结果靠之后的 [composeRule.waitForIdle] 与界面状态判断。
     */
    private fun injectKey(keyCode: Int) {
        val automation = instrumentation.uiAutomation
        val downTime = SystemClock.uptimeMillis()
        val down = KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, keyCode, 0)
        val up = KeyEvent(downTime, downTime + KEY_UP_DELAY_MS, KeyEvent.ACTION_UP, keyCode, 0)
        assertThat(automation.injectInputEvent(down, false)).isTrue()
        assertThat(automation.injectInputEvent(up, false)).isTrue()
    }

    /** 按固定步长采样像素，统计不同颜色的个数。 */
    private fun distinctColors(bitmap: Bitmap): Int {
        val colors = mutableSetOf<Int>()
        var y = 0
        while (y < bitmap.height) {
            var x = 0
            while (x < bitmap.width) {
                colors += bitmap.getPixel(x, y)
                x += SAMPLE_STEP
            }
            y += SAMPLE_STEP
        }
        return colors.size
    }

    private companion object {
        val DPAD_KEYS =
            listOf(
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
            )

        val FOCUSED_WINDOW_REGEX = Regex("""mCurrentFocus=(.+)""")

        val FOCUS_DIAG_WINDOW_REGEX = Regex("""mCurrentFocus|mFocusedApp|Display: mDisplayId=|mTopFocusedDisplay""")
        val FOCUS_DIAG_INPUT_REGEX = Regex("""FocusedWindow|FocusedApplication|FocusedDisplay|displayId=.*name=""")
        const val TEST_PACKAGE = "dev.frost819.newbv"
        const val DIAG_TAG = "HarnessDiag"

        const val FOCUS_SETTLE_MS = 3_000L
        const val FOCUS_POLL_MS = 300L
        const val REAL_KEY_SETTLE_MS = 800L
        const val KEY_UP_DELAY_MS = 20L
        const val NATURAL_FOCUS_TIMEOUT_MS = 2_000L

        const val SCREENSHOT_WIDTH = 1920
        const val SCREENSHOT_HEIGHT = 1080
        const val MIN_SCREENSHOT_BYTES = 10_000L
        const val MIN_DISTINCT_COLORS = 16
        const val SAMPLE_STEP = 64
    }
}
