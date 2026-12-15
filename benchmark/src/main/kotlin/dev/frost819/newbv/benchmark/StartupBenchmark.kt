package dev.frost819.newbv.benchmark

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 冷启动基准：主 Activity 从进程拉起到首帧 / 首帧内容完整的时间。
 *
 * 两种编译状态各测一组，CI 门禁（`.github/scripts/benchmark_gate.py`）只看带 Baseline Profile 的那组——
 * 那才是用户装包后实际拿到的编译结果；`WithoutProfile` 是对照，用来看 profile 本身值多少毫秒。
 */
@RunWith(AndroidJUnit4::class)
class StartupBenchmark {
    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    /** 带 APK 里的 Baseline Profile：`Require` 在 profile 缺失时直接失败，免得测出一份假的「无 profile」结果。 */
    @Test
    fun coldStartupWithProfile() =
        benchmarkRule.measureRepeated(
            packageName = BenchmarkTargets.TARGET_PACKAGE,
            metrics = listOf(StartupTimingMetric()),
            iterations = ITERATIONS,
            startupMode = StartupMode.COLD,
            compilationMode = CompilationMode.Partial(baselineProfileMode = BaselineProfileMode.Require),
        ) {
            pressHome()
            startActivityAndWait()
        }

    /** 对照组：完全不走 ART 预编译（相当于没有 Baseline Profile）。 */
    @Test
    fun coldStartupWithoutProfile() =
        benchmarkRule.measureRepeated(
            packageName = BenchmarkTargets.TARGET_PACKAGE,
            metrics = listOf(StartupTimingMetric()),
            iterations = ITERATIONS,
            startupMode = StartupMode.COLD,
            compilationMode = CompilationMode.None(),
        ) {
            pressHome()
            startActivityAndWait()
        }

    private companion object {
        /** 冷启动每轮都要重启进程并等系统稳定，轮数不宜多；5 轮取中位数足够稳。 */
        const val ITERATIONS = 5
    }
}
