/**
 * Macrobenchmark 与 Baseline Profile 生成器模块。
 *
 * 这是一个 `com.android.test` 模块：自身就是测试 APK，目标是 `:app`，不进任何发布包。
 * 跑在 Gradle Managed Device（`pixel2api34`）上，CI 的 `benchmark` 任务与 `baseline-profile.yml` 都调它：
 *
 * - 启动 / 滚动基准：`./gradlew :benchmark:pixel2api34BenchmarkReleaseAndroidTest`，
 *   测的是 app 的 `benchmarkRelease` 变体（与 release 同一套 R8，签 debug 签名，带 `<profileable>`），
 *   结果 JSON 在 `build/outputs/managed_device_android_test_additional_output/`，
 *   由 `.github/scripts/benchmark_gate.py` 对照基线判定回归
 * - 重新生成 Baseline Profile：`./gradlew :app:generateReleaseBaselineProfile`（app 侧 `from(project(":benchmark"))` 接的），
 *   产物经 `copyReleaseBaselineProfileIntoSrc` 写回源码目录（见 app 的 `baselineProfile.saveInSrc`）
 *
 * GMD 任务名是 `<设备><app 变体><测试 buildType>`：不要自己再给测试模块加 `benchmark` buildType，
 * 那会按 matchingFallbacks 配到没签名的 `release` 上，装不进模拟器。
 *
 * 本地需要 KVM / Hypervisor 与 ~1.5 GB 的系统镜像，AGP 会按 `systemImageSource` 自动下载。
 */
plugins {
    alias(libs.plugins.android.test)
    alias(libs.plugins.androidx.baselineprofile)
}

android {
    namespace = "dev.frost819.newbv.benchmark"
    compileSdk = AppConfiguration.compileSdk

    defaultConfig {
        // benchmark-macro 1.5.0 的 minSdk 是 24。这只是测试 APK 能装到哪些设备上的下限，
        // 与 app 的 minSdk 21 无关：它只跑在 API 34 的托管设备上。
        minSdk = 24
        targetSdk = AppConfiguration.targetSdk
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // 托管设备就是模拟器，Macrobenchmark 默认把「跑在模拟器上」当错误；这里刻意只用 GMD，结果波动靠
        // 门禁脚本的容差（见 .github/benchmark-baseline.json 的 tolerance）兜住
        testInstrumentationRunnerArguments += mapOf("androidx.benchmark.suppressErrors" to "EMULATOR")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        managedDevices {
            // AGP 9：本地定义的虚拟设备在 localDevices 下
            localDevices {
                create("pixel2api34") {
                    device = "Pixel 2"
                    apiLevel = 34
                    // aosp（userdebug）：Macrobenchmark 重置编译状态要 adb root，带 Play 的 user 版镜像不行
                    systemImageSource = "aosp"
                }
            }
        }
    }

    targetProjectPath = ":app"
    experimentalProperties["android.experimental.self-instrumenting"] = true
}

dependencies {
    implementation(libs.androidx.test.core)
    implementation(libs.androidx.test.junit)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.test.uiautomator)
    implementation(libs.androidx.benchmark.macro.junit4)
}

baselineProfile {
    // 生成 Baseline Profile 时只用上面那台托管设备，不用本机连着的手机 / 盒子
    managedDevices += "pixel2api34"
    useConnectedDevices = false
}
