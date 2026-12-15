package dev.frost819.newbv.benchmark

/**
 * 基准与 Baseline Profile 生成器的公共参数。
 *
 * 目标是 app 的 `benchmarkRelease` 变体：applicationId 与 release 相同（没有 `.debug` 后缀），
 * 与 release 同一套 R8 / 资源压缩，签 debug 签名并带 `<profileable android:shell>`。
 */
object BenchmarkTargets {
    /** 被测应用的包名。 */
    const val TARGET_PACKAGE = "dev.frost819.newbv"

    /** 等首页信息流出现可滚动容器的超时（毫秒）：GMD 上的网络比真机慢，放宽一点。 */
    const val FEED_VISIBLE_TIMEOUT_MS = 15_000L

    /** 滚动基准每轮按几次「下」：遥控器焦点下移带动 LazyColumn 滚动，足够采到帧。 */
    const val SCROLL_STEPS = 12
}
