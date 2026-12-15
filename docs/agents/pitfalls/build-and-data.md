# 踩坑：构建、依赖与数据存储

> 本文是 [AGENTS.md](../../../AGENTS.md) 的分册：§11.4 第三方库迁移注意事项、§11.6 构建与部署、§11.7 Prefs 与 DataStore。章节号与拆分前一致，其余章节见根文件和 `docs/agents/` 下的其他分册；正文里写的「§x.y」都按原章节号引用。

---

### 11.4 第三方库迁移注意事项

#### 11.4.1 Coil 3 vs Coil 2

Coil 3 是 breaking change：网络组件不再自动包含。必须手动配置 `SingletonImageLoader` + `OkHttpNetworkFetcherFactory`，否则无法加载远程图片（Coil 2 自动包含网络组件）。

```kotlin
// BVApplication.onCreate()
val imageLoader = ImageLoader.Builder(this)
    .components {
        add(OkHttpNetworkFetcherFactory(callFactory = ::buildOkHttpClient))
    }
    .build()
SingletonImageLoader.setSafe(imageLoader)
```

#### 11.4.2 BiliHttpApi 是 object 单例

`BiliHttpApi` 是 Kotlin `object` 单例，不是通过构造注入的。Hilt 的 `@Provides` 返回 `BiliHttpApi` 时不会触发其 `init()`。必须在 `BVApplication.onCreate()` 中手动调用 `BiliHttpApi.init(buvid3)`，否则 Repository 调用 API 时 buvid3 为空，请求失败。

#### 11.4.3 两个 ApiType 枚举

项目中存在两个 `ApiType` 枚举：
- `data.datastore.ApiType` — Prefs 存储 用户偏好用
- `biliapi.entity.ApiType` — Repository 调用接口时用

两者枚举值不同，需要手动映射转换。

#### 11.4.4 BiliHttpApi 持有登录凭证的副本，换号 / 退出必须同步

`BiliHttpApi` 的 `sessData` / `biliJct` / `mid` / `accessToken` 是自己存的一份，Web 请求的 Cookie 注入拦截器直接读它。只更新 `AuthRepository`（和 `Prefs`）不会影响后续请求：退出登录后直到进程重启，每个 Web 请求仍带着旧账号的 SESSDATA——历史与进度照常上报到旧账号，在共用一台电视的场景下是隐私问题。

- 换号、退出登录都要同步 `BiliHttpApi`；退出登录调 `BiliHttpApi.clearAccountCredentials()`（设备标识 buvid3 保留）
- 这些字段在主线程写、在 OkHttp / gRPC 的请求线程读，必须 `@Volatile`，否则请求线程可能一直读到旧值
- `HttpClient` 这类懒加载的单例用 `by lazy` 创建：手写的「为空就创建」在预热线程与首个请求并发时会各建一个实例，输家的连接池和线程一直留到进程结束

#### 11.4.5 androidx.tv 的稳定版要 minSdk 23，升不升是产品决策

2026-05 发布的 `androidx.tv:tv-material` 1.1.0 与 `tv-foundation` 1.0.0 声明 minSdk 23，并且依赖 Compose 1.10.3（Compose 1.10 起 minSdk 23）；minSdk 就是在 tv-material 1.1.0-beta01 抬上去的，1.0.1 与 1.1.0-alpha01 仍是 21。项目停在 `compose-tv = 1.1.0-alpha01` / `compose-tv-foundation = 1.0.0-alpha12`（§11.6.9 的上限）。已废弃的 `TvLazy*` 系列（alpha11 起）项目里一处都没在用，早就迁到了 Compose Foundation 的 lazy 布局，所以「迁移 TvLazy」这条没有工作量；剩下的只是版本号，而版本号卡在 minSdk 上。要升只有两条路：抬 minSdk 到 23（放弃 Android 5 / 6 设备），或退到 tv-material 1.0.1。两者都要用户拍板，别顺手改。

---

### 11.6 构建与部署

#### 11.6.1 ADB 安装降级

模拟器上已安装高版本 APK 时，安装低版本会报 `INSTALL_FAILED_VERSION_DOWNGRADE`。需加 `-d` 标志：

```bash
adb install -r -d app-debug.apk
```

#### 11.6.2 包名与 R 类

- Debug 包名带 suffix：`dev.frost819.newbv.debug`（非 `dev.frost819.newbv`）
- R 类包名：`dev.frost819.newbv.R`（非 `dev.frost819.newbv.app.R`）
- Activity 全路径：`dev.frost819.newbv.app.MainActivity`

#### 11.6.3 模拟器 UI 自动化测试

可用 `adb shell uiautomator dump` + `adb shell cat` 导出 UI 层级 XML，配合 Python 解析验证焦点位置：

```bash
# 导出 UI 层级
adb shell uiautomator dump /sdcard/ui.xml
adb shell cat /sdcard/ui.xml

# 解析焦点节点
adb shell cat /sdcard/ui.xml | python3 -c "
import sys, xml.dom.minidom
dom = xml.dom.minidom.parseString(sys.stdin.read())
for node in dom.getElementsByTagName('node'):
    if node.getAttribute('focused') == 'true':
        print(f'focused bounds={node.getAttribute(\"bounds\")}')
"
```

#### 11.6.4 D-Pad 方向键测试

```bash
adb shell input keyevent KEYCODE_DPAD_UP
adb shell input keyevent KEYCODE_DPAD_DOWN
adb shell input keyevent KEYCODE_DPAD_LEFT
adb shell input keyevent KEYCODE_DPAD_RIGHT
adb shell input keyevent KEYCODE_DPAD_CENTER  # 确认键
adb shell input keyevent KEYCODE_BACK
```

#### 11.6.5 Apple Silicon 无 Rosetta 时 gRPC 代码生成失败

**问题**：Apple Silicon Mac（未安装 Rosetta 2）执行 `./gradlew assembleDebug`，在 `:bili-api-grpc:generateProto` 报
`protoc-gen-grpc-java-x.y.z-osx-aarch_64.exe: program not found or is not executable`。

**原因**：grpc-java 的 protoc 插件在 1.75 及之前，Maven 上的 `osx-aarch_64` 产物与 x86_64 二进制逐字节相同（SHA1 一致），只能经 Rosetta 2 执行。`protoc` 本身的 aarch_64 产物是真 arm64，不受影响，所以报错只指向 gRPC 插件，很难定位。

**解决方案**：gRPC（运行时 + 代码生成插件）不低于 **1.76.0**，该版本起此产物是 x86_64 + arm64 通用二进制。版本号只在 `gradle/libs.versions.toml` 的 `grpc` 维护，插件坐标由 `bili-api-grpc/build.gradle.kts` 引用。

**不要只升插件、保留旧运行时**：1.75 起生成的桩代码引用 `ClientCalls.blockingV2UnaryCall`，旧运行时没有该 API，`compileJava` 会失败。

#### 11.6.6 在真机上验证要用 preview 包，debug 包测不出混淆问题

**问题**：在盒子、电视上验证时随手装 `assembleDebug` 的产物。它不经过 R8 和资源压缩，和用户实际装的 release 包是两份不同的代码：混淆、内联、裁剪之后才暴露的问题（反射、序列化、`when` 分支被优化掉）在 debug 包上永远复现不出来；体积也差着一个量级（debug 约 46 MB，release 约 7.6 MB，差的几乎全是没压缩的 dex）。而 release 的签名密钥只在 CI 上，本地产出的 release 包装不上。

**解决方案**：`app` 模块有一个 `preview` 构建类型（`app/build.gradle.kts`），`initWith(release)`，只改三处——签 debug 签名、包名加 `.debug` 后缀、桌面名「new BV Dev」。

```bash
./gradlew assemblePreview     # 产物：app/build/outputs/apk/preview/newBV_<versionCode>_<versionName>_preview.apk
./gradlew installPreview      # 或者直接装
```

- **可以直接覆盖安装 debug 包**：签名和包名都和 debug 相同，数据（含登录态）保留
- **库模块没有 preview 构建类型**：`matchingFallbacks = ["release"]`，取它们的 release（同样是优化过的）
- **不产生测试任务**：`beforeVariants` 里关掉了这个变体的单元测试和插桩测试，`./gradlew test` 不会把它们再跑一遍
- **测试包的桌面名是「new BV Dev」**：走 manifest placeholder（`${appLabel}`），在电视上和正式包一眼能分开

#### 11.6.7 备份规则不带走登录凭证

偏好文件里有 SESSDATA、access_token，账号表里有各账号的完整凭证，都不该进云备份或随「换机迁移」带到别的设备上。`res/xml/data_extraction_rules.xml`（Android 12 及以上的云备份与设备迁移）和 `res/xml/backup_rules.xml`（Android 11 及以下）把 `file` 域的 `datastore/Settings.preferences_pb`、整个 `database` 域和 `crash_logs` 目录排除在外。两份文件要一起改；`BackupRulesTest` 核对每一类备份里都有这三条排除，并且清单引用了这两份文件。

#### 11.6.8 崩溃日志要轮转

崩溃日志每份带一万行 logcat，同前缀下还有 `.json` 上传队列；默认不开上传时队列文件没人消费。崩溃循环时它们会把内部存储写满。新建日志一律经 `createRotatedLog`（`core/log/CrashHandler.kt`）：写完之后（写入中途失败也算）这一类只留 `MAX_LOGS_PER_KIND` 份，`.log` 与 `.json` 合并计数。

收集 logcat 时优先加 `--pid` 只取本进程的输出（API 24 起可用），否则盒子上其它应用刷出来的日志会把这一万行的名额占满；个别系统不认 `--pid`，输出为空时退回不过滤的命令。

#### 11.6.9 依赖升级受 minSdk 21 约束，lint 的 GradleDependency 不能照着升

2025.12 起的 AndroidX 新版本普遍把 minSdk 提到了 23（Compose 1.10+、DataStore 1.3、navigation 2.10 甚至 24），`com.google.android.material:material` 1.14.0、`androidx.hilt:hilt-navigation-compose` 1.3.0、`androidx.tv:*` 的 beta / 正式版、Media3 1.9.0 起同样如此。项目锁定 minSdk 21，所以每个库都有「仍支持 API 21 的最新版」这条上限，`gradle/libs.versions.toml` 里逐项注明了卡在哪个版本、为什么。lint 只会比较「有没有更新的版本」，对这些库报 GradleDependency 是预期内的。

manifest 合并器（`processDebugMainManifest`）一次只报第一个 minSdk 超标的库，逐个修会来回很多趟。一次性找全的办法：把候选版本的 AAR 从 `https://dl.google.com/dl/android/maven2/<group>/<artifact>/<version>/<artifact>-<version>.aar` 下下来读 `AndroidManifest.xml` 的 `minSdkVersion`，由新到旧取第一个 ≤ 21 的；Compose 看 `androidx.compose.ui:ui` 工件，BOM 本身不带 minSdk，要先从 BOM 的 pom 里查出 `ui` 的版本。真要跟进更新的 AndroidX，先决定是否放弃 Android 5 / 6 设备（改 `buildSrc` 的 `minSdk`），那是产品决策，不是顺手升级。

#### 11.6.10 盒子有人在看的时候怎么跑界面测试：副屏夹具

`app/src/androidTest/.../harness/SecondaryDisplay.kt` 把 `MainActivity` 起到一块虚拟副屏上（`DisplayManager.createVirtualDisplay` + `am start --display`），窗口标成不可聚焦，按键用 `activity.dispatchKeyEvent` 直接派发，截图从副屏的 `ImageReader` 取帧存到应用外部私有目录的 `harness/` 下。`SecondaryDisplayHarnessTest` 逐条验证这些承诺，再在那上面写用例。

它**只在 Android 10 起不碍事**。Android 9 的盒子（UGOOS AM6）上有两条硬限制，都来自框架：

- 窗口管理器找焦点窗口用的是全局的 `mService.mFocusedApp`，并按 display id 与候选窗口比较（`DisplayContent.mFindFocusedWindow`）：焦点应用在副屏期间，主屏上所有窗口都被判成「在焦点应用之下」，`mCurrentFocus` 变成 null，遥控器整个失效。Android 10 起输入焦点按显示设备划分，副屏窗口不可聚焦时主屏照常拿到按键。
- Android 9 同一时刻只有一个 resumed 的 Activity，副屏界面一起来，主屏上的应用就被暂停；Android 10 起多 resumed。

所以 Android 9 的盒子上这个夹具只适合没人在看的时候用；有人在看时用 Android 10 以上的设备或模拟器。两条相关断言用 `assumeTrue` 在 Android 9 上跳过，不是漏测。

几个踩过的点：

- 启动必须经 shell（`UiAutomation.executeShellCommand("am start --display …")`）。Android 10 起应用自己建的虚拟屏是「不受信任」的，应用把 Activity 起到上面需要 signature 级的 `ACTIVITY_EMBEDDING`；shell 持有 `INTERNAL_SYSTEM_WINDOW`，不受此限。Activity 仍然跑在被测进程里。
- `FLAG_NOT_FOCUSABLE` 要在 `onResume` 的生命周期回调里加：窗口是 `handleResumeActivity` 里才 `addView` 的，这时加还来得及。
- 窗口不可聚焦时 Compose 不会自动聚焦首个可聚焦项（那是窗口获得系统焦点时才做的），首页自己那次 `requestFocus` 又发得太早、被 `runCatching` 吞掉。夹具等不到自然焦点时，用 `requestFocus()` 逐个试带焦点语义的节点（里面混着 `focusGroup` 这种不可聚焦的容器，第一个不一定是真能接住焦点的）。
- Android 10 起 `ImageReader` 要用带 usage 的重载，同时带上 `USAGE_GPU_COLOR_OUTPUT` 与 `USAGE_CPU_READ_OFTEN`：SurfaceFlinger 是用 GPU 把副屏合成进这块缓冲的，不带 GPU 输出用途在 API 34 的模拟器上不出帧；不带 CPU 读用途则截图读像素时报 `lock buffer failed`。
- 经输入系统注入按键（`UiAutomation.injectInputEvent`）不要用 `sync=true`：焦点落不到任何窗口时事件永远收不到「已处理」，测试线程会卡到 keyDispatchingTimedOut。
- 插桩测试方法名不能带空格：minSdk 21 对应的旧 DEX 格式不允许，D8 会报 `Space characters in SimpleName`。用下划线；单测跑在 JVM 上不受此限。

#### 11.6.11 性能回归门禁：benchmark 模块 + Gradle Managed Device

`:benchmark` 是 `com.android.test` 模块（Macrobenchmark 1.5.0），被测项目是 `:app`，跑在 Gradle Managed Device `pixel2api34`（Pixel 2 / API 34 / aosp 镜像）上。CI 的 `benchmark` job 跑完把结果交给 `.github/scripts/benchmark_gate.py` 与 `.github/benchmark-baseline.json` 比对，超容差（25%）就红；PR 打 `skip-benchmark` 标签可以跳过。

```bash
# 本地跑（Apple Silicon 可以，镜像会自动下载到 ~/.android/avd/gradle-managed/）
./gradlew :benchmark:pixel2api34BenchmarkReleaseAndroidTest
# 只跑一个类
./gradlew :benchmark:pixel2api34BenchmarkReleaseAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=dev.frost819.newbv.benchmark.ScrollBenchmark
# Baseline Profile（CI 每周一在托管设备上重新生成，开 PR；见 regenerate.yml）
./gradlew :app:generateReleaseBaselineProfile
# 本地跑门禁脚本
python3 .github/scripts/benchmark_gate.py <结果目录> .github/benchmark-baseline.json --summary /tmp/summary.md
```

- **任务名**：Macrobenchmark 是 `:benchmark:<设备名>Benchmark<被测变体>AndroidTest`，Baseline Profile 是 `:benchmark:<设备名>NonMinified<被测变体>AndroidTest`；被测变体是 `release`（没建 `benchmark` 构建类型，它会和没签名的 `release` 配对）。`app/build.gradle.kts` 用 `beforeVariants` 关掉了 `nonMinifiedPreview` / `benchmarkPreview` 这两个合成变体
- **baselineprofile 插件的 DSL 两边不一样**：消费端（`app`）是 `baselineProfile { from(project(":benchmark")); saveInSrc = true; automaticGenerationDuringBuild = false; filter { include("release") } }`，生产端（`benchmark`）只有 `managedDevices += "pixel2api34"` 和 `useConnectedDevices = false`。AGP 9.1 的 GMD DSL 是 `testOptions.managedDevices.localDevices { create("pixel2api34") { … } }`
- **托管模拟器上 Perfetto 没数据**：`FrameTimingMetric`、`TraceSectionMetric` 在 GMD 上跑出来全是 0（aosp 镜像不出 atrace / FrameTimeline），别用。滚动基准改成每个迭代 `dumpsys gfxinfo reset` → 滚 12 次 → 把 `dumpsys gfxinfo` 原文存到 `additionalTestOutputDir`（`homeFeedScroll_iterNNN_gfxinfo.txt`），门禁脚本从里面读 jankyFramePercent / P50 / P90 / P95
- **模拟器要压掉 benchmark 的报错**：runner 参数 `androidx.benchmark.suppressErrors=EMULATOR`
- **`StartupTimingMetric` 会在 measure 块前杀进程**：Activity 必须在 measure 块里 `startActivityAndWait`，放到 `setupBlock` 里会报 "Unable to read any metrics"。`metrics` 不能为空（`IllegalArgumentException`），`warmupIterations` 这个参数 1.5 没有，用 `iterations` + `CompilationMode` 控制；`BaselineProfileMode` 是顶层常量，`UiDevice.pressDPadDown()` 的 P 是大写
- **门禁指标**：`coldStartupWithProfile/timeToInitialDisplayMs` 与 `homeFeedScroll/{jankyFramePercent,frameP50Ms,frameP90Ms,frameP95Ms}`（取各迭代中位数）；`coldStartupWithoutProfile` 只做参考不判定。基线为空时脚本只打印不判定，首次用 `workflow_dispatch` 跑 `regenerate.yml` 勾 `benchmark_baseline` 生成。托管机噪声大，容差别低于 0.2
- **`adb forward tcp:9958` 会劫持 `CastHttpServerTest` 的默认端口**，跑测试前 `adb forward --remove-all`；手动起的模拟器和 GMD 抢端口，GMD 跑之前先关掉手动起的那个
- **Baseline Profile 落在 `app/src/main/baseline-prof.txt`**（`saveInSrc`），CI 生成后开 PR，不直接推主干；CI 的 static job 另有一条核对 APK 里确实带了 `assets/dexopt/baseline.prof`

#### 11.6.12 debug 包的诊断：LeakCanary、StrictMode、Compose 编译器报告

- LeakCanary 是 `debugImplementation`（`libs.leakcanary`），装上 debug 包就在，不用配置
- StrictMode 在 `DebugDiagnostics.installStrictMode()`（`app/.../DebugDiagnostics.kt`），`BVApplication.onCreate` 里只在 `BuildConfig.DEBUG` 时装：线程策略 `detectAll()`，VM 策略只开泄漏类检测（activity 泄漏、Closable、Sqlite、file:// 暴露），两边都**只 `penaltyLog()`**——盒子上的调试包不能因为一条磁盘读就闪退。`StrictModeTest`（插桩）核对装上之后的策略字符串
- Compose 编译器报告：`./gradlew :app:compileDebugKotlin -PcomposeCompilerReports=true` 输出到 `app/build/compose-reports/`（`*-classes.txt` 看哪些类不稳定、`*-composables.csv` 看每个可组合项能否跳过 / 重启、`*-module.json` 给 CI 用）。各 Compose 模块（`app` / `core` / `danmaku` / `player`）的 `build.gradle.kts` 顶部各有一段同样的开关。CI 的 static job 加这个参数编译并上传 `compose-compiler-reports` 产物（存 14 天），只作排查用，不门禁
- 这段开关**不能放进 buildSrc**：buildSrc 里依赖 KGP 会把 Kotlin Gradle 插件带到根工程的 buildscript classpath 上，和 `plugins` 块的版本声明冲突（"plugin already on the classpath with an unknown version"）

#### 11.6.13 差量更新：bsdiff 包

更新器（`app/.../network/GithubApi.kt` 的 `downloadUpdate`）先在 release 资产里找 `newBV_<已装 versionCode>_to_<新 versionCode>.bsdiff`（`GithubReleaseExt.kt` 的 `releaseDelta`），有就只下这个差量包，在本地用纯 Kotlin 的 BSDIFF40 实现（`Bspatch.kt`，bzip2 段走 commons-compress 的 `BZip2CompressorInputStream`，分块读、越界即 `IllegalArgumentException`）打到已装 APK（`Context.installedApkFile()`）上，得到的新 APK 按**完整包的 sha256** 校验；任何一步失败都退回完整下载。多源回退逻辑不变，只是多了一个「源」。

- release workflow（`release.yml`）多了一步：`gh release download` 上一版的 APK，`apt-get install bsdiff` 后 `bsdiff` 出差量包，和完整包一起当资产发布；本机没装 `bsdiff`，这一步只在 CI 上验证过
- 差量包自身的完整性用 `verifyIntegrity(…, requireApkLike = false)`（它不是 zip），最终以完整包的 sha256 为准
- 坏的差量包（截断、控制块越界、校验和不符）在 `BspatchTest` 里都有用例：必须抛异常而不是产出半个 APK

---

### 11.7 Prefs 与 DataStore

#### 11.7.1 不要用 `dataStore.data.collect` 监听变化

**问题**：原版 BV 和早期 new BV 都在 `Prefs.init()` 中启动 `dataStore.data.collect { updateMemoryCache(it) }`，意图是让磁盘变化同步到内存。但这会引入竞态：

`PrefDelegate.setValue()` 逐字段异步写 DataStore。例如 `AuthData.saveToPrefs()` 连续写 9 个字段，`uid` 写完后 `collect` 触发，此时磁盘快照包含新 `uid` 但旧 `sessData`，`updateMemoryCache` 用这个不完整快照覆盖全部内存缓存，导致 `Prefs.sessData` 被旧值覆盖。

**解决方案**：去掉 `collect`。`PrefDelegate.setValue()` 已经先更新内存再异步写磁盘，内存永远比磁盘先更新。`init()` 只需 `runBlocking { dataStore.data.first() }` 做一次初始加载即可。

#### 11.7.2 Room @Update 必须有有效主键

**问题**：`UserEntity` 用自增 `id` 作主键。`addUser()` 构造 `UserEntity(id = null, ...)` 后调 `upsertUser()`，若用户已存在走 `userDao.update(user)` 分支，但 `user.id` 为 null，Room `@Update` 按主键匹配，静默失败。

**解决方案**：`upsertUser()` 从 DB 查出 existing entity（有有效 id），更新其字段后 `update(existing)`：

```kotlin
override suspend fun upsertUser(user: UserEntity) {
    val existing = userDao.findUserByUid(user.uid)
    if (existing != null) {
        existing.auth = user.auth
        userDao.update(existing)
    } else {
        userDao.insert(user)
    }
}
```

#### 11.7.3 B 站经验进度条计算

B 站 API `next_exp` 是"下一等级所需的经验值**门槛**"（不是剩余），`current_min` 是当前等级的起点。正确公式：

```kotlin
val progress = if (nextExp > currentMin) {
    ((exp - currentMin).toFloat() / (nextExp - currentMin).toFloat()).coerceIn(0f, 1f)
} else {
    1f  // Lv6 满级
}
```

`setCurrentUser()` 切换账号时必须先重置 level/exp/currentMin/nextExp 为 0，再调 `refreshUserInfo()` 从网络拉取新数据，否则 UI 会短暂显示旧用户等级。

#### 11.7.4 Prefs 的派生 Flow 不要写成每次访问都 `stateIn` 的 getter

**问题**：`Prefs.themeModeFlow` 原先是带 getter 的属性，每读一次就执行一遍 `map(...).stateIn(scope, SharingStarted.Eagerly, 初始值)`。

**后果**：
- `MainActivity` 每次重组都各建一条常驻 IO 线程的收集链，旧的永不释放
- 新建的 StateFlow 在首个值到达之前只能给出写死的初始值（`FollowSystem` / `2f`），和用户当前的设置无关，重组时可能闪一下错误的主题或缩放

**解决方案**：`MappedStateFlow`（`data/datastore/MappedStateFlow.kt`）——直接映射 PrefDelegate 的内存缓存，`value` 同步换算，`collect` 复用源流，不启动协程。派生 Flow 一律声明成只创建一次的 `val`。

测试清理：DataStore 的写入是异步的，删临时目录之前先 `Prefs.awaitPendingWrites()`，否则写入失败会以未捕获异常报到后面的测试里。

#### 11.7.5 偏好文件读不出、写不进都不能崩

盒子经常被直接断电，写了一半的偏好文件下次启动读不出来。三处各管一段，缺一不可：

- `createPrefsDataStore`（`data/datastore/PrefsDataStore.kt`）带 `ReplaceFileCorruptionHandler`：损坏的文件按空偏好替换。没有它，DataStore 会一直停在出错状态，设置永远存不上，用户只能清数据。
- `Prefs.init` 用 `onFailureExceptCancellation` 兜住首帧读取：别的读错误也按默认值继续启动。这里抛异常等于每次启动都崩。
- `Prefs` 的写入作用域带 `CoroutineExceptionHandler`：存储写满、文件系统只读时，写偏好抛出的 IOException 记一条警告，而不是作为未捕获异常让应用闪退。

用例在 `PrefsTest` 的「损坏与读写失败」一组。

#### 11.7.6 App 接口的 gRPC 通道不在主线程上建

`AccountRepositoryImpl.initFromPrefs` 跑在 Application 启动的主线程上，而建通道要加载 gRPC 的网络栈。冷启动由 `BVApplication` 在 IO 线程上建；登录、换号之后由 `AccountRepositoryImpl.connectChannel` 在 IO 线程上建，并且先建通道再更新账号状态——界面看到新账号时，通道已经换成新账号的。`syncToAuthRepository` 只写内存，不建通道。

#### 11.7.7 登录凭证落盘加密

`Prefs` 的 `sid` / `sessData` / `biliJct` / `accessToken` / `refreshToken` 用 `credential()` 委托（`data/datastore/Prefs.kt`），存取都经过 `CredentialCipher`（`data/security/CredentialCipher.kt`）：AES-256-GCM，密钥来自 AndroidKeyStore（别名 `newbv_credentials_v1`，`AndroidKeyStoreSecretKeySource`），落盘格式 `enc:v1:<base64 iv>:<base64 密文>`。账号表（Room）没动，仍是明文；范围就这五个 DataStore 字段。

- **明文兼容是靠前缀判定的**：没有 `enc:v1:` 前缀的值当明文原样读回，下次写入自动变密文——升级上来的用户不用重新登录，API 21–22（没有 KeyStore 的 AES）和 KeyStore 不可用时也走这条路退化成明文。`Prefs.init` 末尾的 `migratePlaintextCredentials` 把升级前落盘的明文在启动后异步改写成密文（拿密钥要碰 KeyStore，不放在主线程的 `init` 里做）
- **解不开的密文读成空串，不能抛**：密钥被清、备份恢复到别的设备、`enc:v1:` 后面的 base64 坏了——读凭证的地方在每次请求的拦截器里，抛就是每个请求都崩。空串等于未登录，用户重新扫码即可
- **密钥只取一次、解密结果按密文缓存**：`Prefs.sessData` 每个 HTTP 请求都要读，不能每次都做一遍 GCM。密文只在写入时变，缓存一条就够
- **加密时 IV 必须由 KeyStore 生成**：`AndroidKeyStore` 的密钥默认 `setRandomizedEncryptionRequired(true)`，`cipher.init(ENCRYPT_MODE, key, 自己的 GCMParameterSpec)` 会抛 `InvalidAlgorithmParameterException: Caller-provided IV not permitted`。要 `init(ENCRYPT_MODE, key)` 不传 IV，再从 `cipher.iv` 取出来落盘；解密时把 IV 传回去是允许的。第一版就是自己生成 IV 传进去，JVM 单测全绿（普通 AES 密钥允许传 IV），真机上登录即崩（2026-12-15，UGOOS AM6 / Android 9）
- **`encrypt` 不抛异常**：写凭证的 `PrefDelegate.setValue` 在主线程上，加密失败只记警告、按明文落盘
- Base64 用 Kotlin 的 `kotlin.io.encoding.Base64`，不是 `android.util.Base64`（后者在 JVM 单测里是 stub）
- 「凭证不进备份」（§11.6.7）与加密是配套的：加密解决「落盘可读」，备份规则解决「被带到别的设备」——AndroidKeyStore 的密钥不随备份走，备份里的密文恢复出来也解不开，所以两者缺一不可。用例在 `CredentialCipherTest` 与 `PrefsTest` 末尾「凭证加密」一组（JVM 密钥）；KeyStore 那一侧由插桩测试 `data/src/androidTest/.../CredentialCipherKeyStoreTest` 在真机上验证，改这段代码必须在盒子上跑它：
  `ANDROID_ADB_SERVER_PORT=5038 ./gradlew :data:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.frost819.newbv.data.security.CredentialCipherKeyStoreTest`

#### 11.7.8 新加偏好要归类：沾账号和设备的用 `localOnlyPref`

`Prefs.exportSettings()` 把全部偏好写进备份文件（`data/datastore/SettingsBackup.kt`，文件格式见 `block.md` §11.21.2），靠「哪些键不进备份」把登录凭证、账号标识和本机身份挡在外面：

- `Prefs` 里普通的 `pref(...)` 默认**进备份**；登录凭证（`credential()`，本身就是 `localOnlyPref`）、账号标识（`isLogin` / `uid` / `uidCkMd5` / `tokenExpiredDate`）、设备身份（`buvid` / `buvid3` / `buvid3FromSpi` / `deviceCookies` / `castDeviceUuid`）和 `blockedUsers` 用 `localOnlyPref(...)` 声明
- 导入时这些键即使出现在文件里也不认（`Prefs.importSettings` 再过滤一遍），所以手改过的备份塞不进别人的凭证
- **新加的偏好只要换了设备就没意义、或者泄露了有后果，就必须用 `localOnlyPref`**。`PrefsBackupTest` 里有一条用例核对 `PrefKeys` 的每个键不是在导出里、就是在 `localOnlyKeys` 里，漏归类会直接红——但用普通的 `pref` 声明一个凭证它拦不住，靠的是声明处的约定：写凭证时照着旁边那几行抄
- 值的持久化类型只能是 Boolean / Int / Long / Float / String（现有的都是），别的类型导出时会被跳过
- 枚举位掩码存成 Int（如 `sponsorBlockCategoryMask`，空降助手勾了哪些类别）：每一位对应 `bili-api` 里那个枚举的序号，**枚举不能重排**，新值只能追加在末尾，否则用户存的偏好（连同备份文件带到别的设备上的）就对不上了；读写用 `SponsorCategory.fromMask` / `category.mask`，别手写 `1 shl n`

#### 11.7.9 登录凭证自动续期：只有 Web 扫码登录的 Cookie 能续

`BVApplication` 启动 15 秒后调一次 `AccountRepositoryImpl.renewCredentials()`，之后每 24 小时一次，在 IO 线程上跑。
它不会抛异常（循环在应用进程里一直活着，抛出来就是整个应用退），结果有四种：不用做、已续期、续期失败、快到期。
只有后两种会提示用户，而且只在启动后的第一次检查时弹 Toast——之后每天查的时候应用多半在后台，Toast 会盖在别的应用上面。

- **能续的只有 Web 扫码登录的 Cookie**，按社区文档「Web 端 Cookie 刷新」走四步：`cookie/info`（要不要刷）→
  取对应页面里的实时刷新口令 → `cookie/refresh`（换新 Cookie）→ `confirm/refresh`（让旧的作废）。
  要不要刷由服务端说，本机只负责照做
- **Web 扫码登录的 `data.refresh_token` 是 Cookie 的刷新口令**（网页上存在 localStorage 的 `ac_time_value` 里），
  原先 `checkWebQrLoginState` 把它丢掉了，现在存进 `AuthData.refreshToken`。这个功能上线之前做的 Web 登录没有它，
  续不了，只能到期提醒；重新扫一次码就好
- **TV 扫码登录的 access_token 续不了**：它的 `refresh_token` 是 App 的，2026-12-16 查了社区分支的全部登录文档，
  没有对应的刷新接口，凭证固定 180 天。不要拿 Web 的流程去套，也不要试没文档的接口——弄错了是把用户的登录态弄失效。
  这种账号从到期前 14 天起提醒重新登录
- **先存再确认**：`confirm/refresh` 之后旧 Cookie 作废，而新 Cookie 这时候还只在内存里。所以拿到新 Cookie 先写进
  Room、Prefs 和请求层，再去确认；确认失败不算续期失败（新 Cookie 能用，旧的只是没被作废）。存之前核对账号
  还是同一个：等响应的这段时间里用户可能已经退出或切换了账号，新 Cookie 是上一个账号的
- 换到新 Cookie 之前失败（口令对不上 86095、超时）不影响旧 Cookie——服务端没收到确认，旧的还能用
- **`getResponseData()` 只看业务码**：被拒绝的响应里没有新 Cookie，`renewWebCookie` 要先 `getResponseData()`
  再解析 Cookie，反过来会把「被拒绝」盖成「Cookie 缺字段」的 `IllegalArgumentException`
- `correspondPath` 是 RSA-OAEP（SHA-256，MGF1 也是 SHA-256）加密 `refresh_<毫秒时间戳>` 再转小写十六进制。
  `Cipher.getInstance("RSA/ECB/OAEPPadding")` 之后**必须显式传 `OAEPParameterSpec`**，有的实现默认 MGF1 用 SHA-1。
  解公钥用 okio 的 `decodeBase64()`：文档示例里的 `java.util.Base64` 要 API 26。测试里拿自己生成的密钥对
  解回去验证参数（`CorrespondPathTest`），B 站那把公钥只有公钥一半，解不开
- 这条流程**没有在真实账号上跑通过**（2026-12-16）：续期会消耗刷新口令，得用户同意才能拿登录着的账号试。
  单测覆盖的是每一步的接线（`LoginRepositoryUnitTest`、`AccountRepositoryImplTest` 的「凭证自动续期」一组）
