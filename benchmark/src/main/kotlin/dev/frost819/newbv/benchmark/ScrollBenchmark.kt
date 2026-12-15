package dev.frost819.newbv.benchmark

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 首页信息流滚动基准：遥控器「下」键带动的焦点移动与列表滚动期间的帧统计。
 *
 * 这是电视上最常见的交互：每一行卡片获得焦点时的缩放、阴影和随后的滚动都发生在主线程上，
 * Compose 的重组、图片解码与测量一旦退化，这里先反映出来。
 *
 * 指标从 `dumpsys gfxinfo <pkg>` 的汇总里来（总帧数、卡顿率、50/90/95/99 分位帧耗时），每轮开头 `reset`：
 * - 不能用 `FrameTimingMetric`：1.5.0 里它走 Perfetto 的 FrameTimeline，Gradle Managed Device 不产出这个数据
 * - 不能用 `TraceSectionMetric`：托管设备上的 Perfetto trace 里没有 atrace（本机实测 `Choreographer#doFrame` 为 0 条），
 *   而 gfxinfo 的汇总不依赖 trace
 *
 * 每轮的 gfxinfo 文本写进插桩参数 `additionalTestOutputDir`（AGP 为托管设备接到
 * `build/outputs/managed_device_android_test_additional_output/`），
 * 由 `.github/scripts/benchmark_gate.py` 解析成 `homeFeedScroll/<指标名>` 这组指标；Macrobenchmark 自己的 JSON 里这条测试没有指标。
 */
@RunWith(AndroidJUnit4::class)
class ScrollBenchmark {
    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun homeFeedScroll() =
        benchmarkRule.measureRepeated(
            packageName = BenchmarkTargets.TARGET_PACKAGE,
            // Macrobenchmark 要求至少一个 Metric。帧指标自己从 gfxinfo 取（见类注释），这里顺带记一份每轮冷启动的
            // 首帧时间，只在 reference 里做参考，不进门禁
            metrics = listOf(StartupTimingMetric()),
            iterations = ITERATIONS,
            startupMode = StartupMode.COLD,
            compilationMode = CompilationMode.Partial(baselineProfileMode = BaselineProfileMode.Require),
            setupBlock = {
                // UiAutomator 默认会等每个窗口空闲再下发按键，列表里的动画让它一直「忙」，按键迟迟发不出去；
                // 基准里要的是连续按键，关掉等待
                Configurator.getInstance().waitForIdleTimeout = 0
            },
        ) {
            // 带 StartupTimingMetric 时 Macrobenchmark 会在 measure 之前把进程杀掉、要求在这里启动；
            // 启动的帧不进帧统计：先 reset gfxinfo 再滚
            startActivityAndWait()
            waitUntilFeedIsVisible()
            device.executeShellCommand("dumpsys gfxinfo ${BenchmarkTargets.TARGET_PACKAGE} reset")
            repeat(BenchmarkTargets.SCROLL_STEPS) {
                device.pressDPadDown()
                device.waitForIdle(SCROLL_STEP_IDLE_MS)
            }
            // 让最后一次焦点动画和滚动收尾的帧也记进去
            device.waitForIdle(SETTLE_IDLE_MS)
            val report = device.executeShellCommand("dumpsys gfxinfo ${BenchmarkTargets.TARGET_PACKAGE}")
            saveGfxInfoReport(iteration ?: -1, report)
        }

    /** 首页是个 LazyColumn：等它出现一个可滚动容器再开始，否则前几下按键落在还没出来的列表上。 */
    private fun MacrobenchmarkScope.waitUntilFeedIsVisible() {
        device.wait(Until.hasObject(By.scrollable(true)), BenchmarkTargets.FEED_VISIBLE_TIMEOUT_MS)
        device.waitForIdle()
    }

    private fun saveGfxInfoReport(
        iteration: Int,
        report: String,
    ) {
        val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
        check(!dir.isNullOrBlank()) { "additionalTestOutputDir 没有设置：这段基准要靠它把 gfxinfo 文本带出来" }
        File(dir, "homeFeedScroll_iter%03d_gfxinfo.txt".format(iteration)).writeText(report)
    }

    private companion object {
        const val ITERATIONS = 5

        /** 每次按键后留一点时间让焦点动画和滚动跑起来，再按下一次。 */
        const val SCROLL_STEP_IDLE_MS = 250L

        const val SETTLE_IDLE_MS = 1_500L
    }
}
