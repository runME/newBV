# AGENTS.md — new BV 开发指南

> 本文档是 new BV 项目的 AI 协作开发规范，所有贡献者（含 AI Agent）必须遵守。
> 配套资料：[BV 原版源码](https://github.com/aaa1115910/bv) | [B 站 API 文档](https://github.com/SocialSisterYi/bilibili-API-collect)（都不在本仓库内，见 §1.2）
>
> 本文件只放每次开工都用得上的规范，篇幅控制在自动加载预算之内；细节按主题拆成 `docs/agents/` 下的分册，
> 章节号与拆分前一致。动到对应领域之前先把分册读一遍——那些坑都是真踩过的。

---

## 分册导航（动到对应领域之前必读）

| 分册 | 包含章节 | 什么时候必读 |
|---|---|---|
| [`docs/agents/api.md`](docs/agents/api.md) | §4 接口开发规范、§11.15 B 站业务上的隐性约束 | 新增、迁移、排查 B 站接口 |
| [`docs/agents/pitfalls/bili-api.md`](docs/agents/pitfalls/bili-api.md) | §11.8 B 站接口与风控 | 请求被风控、接口表现与文档不一致 |
| [`docs/agents/testing.md`](docs/agents/testing.md) | §5 测试规范（全文）、§11.5 测试踩坑、§11.9 bili-api 集成测试与单元测试分离 | 写测试、跑测试、测试挂了 |
| [`docs/agents/patterns.md`](docs/agents/patterns.md) | §8 常见模式参考 | 写 ViewModel / Repository |
| [`docs/agents/pitfalls/ui.md`](docs/agents/pitfalls/ui.md) | §11.1 Android TV 适配、§11.2 Compose TV 焦点管理、§11.3 StateFlow 与 Compose、§11.11 TV Material3 触屏适配、§11.14 主题与背景、§11.17 图片按显示尺寸向 CDN 请求 | 改任何界面 |
| [`docs/agents/pitfalls/player.md`](docs/agents/pitfalls/player.md) | §11.10 播放器多 ViewModel 协调与切集时序、§11.12 直播播放器与弹幕 WebSocket、§11.16 Media3 视频效果、§11.19 跳过片头片尾 / 定时关闭 / 长按倍速 / AI 总结 / 播放全部 / 空降助手 | 改播放器、直播、画质增强 |
| [`docs/agents/pitfalls/danmaku.md`](docs/agents/pitfalls/danmaku.md) | §11.13 弹幕分段加载与引擎收编、高能进度条 | 改弹幕 |
| [`docs/agents/pitfalls/cast.md`](docs/agents/pitfalls/cast.md) | §11.18 投屏接收端（SSDP + NVA） | 改投屏、局域网发现、`app/network/cast/` |
| [`docs/agents/pitfalls/block.md`](docs/agents/pitfalls/block.md) | §11.21 用户黑名单与备份（设置 + 黑名单 + 弹幕规则的导出 / 导入） | 改屏蔽、黑名单、备份文件、`app/data/BlockRepository.kt` |
| [`docs/agents/pitfalls/diagnostics.md`](docs/agents/pitfalls/diagnostics.md) | §11.22 诊断包一键导出、§11.23 手机辅助输入 | 改诊断包（`app/.../diagnostics/`）、局域网页面的路由（`app/network/HttpServer.kt`、`RemoteInput.kt`） |
| [`docs/agents/pitfalls/build-and-data.md`](docs/agents/pitfalls/build-and-data.md) | §11.4 第三方库迁移注意事项、§11.6 构建与部署、§11.7 Prefs 与 DataStore（含新加偏好怎么归类） | 动依赖、构建配置、数据存储、往 `Prefs` 加偏好项 |

---

## 1. 项目认知

### 1.1 项目定位

new BV 是基于 [BV](https://github.com/aaa1115910/bv)（源码不在本仓库内）重构的哔哩哔哩第三方 Android TV 客户端。**不是 1:1 复刻**，而是架构重构 + 功能增强。

### 1.2 必读文档

开工前**必须**阅读以下文档：

| 文档 | 位置 | 用途 |
|---|---|---|
| 本文件 | `AGENTS.md` | 开发规范、测试策略、代码风格 |
| BV 源码 | <https://github.com/aaa1115910/bv>（**不在本仓库内**） | 参考实现（接口写法、数据模型、播放器逻辑） |
| B 站 API 文档 | <https://github.com/SocialSisterYi/bilibili-API-collect> 的 `docs/` 目录（**不在本仓库内**） | 接口字段定义与参数说明 |

> 仓库里的 `docs/` 只放本指南的分册（`docs/agents/`），没有 `bv/` 目录：PRD、开发计划与 API 文档的离线副本都不随仓库分发，不要在仓库里找它们。
> 需要对照时直接看上面的链接，或把它们克隆到仓库之外。下文表格与 §4 里的 `bv/...` 路径均相对 BV 原版仓库，
> 单独写的 `docs/xxx.md` 均相对 bilibili-API-collect 仓库的 `docs/` 目录（本仓库的分册都带 `agents/` 前缀）。需求以现有代码、测试与 issue 为准。

### 1.3 关键架构决策（不可违背）

| 决策 | 说明 |
|---|---|
| 单 Activity + Navigation-Compose | 禁止新增 Activity（除系统必需） |
| Hilt DI | 禁止使用 Koin 或手动 `object` 单例做 DI |
| 仅 Media3 播放器 | 不接入 VLC，播放器抽象支持 VOD + Live |
| 代理功能完全删除 | 不引入任何代理/ProxyArea/Ali CDN 逻辑 |
| 无 Firebase | 崩溃监控用本地 + 可选自建上报 |
| minSdk 21 | 不允许使用仅 API 22+ 的 API 而不做兼容 |
| Kotlin 2.4.10 / KSP 2.3.10 / Java 17 | 版本锁定，不擅自升级 |

### 1.4 模块结构

```
newBV/
├── app/                    # 主应用（UI、ViewModel、Navigation）
├── core/                   # 通用工具、主题、焦点/触屏交互抽象、日志基础设施（不依赖其它模块）
├── data/                   # Room、DataStore（Prefs）
├── bili-api/               # B 站 HTTP + gRPC 接口封装（纯 JVM，依赖不了 Android 模块）
├── bili-api-grpc/          # Protobuf 定义与生成代码
├── bili-subtitle/          # 字幕解析
├── player/                 # 播放器引擎抽象 + Media3（ExoPlayer）实现
├── danmaku/                # 弹幕渲染封装
└── danmaku-engine/         # 收编的弹幕引擎源码（见 §11.13.2）
```

依赖方向：`app →` 其余全部模块；`data / player / danmaku → bili-api`；`danmaku → danmaku-engine`；`bili-api → bili-api-grpc`。
`core` 与 `bili-api` 互不可见（一个是 Android 库，一个是纯 JVM 模块），两边共用的工具（如 `onFailureExceptCancellation`）各留一份同义实现。

---

## 2. 构建与命令

### 2.1 环境要求

- JDK 17（需设置 `JAVA_HOME` 环境变量指向 JDK 17 安装路径）
- Android SDK（compileSdk 36）
- Kotlin 2.4.10（由 Gradle 自动下载）

#### JDK 配置

项目需要 JDK 17，确保 `JAVA_HOME` 已正确设置：

```bash
# 验证
java -version  # 应显示 17.x
# 注意：用更新的 JDK（如 25）跑测试时 MockK 的 mockkObject 会静默失效（见 docs/agents/testing.md §11.5.21），
# bili-api 会一下子挂几十个用例；先 export JAVA_HOME 指向 JDK 17 再跑

# 若系统无默认 Java，手动指定（示例）
export JAVA_HOME="/path/to/jdk-17"
```

#### 网络代理（可选）

若开发环境需要代理（如访问 Maven 仓库慢），可通过以下方式配置（**不要**将代理写入项目的 `gradle.properties`，因它是环境特定的）：

```bash
# 方式 1：环境变量（推荐，不影响提交的配置文件）
export https_proxy=http://127.0.0.1:7890
export http_proxy=http://127.0.0.1:7890
./gradlew assembleDebug

# 方式 2：用户级 Gradle 配置（~/.gradle/gradle.properties，不提交到项目）
# systemProp.https.proxyHost=127.0.0.1
# systemProp.https.proxyPort=7890
# systemProp.http.proxyHost=127.0.0.1
# systemProp.http.proxyPort=7890
```

### 2.2 常用命令

```bash
# 构建
./gradlew assembleDebug
./gradlew assemblePreview    # 真机测试用：与 release 相同的混淆和资源压缩，见 §11.6.6

# 运行所有单元测试
./gradlew test

# 运行指定模块测试
./gradlew :bili-api:test
./gradlew :app:testDebugUnitTest

# 运行插桩测试（需连接设备/模拟器）
./gradlew connectedAndroidTest
./gradlew :app:connectedDebugAndroidTest

# 生成测试覆盖率报告（JaCoCo）
./gradlew test jacocoAggregatedReport                    # 聚合所有模块
./gradlew :bili-api:jacocoTestReport                     # JVM 模块
./gradlew :app:createDebugJacocoReport                  # Android 模块

# 代码检查
./gradlew ktlintCheck
./gradlew detekt

# 依赖版本检查
./gradlew dependencyUpdates

# 性能基准（Macrobenchmark + Gradle Managed Device，CI 的回归门禁用同一套，见 docs/agents/pitfalls/build-and-data.md §11.6.11）
./gradlew :benchmark:pixel2api34BenchmarkReleaseAndroidTest
./gradlew :app:generateReleaseBaselineProfile

# Compose 编译器报告（类稳定性 / 重组统计）到 <模块>/build/compose-reports/
./gradlew :app:compileDebugKotlin -PcomposeCompilerReports=true
```

### 2.3 测试凭证配置

接口集成测试需要 B 站账号凭证，配置在 `local.properties`（**不要提交到 git**）：

```properties
sdk.dir=/path/to/Android/Sdk
# 测试用 B 站账号凭证（从浏览器登录后获取）
test.sessdata=你的SESSDATA
test.bili_jct=你的bili_jct
test.uid=你的uid
test.access_token=你的access_token
test.buvid=你的buvid
# 测试用视频（避免使用热门视频，防止数据变更）
test.video.aid=993403941
test.video.cid=1051761130
test.live.roomid=21452505
```

`local.properties` 模板见 `local.properties.template`（应提交到 git）。

---

## 3. 代码规范

### 3.1 规范注释（强制）

**所有公开 API 必须有 KDoc 注释**。这是强制要求，PR 无注释将拒绝合并。

#### 3.1.1 KDoc 格式

```kotlin
/**
 * 视频播放器 ViewModel。
 *
 * 负责管理播放状态、弹幕、字幕、画质切换等播放器核心逻辑。
 * 不负责 UI 渲染，通过 [StateFlow] 暴露状态给 Compose。
 *
 * @param videoPlayRepository 播放数据仓库
 * @param savedStateHandle Navigation 传递的参数
 *
 * @see PlayerUiState
 * @see VideoPlayerController
 */
@HiltViewModel
class PlayerViewModel @Inject constructor(
    private val videoPlayRepository: VideoPlayRepository,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    /**
     * 当前播放位置（毫秒）。
     * 高频更新（每 100ms），UI 通过 [collectAsStateWithLifecycle] 观察。
     */
    val currentPosition: StateFlow<Long> = _currentPosition.asStateFlow()

    /**
     * 跳转到指定位置。
     *
     * @param positionMs 目标位置（毫秒），会自动 clamp 到 [0, duration]
     * @throws IllegalStateException 如果播放器未初始化
     */
    fun seekTo(positionMs: Long) {
        // 实现细节注释：解释为什么需要 clamp
        val clamped = positionMs.coerceIn(0L, duration.value)
        ...
    }
}
```

#### 3.1.2 注释规则

| 元素 | 注释要求 |
|---|---|
| 公开类/接口 | **必须** KDoc，说明职责 |
| 公开函数/属性 | **必须** KDoc，说明用途、参数、返回值、异常 |
| 私有函数 | 复杂逻辑**必须**注释，简单 getter/setter 可省略 |
| 复杂逻辑块 | **必须**行内注释解释 why（不是 what） |
| TODO | 用 `// TODO(原因)` 格式，关联 issue |
| FIXME | 用 `// FIXME(原因)` 格式，表示有 bug 待修 |

#### 3.1.3 禁止的注释

```kotlin
// ❌ 禁止：无意义的注释
val count = items.size // 获取大小

// ❌ 禁止：注释说谎
val speed = 1.0 // 2倍速

// ❌ 禁止：注释掉的代码（用 git 管理历史）
// val oldSpeed = 0.5

// ✅ 正确：解释 why
// DASH 流视频与音频分离，需要 MergingMediaSource 合并
val mediaSource = MergingMediaSource(videoSource, audioSource)
```

### 3.2 命名规范

| 类型 | 规范 | 示例 |
|---|---|---|
| 类/接口 | PascalCase | `VideoPlayerViewModel` |
| 函数/变量 | camelCase | `seekToPosition` |
| 常量 | SCREAMING_SNAKE_CASE | `MAX_RETRY_COUNT` |
| 包名 | 全小写 | `dev.frost819.newbv.player` |
| Composable | PascalCase | `VideoPlayerScreen` |
| 枚举值 | PascalCase | `R1080P`, `ApiType.Web` |
| 资源 ID | snake_case | `video_player_menu` |

### 3.3 包结构

```
dev.frost819.newbv/
├── app/               # Application 类
├── data/              # 数据层
│   ├── db/            # Room 实体与 DAO
│   ├── datastore/     # DataStore 偏好
│   └── repository/    # Repository 实现
├── di/                # Hilt 模块
├── network/           # 网络相关（HTTP 服务器、日志上报）
├── player/            # 播放器 UI 与 ViewModel
├── ui/
│   ├── theme/         # 主题、颜色、字体
│   ├── component/     # 通用 Composable
│   ├── navigation/    # Navigation 路由定义
│   └── screen/        # 各功能页面
│       ├── home/
│       ├── player/
│       ├── detail/
│       ├── search/
│       ├── live/
│       └── settings/
└── util/              # 工具类
```

### 3.4 Kotlin 风格

- 使用 `data class` 表示纯数据模型
- 使用 `sealed class` / `sealed interface` 表示有限状态机
- 优先 `val` 不可变，必要时 `var` 但需说明原因
- 协程：`viewModelScope` / `Lifecycle.repeatOnLifecycle`
- Compose：`StateFlow.collectAsStateWithLifecycle()`
- 避免 `!!`，用 `?.` + elvis 或 `requireNotNull`
- 避免 `lateinit var`，用 `by lazy` 或构造注入

### 3.5 日志规范

| 场景 | 用法 |
|---|---|
| Android 模块（`app` 等） | `Loggers.get(tag)`（`core/log/Logger.kt`），按级别调用 `debug { }` / `info { }` / `warn { }` / `error { }` |
| `bili-api`（纯 JVM） | `BiliLogger.debug { }` / `info { }` / `warn { }` / `error { }`（`util/BiliLogger.kt`） |

- **禁止** `println` / `printStackTrace`：它们绕过级别过滤，Release 包也会输出
- **日志里不许出现登录凭证**（SESSDATA、access_token、bili_jct）与完整的响应体。logcat 会被崩溃日志和手动日志采集，并可能上传到用户配置的服务器。登录接口的响应只记业务码
- Release 包丢弃 Debug 级别（`BVApplication` 启动时设置 `BiliLogger.minLevel`）。逐请求的签名 URL 带着搜索词、视频号，属于 Debug 级
- 消息一律写成 lambda（`logger.info { "..." }`）：级别被过滤时不会去拼接字符串
- 超长消息交给 `Loggers.println`：它按 UTF-8 字节上限分段，不会被 Logcat 截掉尾部

---

## 5. 测试规范（红线）

完整规范——测试依赖的版本、单测与插桩测试的写法示例、JaCoCo 与覆盖率目标表——在
[docs/agents/testing.md](docs/agents/testing.md) 的 §5，写测试前读一遍。下面几条任何时候都不能破：

- **所有新增代码必须有对应测试**，覆盖率目标 ≥ 80%（各模块目标见 §5.5.2；`./gradlew test jacocoAggregatedReport`）
- 单元测试用 JUnit 5 + MockK + Turbine + Truth；插桩测试用 AndroidJUnit4 + Compose Test；纯函数（编码转换、签名、解析器）另加 Kotest 属性测试 / fuzz，坏数据不崩（docs/agents/testing.md §5.6）
- 测试命名用反引号描述行为，结构按 Given / When / Then；每个测试相互独立，`@BeforeEach` 初始化，不依赖测试顺序
- 断言用 Truth（`assertThat`）或 kotlin-test，不用 JUnit `assertEquals`；协程用 `runTest`，`StateFlow` / `SharedFlow` 用 Turbine
- 每个公开函数至少 1 个正常 + 1 个异常 case
- PR 合并前必须通过 `./gradlew test` + `ktlintCheck` + `detekt`；插桩测试在 CI 上用模拟器运行（可选），本地开发必须跑

---

## 6. 架构规范

### 6.1 单向数据流（UDF）

```
UI Event → ViewModel → Repository → Data Source
                ↓
           StateFlow ←←←←←←←←←←←←
                ↓
              Composable
```

- **UI 只发事件，不直接调 Repository**
- **ViewModel 只管状态，不直接操作 UI**
- **Repository 是唯一数据出口**（聚合 Room + DataStore + API）
- **状态用 StateFlow**，事件用 SharedFlow（一次性）

### 6.2 Navigation 路由

用类型安全路由（`@Serializable`），禁止字符串拼接 URL：

```kotlin
// ✅ 正确
@Serializable
data class VideoDetailRoute(val aid: Long, val epid: Long? = null)

navController.navigate(VideoDetailRoute(aid = 12345))

// ❌ 错误
navController.navigate("videoDetail/12345")
```

### 6.3 Hilt DI

```kotlin
// Module
@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
    @Provides
    @Singleton
    fun provideBiliHttpApi(): BiliHttpApi = BiliHttpApi
}

// ViewModel
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val recommendRepository: RecommendRepository
) : ViewModel() { ... }

// Composable 中获取
@Composable
fun HomeScreen(viewModel: HomeViewModel = hiltViewModel()) { ... }
```

### 6.4 错误处理

#### 6.4.1 ViewModel 层：超时 + 错误统一处理

所有涉及网络资源加载的 ViewModel **必须**遵循以下模式：

1. **超时保护**：用 `withTimeout(10_000L)` 包裹网络请求，防止无限 loading
2. **错误状态**：UiState 中为每个加载源添加 `xxxError: Boolean` 字段
3. **CancellationException 陷阱**：`runCatching` 会连 `CancellationException` 一起捕获。`withTimeout` 超时抛出的 `TimeoutCancellationException` 是取消异常的子类，但它是业务失败；普通协程取消（如 ViewModel cleared）则**必须原样抛出**，否则会破坏协程取消机制，还会把正常的页面销毁记成加载失败。失败分支一律用 `onFailureExceptCancellation`（`core/util/CoroutineExt.kt`；`bili-api` 里有同名的 internal 版本）：普通取消原样抛出，超时取消与其余异常才交给回调。**不要**手写 `is CancellationException` 判断，也**不要**用裸的 `onFailure`、`getOrNull()`、`getOrDefault()` 包挂起调用
4. **刷新清除错误**：`refreshXxx()` 必须清除对应 error 字段

```kotlin
companion object {
    private const val LOAD_TIMEOUT_MS = 10_000L
}

fun loadRecommend() {
    viewModelScope.launch {
        if (_uiState.value.recommendLoading) return@launch

        _uiState.update { it.copy(recommendLoading = true, recommendError = false) }

        runCatching {
            withTimeout(LOAD_TIMEOUT_MS) {
                // 网络请求逻辑
            }
        }.onFailureExceptCancellation { error ->
            logger.error(error) { "Failed to load" }
            _uiState.update { it.copy(recommendError = true) }
        }

        _uiState.update { it.copy(recommendLoading = false) }
    }
}

fun refreshRecommend() {
    recommendNextPage = RecommendPage()
    _uiState.update {
        it.copy(recommendItems = emptyList(), recommendHasMore = true, recommendError = false)
    }
    loadRecommend()
}
```

#### 6.4.2 UI 层：ListFooterTip 统一提示组件

所有分页列表页底部**必须**使用 `ListFooterTip` 组件，统一 loading/error/no-more 三态显示，并**必须**传入 `onRetry`：

```kotlin
item(span = { GridItemSpan(maxLineSpan) }) {
    ListFooterTip(
        isLoading = state.recommendLoading,
        isError = state.recommendError,
        hasMore = state.recommendHasMore,
        itemsIsEmpty = state.recommendItems.isEmpty(),
        onRetry = { viewModel.loadRecommend() },
    )
}
```

状态优先级：`loading > error > noMore`（空列表不显示"没有更多"）。

错误态在文本下方居中显示统一的 `RetryButton`（`ui/component/RetryButton.kt`，与详情页错误页、播放器错误覆盖层同一套样式）。
`onRetry = null` 时退回"只有文本"，仅供预览/非分页场景使用——分页信息流不允许省略，因为「滚动重试」在错误态并不会重新触发（`distinctUntilChanged` 后 lastVisibleIndex 不再变化）。

#### 6.4.3 过期响应：取消旧请求 + 代次校验

用户可以快速连续触发同一类请求（逐字符的搜索建议、切 Tab、切画质、切集），响应的先后顺序不受控，迟到的旧响应会把新状态覆盖掉。**发起新一轮请求时必须作废上一轮**，两步都要做：

1. 取消上一轮的 `Job`
2. 给每轮请求一个递增的代次（`generation`），协程启动时记住自己的代次；**写状态的三处**（成功、失败、清理 loading）都要先核对代次没变

只做第 1 步不够：请求在被取消后仍然返回时（不可取消的调用段），没有代次校验照样覆盖。参考 `LivePlayerViewModel.loadLiveInternal`、`SearchResultViewModel.loadMore`；回归测试的写法见 §11.5.5、§11.5.6。

#### 6.4.4 写操作防重复提交：launchSingleFlight

遥控器上连按确认键（或长按触发按键重复）时，同一个写操作会在上一次请求返回前被再次触发。「读当前状态 → 发请求 → 成功后取反」的操作第二次读到的是旧状态，结果是投币投两遍、追番/关注的状态与服务端对不上。

投币、点赞、收藏、关注、三连等写操作一律用 `launchSingleFlight(guard, key) { ... }`（`viewmodel/common/SingleFlightGuard.kt`）：同一个 key 进行中时忽略新的调用，协程结束（成功、失败、超时、取消）自动放行下一次。

### 6.5 ViewModel 拆分原则

- 单一职责，按功能边界拆分，不单纯以行数作为拆分依据
- 私有 UI 状态/行模型等应就近放在所属模块文件内，不为其单独建文件
- 原版 `VideoPlayerV3ViewModel`（1417 行）拆分为：
  - `PlayerViewModel`（播放控制、状态）
  - `PlayerMenuViewModel`（设置菜单）
  - `DanmakuViewModel`（弹幕）
  - `SubtitleViewModel`（字幕）
  - `VideoListViewModel`（分集列表）
- ViewModel 间通过 `SharedFlow` 通信

#### 6.4.5 可重触发的请求：用 `LatestRequest`

§6.4.3 的两步——取消上一个 `Job`、按代次核对——有现成的 `LatestRequest`（`app/viewmodel/common/LatestRequest.kt`）。`restart(scope) { generation -> … }` 取消上一轮并给出新代次；写状态的三处先 `isCurrent(generation)`；`cancel()` 取消当前这一轮，并让在途的结果作废。首页、个人页、番剧详情、UP 主页都是这么用的，不要各自再手写一遍 `Job` 加计数器。

- 它只表达「只要最新一轮」。几次请求之间没有先后关系、结果都要保留的，另起协程、各用各的 `Job`。
- `restart` 用的是普通 `launch`，协程体要到下一次调度才运行。必须在调用线程上立刻生效的状态（如防重入的 `loading = true`）写在 `restart` 之前。

#### 6.4.6 播放意图

点播与直播的 ViewModel 都自己维护 `playbackWanted`（§11.10.11），不从 `player.isPlaying` 反推。加载期间按过暂停，流就绪后只能停在首帧；出错之后按播放键是「重新来一次」，不是没有反应。

---

## 7. Git 规范

### 7.1 分支策略

日常开发**直接在 `main` 上提交**（`main` 即开发主干，无独立 `dev` 分支）；发布从 `main` 打 tag。

| 分支 | 用途 |
|---|---|
| `main` | 开发主干 + 发布分支（日常提交目标） |
| `feature/{描述}` | 功能分支（可选，大改动隔离时使用，如 `feature/live-player`） |
| `fix/{描述}` | 修复分支（可选） |
| `test/{描述}` | 测试分支（可选） |

### 7.2 提交信息

格式：`<type>(<scope>): <description>`

| type | 含义 |
|---|---|
| feat | 新功能 |
| fix | 修复 bug |
| test | 新增/修改测试 |
| refactor | 重构（不改功能） |
| docs | 文档 |
| chore | 构建/工具 |
| style | 格式（不改逻辑） |

示例：
```
feat(player): 直播流播放支持
fix(danmaku): 修复 seek 后弹幕不同步
test(bili-api): 补全 VideoPlayRepository 单测
```

### 7.3 PR 规范

- 一个 PR 一个功能点，不混合多个无关改动
- PR 描述说明：做了什么、为什么、如何测试
- 必须通过 `./gradlew test` + `ktlintCheck` + `detekt`
- 必须包含对应测试（新增功能无测试拒绝合并）

### 7.4 与上游同步

`runME` 靠定期合并上游 [Frost819/newBV](https://github.com/Frost819/newBV) 的 `main` 跟进改动。**上游维护者为先**：同一个问题上游修过，就用上游的实现，本分支只保留在上游之上多出来的东西。本分支自己另写一套，不只是多一处每次同步都要手工处理的冲突——上游之后的修复也合不进来。

- **同一个问题两边各修过一次的**：换成上游的实现，本分支那一套删掉。合并时遇到这种冲突，不要两边都留着。例：#356（更新日志看不到全文），本分支先写了逐行聚焦的 `ReleaseNotes`，上游随后加了 `ScrollableText`，现在用的是后者
- **本分支的补充写在上游的代码之外**：补充的用例追加在测试文件末尾，不改上游已有的用例；与上游那次改动无关的改进（日志、取消处理、不用 `!!`）照常保留
- **上游的文件不因为本分支用不到就删**：删掉之后上游每改一次它，同步时就多一对 modify/delete 冲突；上游在别处开始用它时，合并完还会编译不过
- **上游改的是本指南时**：本指南已拆成分册（见「分册导航」）。上游对 `AGENTS.md` 的改动按标题合入对应分册，章节号不变；上游新增的整节放进主题最接近的分册，并在根文件的「分册导航」里登记

---

## 9. 禁止事项

| 禁止 | 原因 |
|---|---|
| 引入 Firebase / Google Services | 国内不可用 |
| 引入代理相关代码 | PRD 决策完全删除 |
| 引入 VLC | PRD 决策仅 Media3 |
| 使用 Koin | PRD 决策用 Hilt |
| 新增 Activity | PRD 决策单 Activity |
| 提交 `local.properties` | 含敏感凭证 |
| 提交 `google-services.json` | 不再使用 |
| 使用 `!!` 强制非空 | 易 NPE |
| 使用 `lateinit var`（除 Hilt 注入） | 易未初始化崩溃 |
| 注释掉的代码提交 | 用 git 管理历史 |
| 无注释的公开 API | 强制要求 KDoc |
| 无测试的新功能 | 强制要求测试 |

---

## 10. 参考资源

- [BV 原版源码](https://github.com/aaa1115910/bv) — 接口实现、数据模型、播放器逻辑参考（不在本仓库内）
- [B 站 API 文档](https://github.com/SocialSisterYi/bilibili-API-collect) — 接口字段与参数（不在本仓库内）
- [Jetpack Compose for TV](https://developer.android.com/training/tv/compose)
- [Navigation-Compose](https://developer.android.com/guide/navigation)
- [Hilt](https://dagger.dev/hilt/)
- [Media3](https://developer.android.com/media/media3)
- [MockK](https://mockk.io/)
- [Turbine](https://github.com/cashapp/turbine)
