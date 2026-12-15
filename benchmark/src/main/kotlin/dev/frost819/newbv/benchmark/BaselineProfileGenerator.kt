package dev.frost819.newbv.benchmark

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline Profile 生成器：跑一遍用户最常走的路径，把执行到的类 / 方法录成 profile。
 *
 * 由 `./gradlew :app:generateReleaseBaselineProfile` 在托管设备上执行，产物写回
 * `app/src/main/baseline-prof.txt`（CI 的 `baseline-profile.yml` 定期重录并提 PR）。
 * `includeInStartupProfile = true` 同时产出 Startup Profile，安装时只预编译启动路径。
 *
 * 录的路径：冷启动 → 首页信息流上下滚动 → 进详情页再返回 → 回桌面后热启动。
 * 不进播放器：取流要网络与登录态，录制机不稳定；播放路径靠一次不稳定的录制来决定也不合适。
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val baselineProfileRule = BaselineProfileRule()

    @Test
    fun generate() =
        baselineProfileRule.collect(
            packageName = BenchmarkTargets.TARGET_PACKAGE,
            includeInStartupProfile = true,
        ) {
            Configurator.getInstance().waitForIdleTimeout = 0
            pressHome()
            startActivityAndWait()
            waitUntilFeedIsVisible()

            // 信息流：焦点逐行下移带动列表滚动，再回到顶部
            repeat(BenchmarkTargets.SCROLL_STEPS) {
                device.pressDPadDown()
                device.waitForIdle(STEP_IDLE_MS)
            }
            repeat(BenchmarkTargets.SCROLL_STEPS) {
                device.pressDPadUp()
                device.waitForIdle(STEP_IDLE_MS)
            }

            // 进一个稿件详情页再返回：详情页的 Compose 树和信息流完全不同
            device.pressDPadCenter()
            device.waitForIdle()
            device.wait(Until.hasObject(By.scrollable(true)), BenchmarkTargets.FEED_VISIBLE_TIMEOUT_MS)
            device.pressBack()
            device.waitForIdle()

            // 热启动：Activity 已存在时重新拉起，走的是另一条生命周期路径
            pressHome()
            startActivityAndWait()
            waitUntilFeedIsVisible()
        }

    private fun MacrobenchmarkScope.waitUntilFeedIsVisible() {
        device.wait(Until.hasObject(By.scrollable(true)), BenchmarkTargets.FEED_VISIBLE_TIMEOUT_MS)
        device.waitForIdle()
    }

    private companion object {
        const val STEP_IDLE_MS = 250L
    }
}
