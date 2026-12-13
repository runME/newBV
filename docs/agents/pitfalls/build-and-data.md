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
