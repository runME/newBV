# AGENTS.md — new BV 开发指南

> 本文档是 new BV 项目的 AI 协作开发规范，所有贡献者（含 AI Agent）必须遵守。
> 配套资料：[BV 原版源码](https://github.com/aaa1115910/bv) | [B 站 API 文档](https://github.com/SocialSisterYi/bilibili-API-collect)（都不在本仓库内，见 §1.2）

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

> 本仓库没有 `docs/` 目录，也没有 `bv/` 目录：PRD、开发计划与 API 文档的离线副本都不随仓库分发，不要在仓库里找它们。
> 需要对照时直接看上面的链接，或把它们克隆到仓库之外。本文其余章节里的 `bv/...` 路径均相对 BV 原版仓库，
> `docs/xxx.md` 均相对 bilibili-API-collect 仓库的 `docs/` 目录。需求以现有代码、测试与 issue 为准。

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

## 4. 接口开发规范

### 4.1 接口参考优先级

开发 B 站接口时，按以下优先级参考：

```
1. BV 原版源码（GitHub，见 §1.2） ← 首要参考，已验证可用的实现
       ↓ 若字段/参数不明确
2. bilibili-API-collect 文档    ← 字段定义与参数说明
       ↓ 若文档与实际不一致或文档缺失
3. Playwright 抓取实际请求      ← 验证真实接口行为（见 §4.4）
       ↓ App gRPC 接口
4. App 接口基本不用担心不可用    ← 原 BV 已验证，直接迁移
```

### 4.2 参考 BV 原版写法

**原版 `bili-api` 模块是经过验证的可用实现，迁移时优先参考其写法**（下表路径相对 [BV 原版仓库](https://github.com/aaa1115910/bv)，本仓库没有 `bv/` 目录）：

| 参考内容 | 原版位置 |
|---|---|
| HTTP 接口定义 | `bv/bili-api/src/main/kotlin/dev/aaa1115910/biliapi/http/BiliHttpApi.kt` |
| 登录接口 | `bv/bili-api/.../http/BiliPassportHttpApi.kt` |
| 直播接口 | `bv/bili-api/.../http/BiliLiveHttpApi.kt` |
| gRPC 接口 | `bv/bili-api/.../grpc/` + `bv/bili-api-grpc/proto/` |
| 数据模型 | `bv/bili-api/.../entity/` |
| 签名机制 | `bv/bili-api/.../http/util/ApiSign.kt`（WBI + App 签名） |
| buvid 生成 | `bv/bili-api/.../http/util/Buvid.kt` |
| Repository | `bv/bili-api/.../repositories/` |

**迁移要点**：
- 保留原版的接口签名逻辑（WBI `w_rid`、App `sign` MD5）——这是接口可用的关键
- 保留原版的 UA 设置（Web UA / App UA）——风控相关
- 保留原版的 buvid 生成算法
- **删除**所有代理相关代码（`BiliHttpProxyApi`、`ProxyArea`、`proxyChannel`、Ali CDN 替换）
- **删除** Firebase 相关
- 包名从 `dev.aaa1115910.biliapi` 改为 `dev.frost819.newbv.biliapi`

### 4.3 参考 bilibili-API-collect 文档

[bilibili-API-collect](https://github.com/SocialSisterYi/bilibili-API-collect) 是社区维护的 B 站 API 文档，包含字段定义、参数说明、错误码。它不在本仓库内，下表路径相对该仓库的 `docs/` 目录。

**常用文档**：

| 功能 | 文档路径 |
|---|---|
| 视频流地址 | `video/videostream_url.md` |
| 视频信息 | `video/info.md` |
| 视频操作（点赞/投币/收藏） | `video/action.md` |
| 推荐 | `video/recommend.md` |
| 弹幕 | `danmaku/` |
| 评论 | `comment/list.md`, `comment/action.md` |
| 直播 | `live/info.md`, `live/live_stream.md`, `live/danmaku.md` |
| 登录 | `login/login_info.md`, `login/login_action/` |
| 用户 | `user/info.md`, `user/relation.md` |
| 历史 | `historytoview/` |
| 收藏 | `fav/` |
| 番剧 | `bangumi/` |

**使用方式**：
- 接口字段不明确时查文档确认含义
- 新增接口（如评论、直播扩展）先查文档了解参数
- 错误码含义查文档对应表

### 4.4 Playwright 抓取 Web 接口（Fallback）

**当 BV 原版无对应实现 + bilibili-API-collect 文档不明确或过时时**，使用 Playwright 抓取 B 站 Web 端实际请求验证接口用法。

#### 4.4.1 适用场景

- 原版未实现的新增接口（如评论详情、直播扩展功能）
- 文档记录的接口返回 403/-352 等错误（可能签名/参数变更）
- 字段含义不明确，需看实际响应

#### 4.4.2 操作步骤

```bash
# 1. 检查playwright是否可用，若不可用则安装 Playwright（首次）
npx playwright install chromium

# 2. 启动抓取脚本（需登录态）
#    在浏览器开发者工具 Network 面板观察请求
#    或用 Playwright 录制脚本自动捕获
```

**抓取要点**：
- 关注：请求 URL、请求方法、请求头（尤其 `Cookie`、`Referer`、`User-Agent`）、请求参数、响应体
- WBI 签名参数：`wts`、`w_rid` 的计算方式（参考原版 `ApiSign.kt`）
- 反爬参数：`buvid3` Cookie、风控参数

#### 4.4.3 注意事项

- **App gRPC 接口基本不用担心不可用**——原版已验证，直接迁移 proto 与调用
- Playwright 仅用于 Web HTTP 接口的验证与补全
- 抓取的凭证（Cookie/Token）**禁止写入代码或提交**，只用于临时验证
- 抓取结果记录在接口文档注释中（URL、参数、响应示例）

### 4.5 接口实现规范

每个新增/迁移的接口必须：

1. **KDoc 注释**：说明接口用途、鉴权方式、对应文档链接
2. **错误处理**：处理 `-101`（未登录）、`-352`（风控）、`-400`（请求错误）等
3. **单元测试**：见第 5 节
4. **数据模型**：用 `@Serializable` data class，字段名与 B 站 API 一致

```kotlin
/**
 * 获取视频流地址（Web API）。
 *
 * 对应文档：bilibili-API-collect 的 video/videostream_url.md
 * 鉴权：SESSDATA Cookie + WBI 签名
 *
 * @param aid 视频 AV 号
 * @param cid 视频 CID
 * @param qn 画质标识（默认 127 = 8K）
 * @param fnval 格式标识（默认 4048 = DASH + 所有高级格式）
 */
suspend fun getVideoPlayUrl(
    aid: Long,
    cid: Long,
    qn: Int = 127,
    fnval: Int = 4048
): PlayUrlData
```

---

## 5. 测试规范（强制）

### 5.1 测试要求

**所有新增代码必须有对应测试，覆盖率目标 ≥ 80%**。原版 BV 测试覆盖率很差，new BV 必须补全。

| 测试类型 | 工具 | 运行环境 | 覆盖目标 |
|---|---|---|---|
| 单元测试 | JUnit 5 + MockK + Turbine | JVM | Repository、ViewModel、工具类、数据模型 |
| 插桩测试 | AndroidJUnit4 + Compose Test | 设备/模拟器 | DAO、DataStore、Composable UI、播放器 |
| 接口集成测试 | JUnit 5 + 真实凭证 | JVM（需网络） | B 站 API 调用验证（可选，CI 跳过） |

### 5.2 测试分层

```
┌─────────────────────────────────────┐
│         插桩测试 (androidTest)        │  ← Composable UI、DAO、播放器
├─────────────────────────────────────┤
│         ViewModel 测试 (test)        │  ← StateFlow 断言（Turbine）
├─────────────────────────────────────┤
│         Repository 测试 (test)       │  ← Mock API，验证业务逻辑
├─────────────────────────────────────┤
│         API/工具测试 (test)          │  ← 签名、解析、序列化
└─────────────────────────────────────┘
         接口集成测试 (test, 可选)       ← 真实 API 调用
```

### 5.3 单元测试规范

#### 5.3.1 测试依赖

```kotlin
// app/build.gradle.kts
dependencies {
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testImplementation("org.jetbrains.kotlin:kotlin-test")
    testImplementation("io.mockk:mockk:1.13.10")
    testImplementation("app.cash.turbine:turbine:1.1.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.0")
    testImplementation("com.google.truth:truth:1.4.2")

    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.6.1")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("io.mockk:mockk-android:1.13.10")
}

tasks.withType<Test> {
    useJUnitPlatform()
}
```

#### 5.3.2 命名与结构

```kotlin
/**
 * [VideoPlayRepository] 的单元测试。
 *
 * 验证播放数据获取、画质选择、编码 fallback 等业务逻辑，
 * 不依赖真实网络（Mock BiliHttpApi 与 gRPC Channel）。
 */
class VideoPlayRepositoryTest {

    private lateinit var repository: VideoPlayRepository
    private lateinit var mockHttpApi: BiliHttpApi
    private lateinit var mockAuthRepo: AuthRepository

    @BeforeEach
    fun setUp() {
        mockHttpApi = mockk()
        mockAuthRepo = mockk()
        repository = VideoPlayRepository(mockHttpApi, mockAuthRepo)
    }

    @Test
    fun `getPlayData with Web API returns merged codec data`() = runTest {
        // Given
        coEvery { mockHttpApi.getVideoPlayUrl(any(), any(), any(), any()) }
            returns fakePlayUrlResponse()

        // When
        val result = repository.getPlayData(aid = 1L, cid = 2L, ApiType.Web)

        // Then
        assertThat(result.dashVideos).isNotEmpty()
        assertThat(result.needPay).isFalse()
    }

    @Test
    fun `getPlayData falls back to App gRPC when Web returns risk control`() = runTest {
        // Given
        coEvery { mockHttpApi.getVideoPlayUrl(any(), any(), any(), any()) }
            throws RiskControlException(-352)

        // When
        val result = repository.getPlayData(aid = 1L, cid = 2L, ApiType.Web)

        // Then: 自动降级到 App 接口
        assertThat(result).isNotNull()  // gRPC 返回的数据
    }
}
```

#### 5.3.3 测试规则

- **命名**：用反引号描述行为（`` `getPlayData with Web API returns merged codec data` ``）
- **结构**：Given / When / Then（注释分隔）
- **隔离**：每个测试独立，`@BeforeEach` 初始化，不依赖测试顺序
- **断言**：用 Truth (`assertThat`) 或 kotlin-test，不用 JUnit `assertEquals`（可读性差）
- **协程**：用 `runTest` + `kotlinx-coroutines-test`
- **Flow**：用 Turbine 测试 `StateFlow`/`SharedFlow`
- **Mock**：用 MockK（`coEvery` / `coVerify` / `mockk()`）
- **覆盖率**：每个公开函数至少 1 个正常 + 1 个异常 case

### 5.4 插桩测试规范

#### 5.4.1 DAO 测试

```kotlin
/**
 * [SearchHistoryDao] 的插桩测试。
 * 在真实 SQLite 上验证 SQL 正确性。
 */
@RunWith(AndroidJUnit4::class)
class SearchHistoryDaoTest {

    private lateinit var database: AppDatabase
    private lateinit var dao: SearchHistoryDao

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppDatabase::class.java
        ).allowMainThreadQueries().build()
        dao = database.searchHistoryDao()
    }

    @After
    fun teardown() = database.close()

    @Test
    fun insert_and_query_by_dateDesc() = runTest {
        dao.insert(SearchHistoryDB(keyword = "test1"))
        delay(100)
        dao.insert(SearchHistoryDB(keyword = "test2"))

        val result = dao.getHistories(10)

        assertThat(result).hasSize(2)
        assertThat(result[0].keyword).isEqualTo("test2")  // 最新的在前
    }
}
```

#### 5.4.2 Compose UI 测试

```kotlin
/**
 * [SmallVideoCard] 的 UI 测试。
 * 验证卡片显示内容与点击/长按交互。
 */
@RunWith(AndroidJUnit4::class)
class SmallVideoCardTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun displays_title_and_playCount() {
        composeRule.setContent {
            SmallVideoCard(data = fakeVideoCardData())
        }

        composeRule.onNodeWithText("测试视频标题").assertIsDisplayed()
        composeRule.onNodeWithText("1.2万播放").assertIsDisplayed()
    }

    @Test
    fun longPress_showsActionButtons() {
        composeRule.setContent {
            SmallVideoCard(data = fakeVideoCardData(), onLongPress = {})
        }

        composeRule.onNodeWithContentDescription("视频卡片").performTouchInput {
            down(center)
            advanceEventTime(2000)  // 长按 2 秒
            up()
        }

        composeRule.onNodeWithText("稍后再看").assertIsDisplayed()
    }
}
```

### 5.5 测试覆盖率

#### 5.5.1 JaCoCo 配置

每个模块配置 JaCoCo，生成覆盖率报告：

```bash
./gradlew test jacocoAggregatedReport
# 聚合报告位置：build/reports/jacoco/jacocoAggregatedReport/html/index.html

# Per-module 报告
./gradlew :bili-api:jacocoTestReport          # JVM 模块
./gradlew :app:createDebugJacocoReport        # Android 模块
# Android 模块报告位置：build/reports/jacoco/createDebugJacocoReport/html/index.html
```

#### 5.5.2 覆盖率目标

| 模块 | 目标覆盖率 | 重点 |
|---|---|---|
| `:bili-api` | ≥ 90% | 签名算法、数据解析、Repository 业务逻辑 |
| `:player` | ≥ 80% | 播放器状态机、URL 解析、编解码选择 |
| `:danmaku` | ≥ 80% | 弹幕解析、蒙版处理 |
| `:bili-subtitle` | ≥ 90% | BCC/SRT 解析编码（已有基础） |
| `:data` | ≥ 85% | DAO、DataStore |
| `:app` ViewModel | ≥ 80% | 每个 ViewModel 的状态流转 |
| `:app` UI | ≥ 60% | 关键交互（点击/长按/导航） |

#### 5.5.3 CI 门禁

- PR 合并前必须通过 `./gradlew test` + `ktlintCheck` + `detekt`
- 覆盖率低于目标时 PR 标记警告（不强制阻断，但需说明原因）
- 插桩测试在 CI 上用模拟器运行（可选，本地开发必须跑）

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

---

## 8. 常见模式参考

### 8.1 网络请求 + Repository 模式

参考原版 `bv/bili-api/.../repositories/VideoPlayRepository.kt`，但用 Hilt 注入 + Result 封装。

### 8.2 Compose TV 焦点管理

- 使用 Compose 官方 `focusRestorer` 保持列表焦点
- `core` 模块提供 `focusedBorder` / `focusedScale` 扩展（`FocusExt.kt`）
- `focusedBorder` 根据 `InteractionTracker` 的 `InputMethod` 动态显示：触屏时隐藏，遥控器时显示
- `KeyEventExt` 提供 D-Pad 方向键判断扩展（`isDpadUp` / `isDpadDown` / `isConfirm` 等）

#### 8.2.1 路由跳转后的焦点恢复（强制）

**所有涉及路由跳转的可聚焦元素（按钮、卡片、Chip 等）必须接入 `FocusSaver`**，否则用户从目标页返回后焦点会落在错误的元素上。

项目提供统一的焦点恢复器 `FocusSaver`（`app/ui/component/FocusSaver.kt`），使用 String key，适用于列表/网格（key = `"item_$index"`）和混合布局（key = `"cover"`、`"like"` 等）。

**两种使用模式**：

| 模式 | 适用场景 | 创建方式 | 示例 |
|---|---|---|---|
| **共享 FocusSaver** | MainScreen 内的页面（导航栏 + 内容区共享） | MainScreen 创建，通过参数传递给子组件 | 首页推荐网格、直播浏览页 |
| **独立 FocusSaver** | 独立导航目的地（详情页、设置页等） | 页面内 `rememberFocusSaver()` 创建 | 视频详情页、设置页 |

**共享模式**（MainScreen 内）：导航栏和内容区共享同一个 FocusSaver，避免多个独立 saver 竞争焦点（如返回详情页后焦点错误落在导航栏设置按钮上）。每个内容页用唯一 key 前缀（如 `"rcmd_$index"`、`"popular_$index"`）避免 AnimatedContent 切换时 key 冲突。

**使用步骤（3 步）**：

```kotlin
// 1. 创建 FocusSaver（独立页面）或接收参数（MainScreen 子页面）
val focusSaver = rememberFocusSaver()

// 2. 在屏幕顶层调用 RestoreFocus()，用于返回时恢复焦点
focusSaver.RestoreFocus()

// 3. 每个可聚焦元素接入：使用 focusSaverItem 扩展
Card(
    modifier = Modifier.focusSaverItem(focusSaver, "cover"),
    onClick = { navController.navigate(...) },
) { ... }

// LazyRow 中的 item 同样需要接入（每个 item 用唯一 key）
items(detail.tags) { tag ->
    val tagKey = "tag_${tag.id}"
    SuggestionChip(
        onClick = { navController.navigate(...) },
        modifier = Modifier.focusSaverItem(focusSaver, tagKey),
    ) { Text(tag.name) }
}
```

**关键注意事项**：

1. **LazyRow / LazyColumn 中的 item**：`RestoreFocus()` 内置 50ms 延迟，确保 LazyRow 子项完成组合后再请求焦点。如果跳过这一步，`focusRequesterFor(key)` 返回的 `FocusRequester` 尚未与实际节点绑定，`requestFocus()` 会静默失败
2. **首次进入页面**：`savedKeyValue()` 为空时，手动 `requestFocus()` 到默认元素（如封面卡片）
3. **key 唯一性**：列表 item 的 key 必须包含唯一标识（如 `"tag_${tag.id}"`），不能用纯索引（滚动后索引变化导致恢复到错误 item）
4. **`FocusSaver` 用 `rememberSaveable`**：跨配置变更（如旋转）和进程恢复保持焦点 key
5. **MainScreen 内的页面用共享 FocusSaver**：通过参数传递，不要自建。key 加页面前缀（如 `"rcmd_$index"`、`"live_rec_$roomId"`）避免 AnimatedContent 切换时冲突

### 8.3 DataStore Prefs

参考原版 `bv/app/.../util/Prefs.kt` 的 `PrefDelegate` 模式，但迁移到 `data/datastore/` 模块。

### 8.4 播放器状态机

参考原版 `bv/app/.../ui/state/PlayerUiState.kt` 的 sealed class 设计。

### 8.5 图片加载

封面、头像一律用 `BiliImage`（`app/ui/component/BiliImage.kt`），它按显示区域的像素尺寸向 CDN 要缩放后的图，规则与注意事项见 §11.17.1。新写的界面不要直接拿 `AsyncImage` 加载 B 站的封面。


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

---

## 11. 踩坑经验总结

> 以下是 Phase 1 开发中实际遇到的问题，记录避免重复踩坑。

### 11.1 Android TV 适配

#### 11.1.1 Manifest Launcher Category

Android TV 的首页只显示 `LEANBACK_LAUNCHER`，不认 `LAUNCHER`（手机用）。不设置则 App 不出现在 TV 桌面应用列表中。

```xml
<!-- ✅ 正确：TV -->
<category android:name="android.intent.category.LEANBACK_LAUNCHER" />

<!-- ❌ 错误：手机 -->
<category android:name="android.intent.category.LAUNCHER" />
```

#### 11.1.2 density 适配

1080p TV 模拟器系统 density 为 320（即 320/160 = 2.0f）。在 `MainActivity.setContent` 中需设置 `LocalDensity.current.density = 2.0f`，否则 UI 元素尺寸异常。

#### 11.1.3 自定义 Typography

TV 观看距离远（3m+），Compose 默认字号偏小。需在 `core/theme/Typography.kt` 中自定义字号，比 Material3 默认大 1.2-1.5 倍。

#### 11.1.4 HTTP 明文流量

B 站部分 CDN 返回 HTTP（非 HTTPS），Android 9 默认禁止明文流量。需配置 `network_security_config.xml` 白名单 B 站域名：

```xml
<domain-config cleartextTrafficPermitted="true">
    <domain includeSubdomains="true">bilivideo.com</domain>
    <domain includeSubdomains="true">bilivideo.cn</domain>
    <domain includeSubdomains="true">hdslb.com</domain>
    <!-- 其他 B 站 CDN 域名 -->
</domain-config>
```

### 11.2 Compose TV 焦点管理

#### 11.2.1 弹窗必须用 Dialog 而非 AnimatedVisibility

**问题**：用 `AnimatedVisibility` + 全屏 `Box` + `.focusable()` 实现弹窗，D-Pad 方向键会穿透到下层内容（如左侧导航栏），`.focusable()` 无法阻止。

**原因**：`AnimatedVisibility` 只是叠层在内容上，Compose 焦点系统仍可在所有可见的 focusable 节点间导航。

**解决方案**：使用 `Dialog`，它创建独立窗口，焦点被正确限制在弹窗内。

```kotlin
// ✅ 正确：Dialog 创建独立窗口，焦点不外逃
Dialog(
    onDismissRequest = { showPanel = false },
    properties = DialogProperties(usePlatformDefaultWidth = false),
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.6f)),
    ) {
        PanelContent(
            modifier = Modifier
                .align(Alignment.Center)
                .width(400.dp),
        )
    }
}

// ❌ 错误：AnimatedVisibility 焦点会穿透
AnimatedVisibility(visible = showPanel) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.6f))
            .focusable(),  // 无效，D-Pad 仍可逃逸
    ) { ... }
}
```

#### 11.2.2 AnimatedVisibility 需手动请求焦点

`AnimatedVisibility` 内容出现时不会自动聚焦。需要：

```kotlin
val focusRequester = remember { FocusRequester() }
LaunchedEffect(Unit) {
    runCatching { focusRequester.requestFocus() }
}
BackHandler { visible = false }  // 同时处理返回键
```

#### 11.2.3 TV Material3 Card 选中框

TV Material3 的 `Card` 自带 `border` 参数。**不要**在 modifier 上再叠加 `focusedBorder()` 扩展，否则选中时出现双层边框。

```kotlin
// ✅ 正确：用 CardDefaults.border
Card(
    border = CardDefaults.border(focusedBorder = Border(width = 2.dp, color = ...)),
) { ... }

// ❌ 错误：叠加 focusedBorder modifier 导致双层
Card(
    modifier = Modifier.focusedBorder(),
) { ... }
```

#### 11.2.4 弹窗宽度限制

弹窗组件内部不要用 `fillMaxWidth()`（撑满屏幕宽度太大），应由调用方通过 `Modifier.width(400.dp)` 控制宽度。

#### 11.2.5 路由跳转返回后焦点丢失

**问题**：详情页有多个可聚焦元素（封面、UP 按钮、点赞、投币、收藏、Tag Chip 等）。用户点击某个元素跳转到目标页，返回后焦点落在错误位置（如最后一个可聚焦元素）或丢失。

**原因**：Compose Navigation 路由跳转时，源页面被移出 composition；返回时重新组合，焦点系统不知道之前哪个元素有焦点，默认聚焦到第一个或最后一个可聚焦节点。

**解决方案**：所有涉及路由跳转的可聚焦元素必须接入 `FocusSaver`（见 §8.2.1）。核心原理：
- 元素获得焦点时，通过 `onFocusChanged` 保存 key 到 `rememberSaveable` 状态
- 页面重新组合后，`RestoreFocus()` 读取保存的 key，通过对应的 `FocusRequester` 重新请求焦点
- LazyRow 中的 item 需加 50ms 延迟等待子项组合完成（`RestoreFocus()` 已内置）

**常见遗漏**：LazyRow / LazyColumn 中的可点击 item（如 Tag Chip、相关视频卡片）容易忘记接入焦点追踪，导致从这些 item 跳转返回后焦点恢复到其他元素。

#### 11.2.6 Dialog 初始焦点：首次布局后只请求一次

**问题**：对话框的初始焦点要么请求不到（内容还没组合，`requestFocus()` 静默失败，打开后对话框里没有元素获得焦点），要么每次重新布局都被抢回初始位置——遥控器把焦点移到别的项上，一有布局变化就被拉回第一项（部分电视 ROM 上按一下键就触发重新布局）。

**原因**：Dialog 内容在独立的子组合里，比外层的 `LaunchedEffect` 晚应用，在外层请求时 FocusRequester 还没绑定到节点；内容内部的 `LaunchedEffect` 又早于首次布局，此时经容器回退到「第一个可聚焦后代」的请求不生效。而无条件写在 `onGloballyPositioned` 里，则此后每次重新布局都会再请求一次。

**解决方案**：用 `InitialFocusRequest`（`ui/component/dialog/InitialFocusRequest.kt`），经 `Modifier.onGloballyPositioned` 挂在对话框内容上，首次布局完成后只请求一次。FocusRequester 绑在目标可聚焦节点上；绑在不可聚焦的容器上时，聚焦它的第一个可聚焦后代。不要把初始焦点请求写在 Dialog 外层。

#### 11.2.7 TV FilterChip 聚焦时容器反色，文字颜色不能写死

**问题**：搜索筛选弹窗里，已选中的筛选项聚焦后变成白底白字。

**原因**：TV Material3 的 Chip 聚焦时容器反色成 `inverseSurface`，而选中项的文字色仍取选中态的浅色。

**解决方案**：不要给 Chip 里的文字写死颜色，由 Chip 按焦点/选中状态下发内容色；并显式把「聚焦 + 选中」的内容色指定为 `inverseOnSurface`（`FilterChipDefaults.colors(focusedSelectedContentColor = ...)`）。参考 `SearchResultFilter.kt` 的 `FilterChipGroup`。

#### 11.2.8 用方向键滚动的长文本：focusable 必须包在滚动容器外面

**问题**：长评论展开后限高滚动，想让它成为独立的焦点停靠点（聚焦后上下键先在正文内滚动，滚到头再把焦点交给上/下一个元素）。但焦点从下面的按钮往上走时进不到正文。

**原因**：`focusable()` 写在 `verticalScroll()` 里面时，焦点节点的范围是整篇全文，方向搜索时它和下方按钮在纵向上重叠，会被判定为「不在上方」而直接略过。

**解决方案**（`CommentsDialog.kt` 的 `CommentMessage`）：

```kotlin
Box(
    modifier = modifier
        .heightIn(max = ...)                 // 限高
        .onPreviewKeyEvent { /* 上下键滚动正文 */ }
        .onFocusChanged { ... }
        .focusable(enabled = scrollable),    // 焦点节点 = 限高后的可视区域
) {
    Box(modifier = Modifier.verticalScroll(scrollState)) { Text(text) }
}
```

- `scrollable = scrollState.maxValue > 0`：全文放得下时不可聚焦，不额外占用一次方向键（`maxValue` 首次布局后才有值，读取它会自动订阅）
- `onPreviewKeyEvent` 只处理 KeyDown：把焦点移进来的那一次按键（KeyDown 派发给上一个焦点）不会重复触发滚动
- 滚动方向上还有内容才消费按键，到头后返回 `false` 交给列表移动焦点
- 按住不放时系统连发 KeyDown（`repeatCount > 0`），此时改为逐行推进而不是每次翻一屏

### 11.3 StateFlow 与 Compose

#### 11.3.1 必须用 collectAsState()

在 Composable 中读取 `StateFlow` 必须用 `collectAsState()`，**不能**用 `.value`。`.value` 只读取当前值，不会在数据更新时重组 UI。

```kotlin
// ✅ 正确：UI 随数据更新
val uiState by viewModel.uiState.collectAsState()

// ❌ 错误：UI 不响应更新
val uiState = viewModel.uiState.value
```

#### 11.3.2 `StateFlow.update` 的变换里不做 IO

**问题**：`updateUgcPages` 原先在 `StateFlow.update { }` 的变换里逐个视频串行请求分 P。

**原因**：`update` 是 CAS 循环——变换执行期间列表一旦被别的写入替换，整个变换会用新值从头再跑一遍，里面的网络请求也跟着重跑；变换里挂起得越久，越容易撞上。

**解决方案**：变换函数必须是纯计算。先取快照、在 `update` 外面做 IO，结果一次性合并回去（合并前核对状态没有换代）。给多个条目补数据时限制并发（最多 3 个，避免触发风控），已经查过的不再请求。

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

### 11.5 测试踩坑

#### 11.5.1 ViewModel 测试中的 Dispatcher

ViewModel 中**不要**用 `Dispatchers.IO`，用默认 `viewModelScope.launch {}`。测试时用 `Dispatchers.setMain(testDispatcher)` 拦截，否则测试无法控制协程执行。

```kotlin
@BeforeEach
fun setUp() {
    Dispatchers.setMain(testDispatcher)
}

@AfterEach
fun tearDown() {
    Dispatchers.resetMain()
}

@Test
fun `test something`() = runTest(testDispatcher) {
    // ...
    advanceUntilIdle()  // 等待协程完成
}
```

#### 11.5.2 Prefs 单例测试

Prefs 是全局单例，测试时需注意：
- 用 `@TestInstance(PER_CLASS)` + `@BeforeAll` 初始化 DataStore
- `@BeforeEach` 中 `runBlocking { Prefs.clear() }` 清空状态
- **不要**在 `@AfterAll` 中调 `resetForTesting()`，会导致后续测试 NPE

#### 11.5.3 Compose UI 插桩测试

- 用 `@HiltAndroidTest` + `HiltAndroidRule(order=0)` + `createAndroidComposeRule<MainActivity>(order=1)`
- `SmallVideoCard` 等组件测试需包裹 `TvMaterialTheme` + `Box(Modifier.width(300.dp))` 提供尺寸约束
- TV Material3 的 alpha 限制导致点击/长按交互在插桩测试中不稳定，暂不纳入断言

#### 11.5.4 ViewModel 内无限循环任务会拖垮 advanceUntilIdle

**问题**：ViewModel 中 `while(isActive) { ...; delay(N) }` 形式的轮询任务（如时钟更新、在线人数刷新）一旦在测试中被启动，任何 `advanceUntilIdle()` 都会沿虚拟时间无限推进（每次 delay 到期又调度下一轮），导致测试 JVM 满负荷自旋直至 OOM（实测单个测试类耗时 287s 后内存耗尽）。

**原因**：`advanceUntilIdle` 会执行队列中所有任务包括未来调度的；周期性 delay 任务让队列永不为空。MockK 的 `coAnswers { awaitCancellation() }` 兜底桩也不可靠——MockK 可能吞掉取消异常返回默认值，循环照样存活。

**解决方案**：
1. 轮询类逻辑改为**响应式 Flow 监听**（如 `_uiState.map { it.cid }.distinctUntilChanged().collectLatest { ... }`），由状态变化驱动而非定时 tick，天然可测
2. 测试用例只用**有界虚拟时间**（`runCurrent()` / `advanceTimeBy(固定值)` + `runCurrent()`），绝不 `advanceUntilIdle`；测试结尾显式 `viewModelScope.cancel()` 清理
3. 需要挂起 mock 时用 `coAnswers { CompletableDeferred<T>().await() }`（永久挂起且不调度虚拟时间任务），不要用 `awaitCancellation()`
4. 含无限任务的入口函数（如 `init()`）在测试中避免与 `advanceUntilIdle` 同用；断言同步状态变更的用例可不进 `runTest`

#### 11.5.5 MockK 的挂起应答被取消后，runTest 会挂死

**问题**：`coAnswers { deferred.await() }` 的桩，在被测代码取消这个协程后 `runTest` 不结束，1 分钟后报 `After waiting for 1m, the test body did not run to completion`（`UncompletedCoroutinesError`）。

**原因**：取消没有让应答协程真正结束，`runTest` 一直等不到它（MockK 的应答中途被取消时行为不可靠）。

**解决方案**：模拟「取消后仍然会返回的慢响应」时写成 `coAnswers { withContext(NonCancellable) { deferred.await() } }`——请求不会被取消打断，旧响应照样到达，正好用来验证代次校验（§6.4.3）。

#### 11.5.6 旧请求还挂着时用 runCurrent，不要 advanceUntilIdle

**问题**：给「丢弃过期响应」的守卫写回归测试，测试通过；但把守卫去掉它照样通过。

**原因**：被测请求通常包在 `withTimeout` 里。`advanceUntilIdle()` 会把虚拟时间一路推过超时时刻，挂着的旧请求被超时丢弃，根本走不到守卫。

**解决方案**：旧请求挂着的时候只用 `testScheduler.runCurrent()`（只跑当前时刻的任务，不推进时间）。超时本身的行为另写用例，用 `advanceTimeBy` 精确推进到超时。

#### 11.5.7 回归测试要做变异验证

新增「修 bug」的回归测试后，**临时把修复去掉再跑一遍**，确认对应用例会失败。看上去合理、实际测不出问题的测试通常是这几种：

- 断言的是另一层守卫：两层保护去掉一层仍然通过，说明这一层没被测到
- 推进虚拟时间到计时点恰好相等（见 §11.5.9），任务没执行，「没有发生」的断言自然成立
- 被测入口根本没走到判定逻辑（例如 `playbackWanted` 为 false 时不会评估缓冲）
- 夹具造得太小，改坏之后结果恰好相同：验证「当前视频不在列表里时不能把下标钳到 0 去读第一项」的用例，列表里只放了一个别的视频——钳到 0 之后「下一项」仍然是空，和正确行为分不开。夹具要让「改坏」产生一个看得见的不同结果（放两个）

做法：逐个守卫做最小改动（删掉一行判断、把阈值改大），跑测试、记下失败的用例名，最后还原并用 `cmp` 确认源码与原来逐字节一致。把这套流程写成脚本，避免手工还原出错。脚本从 JUnit 的 XML 里读用例名时注意它带一对括号（`xxx()`），比对前要去掉，否则每个变异都会被误报成「期望失败的用例没失败」。

脚本开跑之前先校验每个要替换的源码片段在文件里**恰好出现一次**，全部通过再跑；上一次留下的备份要和当前源码逐字节比对，不一致就停下来。代码重构过之后，旧脚本里的片段会悄悄对不上，匹配不到的变异若被当成「跳过」，这一处就等于没测。

「功能一致」的重构也要做同样的验证：重构最容易在边界上改掉行为。自查 + 变异各抓到过的例子——播的不是分 P 时（下标 -1）`0 < pages.size` 成立，会误跳进第一个分 P；先认视频自身的 cid，多 P 视频的 P1 就不被当成分 P。给新结构的每个分支补一条用例，再逐个分支做变异。

#### 11.5.8 会启动周期任务的入口，测试不要放进 runTest

§11.5.4 的推论：不只是显式的 `advanceUntilIdle`。测试体结束时只要有 `while (isActive) { ...; delay(N) }` 形式的任务在跑（例如 `PlayerViewModel.onReady()` 会启动进度轮询），即使测试体里一次都没有推进时间，测试进程也会在几秒内 OOM。

**表现**很迷惑：XML 结果里用例全部显示通过，Gradle 却报 `Could not complete execution for Gradle Test Executor`，`--stacktrace` 里是 `OutOfMemoryError: Java heap space`。

**解决方案**：断言的都是同步状态变更时，用例写成普通函数（不进 `runTest`）——任务入队后没有调度器去跑它，`@AfterEach` 里取消 `viewModelScope` 即可。需要虚拟时间的用例，避免调用会启动周期任务的入口。

#### 11.5.12 周期任务用例的清理要放在 finally

§11.5.4 / §11.5.8 的另一面：调了 `init` 这类会启动周期任务的入口，用例得靠 `viewModelScope.cancel()` 收尾。清理写在用例体末尾时，**用例中途抛异常就轮不到它**，周期任务一直活到 `runTest` 收尾。

**表现**：整轮测试没有任何输出，Gradle Test Executor 的 CPU 打满，要等内存耗尽才有结果。常见诱因是被测代码新读了一个 mock 上没打桩的属性（如 `mockk<VideoDetail>()` 没打桩 `redirectToEp`），异常发生在 `viewModelScope.launch` 里，用例本身只是「卡住」。

**解决方案**：`try { … } finally { viewModel.viewModelScope.cancel() }`，封装成辅助函数时在辅助函数内部 `finally`。公共夹具（`fakeVideoDetail`）把会被读到的属性一次打全。

#### 11.5.9 测试调度器与 MockK 的两个边界

- `advanceTimeBy(n)` **不保证**执行恰好排在第 n 毫秒的任务。做「某件事没有发生」的断言之前补一个 `runCurrent()`，否则任务没跑、断言空转
- `clearMocks(mock)` 默认连 answers 一起清掉（`answers = true`）。只想清调用记录、保留 `every { }` 桩时要写 `clearMocks(mock, answers = false, recordedCalls = true)`

#### 11.5.10 Android 主线程会内联执行嵌套 launch，测试调度器不会

**问题**：收藏页「加载器 A 在请求返回后调用加载器 B，而 B 用 A 尚未释放的 loading 标志防重入」。真机上 B 被拦掉、刷新后加载不出视频；在 `StandardTestDispatcher` / `UnconfinedTestDispatcher` 下嵌套 `launch` 总是排队，测试全绿。

**原因**：Android 的 `Dispatchers.Main.immediate` 在协程经消息队列分发（启动或挂起后恢复）的那一步里，会把其中第一次 `launch` 出的嵌套协程内联执行到它自己的第一个挂起点。

**解决方案**：涉及「挂起恢复后立刻 launch」的时序，用 `FakeAndroidMainDispatcher`（`app/src/test/.../util/FakeAndroidMainDispatcher.kt`）替换 Main。这类防重入同时要靠各自的 `Job` 判活，不要靠跨加载器共享的 loading 标志。

**同一差异的另一面——`init` 里先 `launch` 加载、再 `launch` 订阅 `StateFlow`**（番剧详情页，§11.8.10）：真机上加载先执行到网络请求的挂起点，订阅随后建立，那时数据还没回来，订阅的初始值什么也命中不了，只能等之后的发射；所以在数据到位后要主动读一次 `StateFlow.value`。测试调度器下加载整个先跑完（mock 立即返回），订阅建立时初始值正好命中——补读那一步测不出来，把它删掉测试照样通过。

**解决方案**：把加载压到订阅之后。`coAnswers { deferred.await() }` 挂住响应，创建 ViewModel 后用 `testScheduler.runCurrent()`（订阅已建立、响应还挂着），再 `complete` 并 `advanceUntilIdle()`。挂住期间不能 `advanceUntilIdle()`，原因见 §11.5.6。

#### 11.5.11 MockK 匹配器的三个陷阱

- `any()` / `eq()` / `isNull()` 不是顶层函数，是 `MockKMatcherScope` 的成员：在 `coEvery { }` / `coVerify { }` 里能直接用，抽成普通私有函数后解析不到。把「一次调用」抽成辅助函数时写成 `MockKMatcherScope` 的扩展（`private suspend fun MockKMatcherScope.anyPgcPlayUrlCall()`），block 里照常调用；它只能出现在 block 里，在别处调用会真的打到被 mock 的对象上。成员同样意味着 `import io.mockk.eq` 解析不到。
- `verify` 只写一部分具名实参时，**其余形参按函数的默认值去匹配**。给带默认值的接口加参数后，原来的 `verify { api(av = eq(1)) }` 悄悄变成「`av == 1` 且其余参数全为 null」，`exactly = 0` 这类否定断言空转成立。断言调用次数时给每个形参都写匹配器。
- 匹配器不能和字面量混用：`repo.load(10L, any(), any())` 要写成 `repo.load(eq(10L), any(), any())`，否则运行时抛匹配器异常。

#### 11.5.13 `StandardTestDispatcher` 在 1.10 里只是个工厂函数

声明字段时类型要写 `TestDispatcher`。`kotlinx-coroutines-test` 1.10 起不再公开 `StandardTestDispatcher` 这个类（实现类是 internal），`StandardTestDispatcher()` 是返回 `TestDispatcher` 的顶层函数；把它当类型用会报 Unresolved reference。

#### 11.5.14 纯 JVM 测试里造不出 `PlaybackException`

它的构造函数要读 `SystemClock.elapsedRealtime()`，android.jar 的桩直接抛 not mocked，MockK 也桩不了它的属性。按错误码分支的逻辑写成吃 `(errorCode, isNetworkError)` 的纯函数（如直播的 `isRecoverableLiveError`），用例直接传错误码；不依赖错误码的分支传普通异常。

#### 11.5.15 两层守卫，变异要一起去掉

「取消上一轮 + 代次核对」是两层：只改坏一层时另一层仍兜住，用例照样通过。验证这类用例时把两层一起改坏再跑（§11.5.7 列的第一种情形）；只有一层的守卫各写各的变异。

#### 11.5.16 模拟「读盘失败」时文件要先存在

DataStore 对不存在的文件直接按空偏好处理，根本不读盘，会抛异常的序列化器不会被调到。要触发读错误，先往那个路径写任意字节，再用自定义序列化器打开：`PreferenceDataStoreFactory.create(storage = OkioStorage(FileSystem.SYSTEM, serializer) { path })`。

#### 11.5.17 读源码文件的单测不是任务的输入

`BackupRulesTest` 直接读 `res/xml` 下的规则文件和清单。只改了这些文件时，Gradle 认为单测任务没变、不会重跑它，本地要加 `--rerun`（CI 每次都是全新运行，不受影响）。

#### 11.5.18 跑在真实 IO 线程上的加载，测试里换成测试调度器

**问题**：`PlayerViewModel` 的首次加载用 `viewModelScope.launch(Dispatchers.IO)`，测试调度器管不到它。用例只能用 `awaitOnMain { … }` 轮询真实线程，`./gradlew test` 偶发失败（报 `Verification failed: … playUrl(…) was not called`，重跑又通过）。

**原因**：轮询等的是中间状态（「可用画质已写入」）。IO 线程写完状态、把后半段（起播）排到主线程上，这两步之间有空隙：条件一成立就返回，起播可能还排在队列里。只把等待条件改成断言的那件事不够——实测同一个测试类 20 次里仍失败 1 次。只要有真实线程参与，用例就控制不了先后。

**解决方案**：
- 给被测类留一个可替换的调度器（`internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO`），测试在 `setUp` 里换成测试调度器。生产代码不直接写死 `Dispatchers.IO`（§11.5.1 本来就有这条）。不做成构造参数：Dagger 不认 Kotlin 的默认参数值，带默认值的构造参数它照样要求提供依赖。
- 换完之后加载的每一步都在 `runCurrent()` 里完成，原有用例一个都不用改写；同一个测试类单独反复跑 10 次、逐个提交跑全量检查，0 失败。
- 仍在真实线程上的工作才用 `awaitOnMain`，条件写成后面断言的那件事（如 `playUrl` 已经调用），不写它之前的中间状态；`awaitOnMain` 在判条件之前、条件成立之后各跑一遍 `runCurrent()`。这只是把窗口压到最小，关不掉。

**排查时留意**：
- 结果 XML 里自闭合的 `<testcase/>` 后面没有 `</testcase>`，「从起始标签向后找 `</testcase>`」的解析会把失败记到前一个用例头上。要从 `<failure>` 往前找最近的 `<testcase` 起始标签。
- 给这类用例做变异验证时，守卫被改坏的用例失败得很正常，整轮却可能卡死：失败的是另一个用裸 `runTest` 的用例，断言一失败，「同时观看」的轮询任务还活着（§11.5.4、§11.5.12）。会启动 ViewModel 生命周期的用例一律走带 `finally` 的封装（`runPlayerTest`）。

#### 11.5.19 测 gRPC 分支：用进程内的假服务

仓库层的 gRPC 分支（`VideoPlayRepository` 的 App 接口取流）只靠「通道为 null」的用例，测不到「请求了什么、合并了什么」。`VideoPlayRepositoryUnitTest` 里用 `io.grpc.inprocess` 起一个进程内的服务来覆盖（`withFakeGrpcServer`）：

- `InProcessServerBuilder.forName(唯一名字).directExecutor()` 上挂一个继承 `PlayerGrpcKt.PlayerCoroutineImplBase`（或 `PlayURLGrpcKt.PlayURLCoroutineImplBase`）的类，重写对应的 `suspend fun`，把请求记进 `CopyOnWriteArrayList`，再按请求给出应答；客户端用 `InProcessChannelBuilder.forName(同一个名字)` 连上
- 仓库经 `channelRepository.requireDefaultChannel()` 取通道：用 MockK 造一个 `ChannelRepository`，让这个方法返回上述通道。直接 `new` 出来的仓库没有通道，走的是 stub 为 null 的分支
- 要测两个接口的配合时（番剧接口报了最高画质却没给流 → 去普通视频接口补），两个假服务挂到同一个 server 上
- 模拟某个编码失败：在假服务里按请求的 `preferCodecType` 抛 `Status.XXX.asException()`，客户端拿到的状态码相同
- 两边都用 `directExecutor()`，仓库函数返回时请求已经记下了，断言前不用等

夹具要让「改坏」产生看得见的不同结果：修复流在 AVC 的请求里是 AVC、在 HEVC 和 AV1 的请求里都是 HEVC，验证「部分请求失败只少一种编码」时得让 **AVC** 那一次失败（让 HEVC 失败的话，AV1 的请求照样拿得到 HEVC 那条，结果和没失败一样）。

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


### 11.8 B 站接口与风控

#### 11.8.1 playurl 端点选择与 WBI 签名

**问题**：使用 `/x/player/wbi/playurl`（WBI 签名端点）比 `/x/player/playurl`（旧端点）更容易触发 B 站风控（返回 `v_voucher` 验证挑战），连续播放 2-3 次即被拦截。

**原因**：WBI 端点风控策略更严格。原版 BV 一直使用旧的 `/x/player/playurl` 端点（不带 WBI 签名），风控阈值更高。

**解决方案**：与原版 BV 保持一致：
- 使用 `/x/player/playurl`（非 WBI 端点）
- `encApiSign()` 中的 WBI 签名触发条件不含此路径，不会添加 `w_rid`/`wts`
- 不需要 WBI 签名也能正常返回视频流

#### 11.8.2 playurl Cookie 排除 buvid3

**问题**：`injectCookies()` 拦截器为所有非 App 请求注入完整 Cookie（SESSDATA + DedeUserID + buvid3 + b_nut）。但 playurl 请求带 buvid3 会增加风控触发概率。

**原因**：原版 BV 的 `injectBuvid3Cookie()` 显式排除了 playurl 请求（检测路径含 `/x/player/playurl` 或 `/x/player/wbi/playurl`），只注入 `SESSDATA` + `DedeUserID`。

**解决方案**：在 `injectCookies()` 中添加 playurl 排除逻辑，与原版 BV 对齐：

```kotlin
val isPlayUrlRequest =
    request.url.encodedPath.contains("/x/player/playurl") ||
        request.url.encodedPath.contains("/x/player/wbi/playurl")

if (!request.isAppRequest && !isPlayUrlRequest) {
    // 注入 SESSDATA + buvid3 + b_nut 等
}
```

#### 11.8.3 v_voucher 风控响应处理

**问题**：B 站风控触发时返回 `{"code":0,"data":{"v_voucher":"xxx"}}`，`data` 中只有 `v_voucher` 字段，缺少 `PlayUrlData` 的必填字段（`from`/`result`/`quality` 等），导致 kotlinx.serialization 反序列化失败抛出 `SerializationException`，UI 显示原始序列化错误信息。

**解决方案**：在 `getVideoPlayUrl()` 中先解析原始 JSON，检测到 `data` 含 `v_voucher` 时直接抛出 `RiskControlException`，避免反序列化失败：

```kotlin
val rawText = response.bodyAsText()
val parsed = json.decodeFromString<JsonObject>(rawText)
val data = parsed["data"]
if (data is JsonObject && "v_voucher" in data) {
    throw RiskControlException("触发风控，请稍后再试或更换接口类型")
}
return json.decodeFromString(rawText)
```

#### 11.8.4 未登录 try_look 参数

**问题**：未登录时缺少 `try_look=1` 等参数会导致请求被拒。

**原因**：这些参数向 B 站表明"匿名预览"模式，允许未登录用户获取预览流。原版 BV 在 `sessData` 为空时添加这些参数。

**解决方案**：保留原版的条件逻辑：

```kotlin
if (sessData.isEmpty()) {
    parameter("web_location", "1315873")
    parameter("gaia_source", "pre-load")
    parameter("isGaiaAvoided", "true")
    parameter("try_look", "1")
}
```

#### 11.8.5 网络重试不能重放 POST

`HttpRequestRetry` 默认不区分请求方法。B 站接口里 POST 全是写操作（投币、点赞/三连、发评论与弹幕、关注、收藏、发短信验证码），请求可能已经被服务端执行、只是响应没回来，重试一次就等于重复提交一次：多投一枚币、评论发两遍、验证码短信收到多条。

只重试幂等请求（非 POST），超时与取消同样不重试（`http/util/RequestRetryPolicy.kt`）。POST 失败交给调用方，由用户决定是否重发。

#### 11.8.6 DRM 番剧只给到 720P：请求要声明 DRM 能力

**问题**：部分番剧（如 ss270433）在 App 里最高只有 720P，网页端和官方 App 有 1080P 高码率、HDR 真彩，大会员账号也一样。

**先确认走的是番剧接口**：下面的声明只对番剧接口有效。番剧分集仍在普通视频接口上时，这些措施一点用都没有，见 §11.8.8。

**原因**：这类番剧是 DRM 番剧（响应里 `is_drm` 为真）。请求不声明 DRM 能力时，Web / App 两个接口都只下发到 720P 的明文流（`accept_quality` 为 `[64, 32, 16]`）。

**解决方案**（2026-12 实测）：

- **Web**：`/pgc/player/web/v2/playurl` 带上 `drm_tech_type=2`（Widevine，`PlayUrlFlags.DRM_TECH_TYPE_WIDEVINE`）后放行到 125（HDR 真彩）/ 112（1080P 高码率）/ 80 / 64 / 32 / 16，**下发的仍是明文流**——init 段是普通的 `avc1` / `hvc1` / `mp4a`，没有 `pssh`、`tenc` 盒，本端不需要 DRM 能力。对非 DRM 番剧没有影响（流列表与不带时逐项一致），匿名请求也接受。
- **不要换成网页端的新端点 `/ogv/player/playview`**：它带 `drm_tech_type=2` 返回的是真正加密的 Widevine 流（`widevine_pssh` 非空，license 在 `bvc-drm.bilivideo.com`），Media3 1.8 的 `DefaultDrmSessionManager.Builder` 没有设置服务端证书的入口，播不了。
- **加密流要退回**：万一旧端点也下发了加密流（`PlayUrlData.isDrmProtected`：`drm_type` 非空，或任一视频流带 `widevine_pssh`），重新发一次不带声明的请求。拿到的只有 720P，但至少能播。
- **App（gRPC）**：`PlayViewReq` 没有对应的字段（只有 `is_close_drm`），声明不了。App 接口模式下遇到 DRM 番剧改为借用 Web 接口取流（`VideoPlayRepository.upgradeDrmFromWeb`）：只在已登录、且 Web 的最高清晰度高于 App 时采用；Web 失败（风控等）不影响播放，保留 App 的结果。
- 借来的地址请求头不同，见 §11.8.7。

#### 11.8.7 拉流请求头按地址的签发方决定

**问题**：App 接口模式下借用 Web 接口取到的地址，沿用 App 模式的习惯不带 Referer，CDN 返回 403。

**实测**（Web 接口签发的地址）：不带 Referer、Referer 为空、或 Referer 不是 `*.bilibili.com` 都返回 403；`https://www.bilibili.com` 返回 206。UA 用 App 的 `Bilibili Freedoooooom/MarkII` 也可以，但不能是 curl 这类。App 接口签发的地址则相反，带了 Referer 会 403（原版 BV 留下的经验，见 `PlayerConstants.getReferer`，这次没有复测）。

**解决方案**：`PlayData.urlSignedBy` 记录地址由哪个接口签发，`PlayerViewModel.applyMediaHeaders` 在每次 `playUrl` 之前按它下发请求头；还没拿到播放数据时按设置里的接口类型。`ExoMediaPlayer.setHeader` 替换的是数据源工厂的默认请求头，**只对此后创建的 MediaSource 生效**，所以起播和每次重播（换档、回退、换线）之前都要调，不能只在创建播放器时定一次。

**测试**：`PlayerViewModelTest` 的「拉流请求头」一组核对下发的头；`ExoMediaPlayerHeaderTest`（插桩）用本地 MockWebServer 从服务端收到的请求上核对 Referer 确实换掉了。

#### 11.8.8 番剧分集必须走番剧接口：按 epid 选接口，分集 ID 从详情的 redirect_url 补

**问题**：番剧分集在 Web 接口下报「视频源加载失败」，App 接口下最高只有 720P。§11.8.6 的 DRM 声明、借 Web 取流都做了，现象照旧。

**原因**（2026-12 实测）：播放器从未把番剧当成番剧。`PlayerScreens.kt` 里 `fromSeason` 恒为 `false`，`PlayerViewModel.fetchPlayData` 又按它分支，于是**所有番剧分集都在走普通视频接口**（`/x/player/playurl`、gRPC `PlayViewUnite`），番剧接口一次都没被调到。普通视频接口对 DRM 番剧不提供流：Web 返回 `-404 啥都木有`（`fnval=12240` 时是 `-400`），App 只给到 720P。非 DRM 番剧在普通视频接口上清晰度齐全，所以这个问题一直被盖住。

**解决方案**：

- **按 `epid` 选接口**：`uiState.epid` 非空走 `getPgcPlayData`，否则走 `getPlayData`。不看 `fromSeason`（它恒为 false）。
- **分集 ID 从详情补**：番剧详情页入口的路由带 `epid`；经视频详情页、搜索、历史、相关视频打开的番剧分集，路由里没有。视频详情的 `redirect_url` 指向番剧页，`VideoDetail.redirectToEp` / `epid` 就是从它解析出来的。`loadVideoDetail` 把它补进 `uiState.epid`（路由已给的优先，且只在 `redirectToEp` 为真时采纳）。
- **先详情、后取流**：直接进播放器的顺序是 `loadVideoDetail` → `loadVideoWithResources()`，取流时 `epid` 已就位。
- **播放器内切集**：UGC 合集的播放列表项不带 `epid`，切过去时只能先按普通视频取流；详情异步回来发现是番剧分集，补上 `epid` 并调 `loadVideoWithResources(userInitiated = false)` 重新取一次（在途的旧请求被取消）。`userInitiated = false` 表示沿用当前的播放意图：加载期间用户按过暂停的话，重载后不能自己播起来。同一个视频内换分 P 时 `epid` 原样保留（分 P 列表项不带它）。
- **已知遗留**：进度上报仍按普通视频的格式（`fromSeason` / `subType` / `seasonId` 恒为 false / 0），番剧分集的历史记录没有「番剧」角标，也续不上「看到第几集」。B 站还会把这种上报记成一条稿件历史，见 §11.8.9。

**测试**：`PlayerViewModelTest` 的「取流接口的选择」「番剧分集的分集 ID」两组。

#### 11.8.9 番剧分集的标题与选集列表：title 只是序号，整季分集要播放器自己补

**问题**：番剧（葫芦兄弟、小猪佩奇等）有两处不对。番剧详情页和播放器选集列表里的分集只有「1」「2」「3」，没有分集名；从历史打开某些番剧条目，播放器选集列表里只有当前这一集，选不了同季的其他集。

**原因**（2026-12 匿名实测番剧接口 + 读代码）：

- **`title` 是序号**：番剧接口在有完整标题时把 `episodes[].title` 给成纯序号，分集名在 `long_title`。ss2514 葫芦兄弟：`title="1"`、`long_title="神峰奇遇"`；ss270433 小猪佩奇第十二季：`title="1"`、`long_title="更大的房子"`。番剧详情卡片和播放列表项都直接用了 `title`。
- **播放列表只由详情页填充**：`VideoInfoRepository.videoList` 是进程级的，只有视频详情页、番剧详情页在跳转播放器前调 `updateVideoList`。从历史、稍后再看、收藏、搜索直进时没有这一步，留着的是空的或者上一个视频的列表。
- **历史里的番剧条目有两种**（2026-12 在盒子上用真实条目确认，已登录、Web 接口）：
  - `pgc` 条目（`history.epid` 有值、UP 名为空，如 `title=葫芦兄弟`、`aid=719288134`、`epid=62781`）点击进番剧详情页，列表本来就是全的，续播的是 `epid` 指的那一集。
  - `archive` 条目（`epid=0`、带 UP 名「哔哩哔哩番剧」、标题是稿件标题，如 `【合集】葫芦兄弟 2`，与上一条是同一集）走视频详情页，再按 §11.8.10 换成番剧详情页；取流前从详情的 `redirect_url` 补上 `epid`（§11.8.8）。后一种是本项目按普通视频格式上报进度产生的；App 接口（gRPC）历史里的 `CARD_OGV` 不带分集 ID，同样走普通视频路径。
- **合集稿件与第 1 集共用 aid**：老番（葫芦兄弟、葫芦小金刚）是一个多 P 稿件加每集一个虚拟 aid，`【合集】葫芦兄弟`（aid 2425770）的 13 个分 P 与 ss2514 的 13 集 cid 一一对应。上下集定位按 aid 找「当前项」，播到第 3 集会停在第 1 集上，播完接回第 2 集。

**解决方案**：

- **显示标题用 `Episode.displayTitle`**：有序号时拼成 `1 神峰奇遇`；没有完整标题的（PV、电影）以及投稿视频的分 P 原样返回 `title`。番剧详情卡片、选集弹窗、播放列表项、播放器顶部标题统一用它，不要在各处手写 `longTitle.ifEmpty { title }`。
- **番剧详情转播放列表只有一种转法**：`SeasonDetail.toVideoListItems()`（`entity/player/VideoListItem.kt`）。番剧详情页填充播放列表和播放器补整季分集共用它。
- **遍历整季分集只有一个入口**：`SeasonDetail.allEpisodes`（正片在前、附加分集在后）。按分集 ID、cid 找分集，以及转播放列表，都走它；不要直接用 `episodes`——PV、特别篇在 `sections` 里。
- **播放器自己补整季分集**：`PlayerViewModel.loadPgcEpisodes()` 在 `epid` 就位后调用（直进的 `loadVideoDetail`、切集的详情协程、`playNewVideo` 末尾各一处），经 `VideoInfoRepository.getPgcEpisodes()` 取整季分集替换播放列表。不论从哪个入口进来，选集和连播都和从番剧详情页进入一样。
  - **判断「列表已是整季分集」看 `seasonId`**：只有整季分集列表里的项才带它。不能只看 `epid != null`——`playNewVideo` 替换出来的单项也可能带 `epid`。
  - **切换视频时取消在途请求，写入前核对还是当前视频**：两步都要做（§6.4.3）。`playNewVideo` 开头取消在途的请求；请求若在不可取消的调用段里返回，取消拦不住它，所以写入前还要核对 `epid` 和 `aid`。
  - **同一个分集正在取时不重复请求**：`playNewVideo` 末尾和详情协程各触发一次。用 `Job.isActive` 判断，不要用「正在加载的分集 ID」这类标记——被取消的任务清标记的时机不可控。
  - **取不到就保持原列表**：失败、超时（10 秒）、空列表都返回 null，不影响播放。
- **直进时清掉遗留列表**：用上游的 `PlayerViewModel.ensureVideoList()`（a38c1b0），在详情加载之后兜底。列表里没有当前视频时只放当前视频（标题取详情标题，分 P 取详情里的 pages；详情失败时用播放状态里的标题）；有当前视频说明是详情页刚填的（UGC 合集、番剧分集），不动。详情回来之前列表还是上一个视频留下的，本分支原先在 `init()` 里提前替换的做法已去掉（上游维护者为先，见 §7.4）。
- **上下集的定位只有一个入口**：`PlayerViewModel.playingPosition()` 返回「列表项下标 + 分 P 下标」，`findNextPlayTarget()` / `findPreviousPlayTarget()` 都从它出发，不要各写一套查找。
  - **先按 cid 找，分 P 优先于视频自身**：多 P 视频第 1 个分 P 的 cid 就是视频的 cid，先认分 P，上下集才是在分 P 之间走；认成分 P 后，下一个是它的下一个分 P，最后一个分 P 之后才是列表的后一项。
  - **播的是视频本身、不在它的任何分 P 上时**（分 P 下标为 -1，或者分 P 列表里没有这个 cid），下一个是列表的后一项，不是第一个分 P。
  - **cid 为 0（详情还没回来）时不按 cid 找**，直接按 aid 找；否则列表里 cid 同为 0 的其他视频会被当成当前视频。
  - **当前视频不在列表里就没有上下集目标**：不要把下标钳到 0 去读列表的第一项，那是别的视频。
- **番剧分集项不挂分 P**：`VideoInfoRepository.updateUgcPages()` 给列表里的视频补分 P 时跳过 `epid != null` 的项。合集稿件与第 1 集共用 aid，播到第 1 集时能查到合集稿件的全部 13 个分 P，挂上去会让选集面板里第 1 集下面多出一份与整季分集重复的列表。

**测试**：`EpisodeDisplayTitleTest`；`VideoListItemTest` 的 `toVideoListItems` 一组；`VideoInfoRepositoryTest` 的 `getPgcEpisodes` 一组和 `updateUgcPages does not hang the pages of a collection upload under its first episode`；`SeasonDetailViewModelTest` 的标题用例；`PlayerViewModelTest` 的「ensureVideoList（直进播放兜底分集列表）」「番剧分集的选集列表」「上下集的定位」三组。

**没有实测的部分**：gRPC 历史里 `CARD_OGV` 的 `oid` 是否为 aid、`uri` 的格式都没实测，所以没有去解析 `uri` 来补分集 ID，App 接口下的番剧历史条目仍是直进播放器，靠播放器补整季分集。Web 历史接口的两种条目已在盒子上用真实条目确认（见上面的「原因」）。

#### 11.8.10 视频详情页遇到番剧的一集：换成番剧详情页

**问题**：不带分集 ID 的番剧分集（历史里按稿件记录的条目、稍后再看、收藏、搜索）在默认的 `showVideoInfo=true` 下先落在视频详情页。那一页只有它自己一集，选不了同季的其他集；标题还只有序号（`【合集】葫芦兄弟 2`），没有分集名。

**原因**（2026-12 匿名实测 Web 视频详情接口 + 读代码）：

- **分集稿件都是 1 个分 P，靠 `redirect_url` 指回番剧**：`【合集】葫芦兄弟 2`（aid 719288134）、`小猪佩奇 第十一季 中文配音 02`（aid 114980603038693）的 `videos` 都是 1，`redirect_url` 是 `https://www.bilibili.com/bangumi/play/ep62781`、`…/ep2008927`。项目里只在取流时用它补 `epid`（§11.8.8），详情页一直照常显示这一集；`VideoDetailScreen` 里跳番剧详情页的分支留着 `TODO` 没实现。
- **合集稿件也带 `redirect_url`**：`【合集】葫芦兄弟`（aid 2425770，13 个分 P）指向第 1 集 `ep62780`，与 Web 端打开同一地址时的跳转一致。

**解决方案**：

- **用 `VideoDetail.redirectsToBangumi` 判断，不用 `redirectToEp`**：前者只在 `redirect_url` 含 `/bangumi/play/` 时为真；后者只看含不含 `ep`，课程（`cheese/play/ep…`）也为真，而番剧详情页打不开课程。认不出的形态一律当作不是，留在视频详情页。
- **视频详情页**：`VideoDetailViewModel.loadVideoDetail()` 成功后把分集 ID 记进 `VideoDetailUiState.seasonEpid`，并跳过只在这一页用的登录态请求（收藏夹、关注 UP）。`VideoDetailScreen` 观察它，非空时渲染 Loading，并调 `NavController.navigateToSeasonFromVideoDetail()`（`popUpTo<VideoDetailRoute> { inclusive = true }`，视频详情页被替换掉，返回直接回到来源页）。跳走之前不渲染这一集，否则会闪一下。
- **跳转用状态驱动，不用一次性事件**：`SharedFlow` 的事件在订阅建立之前发出就丢了。加载可能在页面重建期间完成（加载时按 HOME、回来时页面重组），那时发出的事件没人收，页面就一直转圈。原先留的 `VideoDetailUiEffect.NavigateToSeason` 因此删除。
- **番剧详情页定下续播位置**（`SeasonDetailViewModel.applyLoadedSeason()`，加载与切季共用）：
  - 经由分集 ID 进来时取用户点的那一集，否则取服务端观看记录；续播的不是服务端记录的那一集时，不套用它的进度时间。
  - 详情到位后主动读一次 `VideoInfoRepository.videoSharedState`：对它的订阅只在记录变化时触发，而记录可能早于订阅就写好了（视频详情页跳转前写入的稿件历史）。属于本季才采用。
- **合集稿件不再有视频详情页**：点它落到番剧详情页。合集稿件以普通视频身份播放的路径（`showVideoInfo=false` 直进播放器）不受影响，§11.8.9 的上下集定位与「不挂分 P」仍是给那条路径用的。

**测试**：`VideoDetailEntityTest`、`VideoDetailGrpcTest` 的 `redirectsToBangumi` 用例（含课程）；`VideoDetailViewModelTest` 的「番剧的一集：换成番剧详情页」一组；`SeasonDetailViewModelTest` 的「经由分集 ID 进来」一组。导航函数没有单测（要真实的 `NavController`），在盒子上实测（Web 接口、未登录）：搜索 BV 号直达小猪佩奇第 2 集（`BV1r9twzwE6Z`）直接落到番剧详情页，「上次播放到」是第 2 集，按返回回到搜索页，没有残留的视频详情页；按「播放」起播的也是第 2 集；合集稿件 `BV1rs411U7Mk` 落到「葫芦兄弟」的番剧详情页，选集面板里 13 集依次排列，第 1 集下面没有重复的分 P。

**调试时留意**：未登录时番剧只给 60 秒的试看流，播完会自动连播到下一集。在播放器里停留超过一分钟再退出，「上次播放到」就是下一集了，不是切集出错。

**在盒子上用 release 级别的包复核过**（preview 构建，经过 R8，见 §11.6.6；已登录、Web 接口、历史里的真实条目）：`pgc` 条目直接进番剧详情页，「上次播放到」是 `epid` 指的那一集（葫芦兄弟 `ep62781` →「2 七色葫芦」）；`archive` 条目先落在视频详情页、随即换成同一部番剧的详情页（葫芦兄弟、小猪佩奇第十二季第 3 集 `ep5127848` →「3 装饰」）；混淆后番剧取流与播放正常。

**登录态下调试要当心**：番剧详情页上焦点可能落在「上次播放到」的分集卡片上，按确认键就直接开播并上报进度。只想看页面时不要按确认键，用方向键或截图确认焦点位置；跳转过程看 logcat 的 `[NAV]` 行（`HomeRoute → VideoDetailRoute → PgcFeatureRoute`）和 `Swapping the video detail page for the season page` 日志，不必进播放器。

**没有实测的部分**：App 接口（gRPC）下 `arc.redirect_url` 的形态没有实测（没有登录凭证）。判据只认 `/bangumi/play/`，形态不同时不会跳转，行为与改动前一致。`showVideoInfo=false` 下合集稿件以普通视频身份直进播放器的路径没有在盒子上实测（要改设置），只有 `PlayerViewModelTest`、`VideoInfoRepositoryTest` 的单测。

#### 11.8.11 智能修复流：四个取流接口各有各的取法

**问题**：想支持「智能修复」流（qn=100），把 playurl 请求的 `fnval` 从 4048 改成 12240（多一位 8192）之后，未登录用户所有视频都报「请求错误」。

**原因**（2026-12-13 实测：先匿名测，再用已登录的大会员账号在同一批视频上测）：同一个标志位，四个接口的行为互不相同。

| 接口 | 带 `fnval=12240` | 是否下发 qn=100 |
|---|---|---|
| Web 普通视频 `/x/player/playurl` | 一律 `-400`，未登录（14 个视频）和已登录的大会员（11 个）都一样 | 从不 |
| Web 番剧 `/pgc/player/web/v2/playurl` | `code=0`，未登录的请求也接受（`accept_quality` 里有 100，只是不给流） | **带上才下发**，AVC 和 HEVC 各一条 |
| App 普通视频（gRPC `PlayViewUnite`） | 与 `4048` 的返回逐项相同，不报错 | `4048` 下**就下发**，AVC 和 HEVC 各一条 |
| App 番剧（gRPC `PlayView`） | 与 `4048` 的返回逐项相同（海尔兄弟上另试了 `qn=100`、`fnval=8208`） | **从不**下发，只在 `video_info.quality` 里把 100 报成最高画质 |

样本是 11 个番剧分集，其中 6 个有修复流（蜡笔小新的普通流只有 360P，修复流是 1440×1080）。「入站必刷」的 98 个普通视频里没有发现带修复流的，所以 Web 普通视频接口对「真有修复流的普通视频」是否可用，没有样本可测。两种方式签发的修复流地址实测都能取到（Web 签发的要带 Referer，App 签发的不带，与 §11.8.7 的规则一致）。

**解决方案**：

- **Web 番剧接口**（`VideoPlayRepository.fetchWithRemasterFallback`）：已登录才带这一位；服务端返回 `-400` 就退回 4048 重发一次，并在进程内记住，之后的视频不再带；风控（-352）、未登录（-101）等其他错误码不重试，照常抛出。
- **Web 普通视频接口**不带这一位：带上只会多一次注定失败的请求。
- **App 普通视频接口**不用改请求，`fnval` 保持 4048；响应里的修复流由 `PlayData.remasterVideos` 分流。
- **App 番剧接口**报了最高画质 100 却没下发时，`fetchRemasterFromUnite` 按同一集的 aid + cid 向普通视频接口（`PlayViewUnite`）要三种编码，只把其中 qn=100 且带地址的 DASH 流并进番剧接口的结果，音频和试看状态仍以番剧接口的为准；任何一次失败只是少一种编码。试看流（`segmentVideo`）不是 DASH，不算修复流。
- **补流要看地址的签发方**（`withRemasterSupplement`）：`PlayData.urlSignedBy` 不是 App 时不补。DRM 番剧在 App 接口模式下借 Web 取流（§11.8.6）之后，结果是 Web 签发的，App 签发的修复流并进去会因请求头对不上而取不到（§11.8.7）。`upgradeDrmFromWeb` 这条路径也不请求修复流：带修复流的 DRM 番剧没有样本，没有验证过。

另外一条约束：

- **qn=100 不是分辨率**，数值落在 1080P（80）与 1080P+（112）之间。`Resolution.fromCode(100)` 会落到默认的 `R1080P`，「不高于目标画质的最高档」这类选流逻辑会把它当成普通档位。选流前用 `PlayData.videosOnly(remaster)` 分流，排序、降级、解码回退都只在各自的池子里做。

**测试**：`VideoPlayRepositoryUnitTest` 的 `getPlayData - Web（不请求智能修复）`、`getPgcPlayData - Web` 里带标志位的用例，以及用进程内假服务走完整 App 分支的两组（`getPlayData - App`、`getPgcPlayData - App（补智能修复流）`，做法见 §11.5.19）；`PlayDataTest` 的「智能修复流分流」一组；`PlayerViewModelTest` 的「智能修复流」一组。

**上机验证**：2026-12-13 在登录着大会员账号的盒子上（Android 9）验证过，验的是上游 PR #375 的分支（基于上游 main 的同一做法）。App 接口模式下清晰度列表出现「智能修复」、起播选中它、切到 720P 再切回来都能播；走真实的 `VideoPlayRepository` 调 `getPgcPlayData`，App 番剧接口补到了修复流，Web 番剧接口带标志位也拿到了。本分支的这版是按同一做法移植的，仓库层的结构不同（拆成了 `fetchPgcFromWeb` / `fetchPgcFromApp`，多了地址签发方的判断），只有单测，没有装包上机。

**没有验证的**：已登录但不是大会员的账号（Web 番剧接口会不会被拒、App 接口会不会下发修复流）；服务端拒绝标志位（`-400`）后的回退，实测的账号没有被拒过。

### 11.9 bili-api 集成测试与单元测试分离

#### 11.9.1 Source Set 目录分离机制

**问题**：bili-api 模块有需要真实网络和 B 站凭证的集成测试，也有纯单元测试。最初用 JUnit 5 `@Tag("integration")` 机制分离，但存在两个痛点：
1. Android Studio 右键运行单个集成测试时，`--tests` 过滤器与 `includeTags`/`excludeTags` 冲突，报 `No tests found`
2. 集成测试和单元测试混在同一个 `src/test/` 目录中，靠 `@Tag` 注解区分不直观

**解决方案**：改用 Gradle 自定义 source set，按物理目录分离：

```
bili-api/src/
├── main/kotlin/             ← 正式代码
├── test/kotlin/              ← 纯单元测试（MockK，无网络）
└── integrationTest/kotlin/   ← 集成测试（真实网络 + 凭证）
```

```kotlin
// bili-api/build.gradle.kts
sourceSets {
    create("integrationTest") {
        compileClasspath += sourceSets.main.get().output + sourceSets.test.get().output
        runtimeClasspath += sourceSets.main.get().output + sourceSets.test.get().output
        kotlin.srcDir("src/integrationTest/kotlin")
        resources.srcDir("src/integrationTest/resources")
    }
}

configurations {
    named("integrationTestImplementation") { extendsFrom(testImplementation.get()) }
    named("integrationTestRuntimeOnly") { extendsFrom(testRuntimeOnly.get()) }
}

tasks.named<Test>("test") {
    useJUnitPlatform()
}

val integrationTest = tasks.register<Test>("integrationTest") {
    useJUnitPlatform()
    testClassesDirs = sourceSets.getByName("integrationTest").output.classesDirs
    classpath = sourceSets.getByName("integrationTest").runtimeClasspath
    maxParallelForks = 1
    forkEvery = 1
}
```

**关键设计点**：

1. **`extendsFrom(testImplementation)`**：让 `integrationTestImplementation` 自动继承所有测试依赖（JUnit、MockK、Truth 等），无需重复声明
2. **`compileClasspath += sourceSets.test.get().output`**：集成测试可以访问单元测试中的 helper/夹具代码
3. **`forkEvery = 1`**：每个测试类单独 fork JVM，避免 `BiliHttpApi` 单例状态污染
4. **不需要 `@Tag` 注解**：目录分离后，`test` task 天然只跑 `src/test/`，`integrationTest` task 天然只跑 `src/integrationTest/`

**运行命令**：
- `./gradlew :bili-api:test` — 只跑单元测试
- `./gradlew :bili-api:integrationTest` — 只跑集成测试（需要凭证 + 网络）
- `./gradlew :bili-api:integrationTest --tests "*CoinRepositoryTest*"` — 跑指定集成测试类
- Android Studio 右键 → Run — IDE 自动识别 source set，`--tests` 过滤器正常工作

#### 11.9.2 @Test 方法不要用表达式体

⚠️ **注意**：`@Test` 方法不要写成表达式体（`fun \`x\`() = runBlocking { ... }`）。表达式体若以 `kotlin.Result`（如 `runCatching{...}.onFailure{...}`）收尾，方法会被编译成 `Object` 返回的 mangled 名，Gradle `--tests` 发现不到而报 `No tests found`。应写成块体（`fun \`x\`() { runBlocking { ... } }`）让方法编译回干净的 `void`。

#### 11.9.3 BiliHttpApiTest 参数迁移

**问题**：`BiliHttpApi` 的接口函数（如 `getVideoPlayUrl`）迁移后移除了 `sessData`/`dedeUserID` 参数（改用 `injectCookies` 拦截器统一注入），但测试代码仍在传这些参数，导致编译错误。

**解决方案**：在 `@BeforeAll` 中设置 `BiliHttpApi` 的字段，移除调用处的参数：

```kotlin
companion object {
    @JvmStatic
    @BeforeAll
    fun setup() {
        BiliHttpApi.init(BUVID)
        BiliHttpApi.sessData = SESSDATA
        BiliHttpApi.mid = UID
    }
}
```

### 11.10 播放器多 ViewModel 协调与切集时序

#### 11.10.1 切集时弹幕/字幕不重载

**问题**：`playNewVideo` 只更新了 `PlayerViewModel` 的 uiState 和播放地址，但 `DanmakuViewModel` 和 `SubtitleViewModel` 完全不知道视频切换了，旧弹幕/字幕残留屏幕。

**原因**：5-way ViewModel 拆分后，各 ViewModel 独立，`PlayerViewModel` 无法直接调用 `DanmakuViewModel.loadDanmaku()`。UI 层（`VideoPlayerScreen`）需要充当协调者。

**解决方案**：`PlayerViewModel` 暴露 `videoSwitchEvent: SharedFlow<VideoSwitchEvent>`，UI 层收集后协调重载：

```kotlin
// PlayerViewModel
private val _videoSwitchEvent = MutableSharedFlow<VideoSwitchEvent>(extraBufferCapacity = 1)
val videoSwitchEvent = _videoSwitchEvent.asSharedFlow()

data class VideoSwitchEvent(val aid: Long, val cid: Long)

fun playNewVideo(newVideo: VideoListItem) {
    // ... 更新状态 ...
    viewModelScope.launch { _videoSwitchEvent.emit(VideoSwitchEvent(newVideo.aid, newVideo.cid)) }
}

// VideoPlayerScreen
LaunchedEffect(Unit) {
    playerViewModel.videoSwitchEvent.collect { event ->
        danmakuViewModel.clearDanmaku()
        danmakuViewModel.loadDanmaku(event.cid)
        danmakuViewModel.loadDanmakuMask(event.aid, event.cid)
        subtitleViewModel.clearSubtitle()
        subtitleViewModel.loadSubtitleList(event.aid, event.cid)
    }
}
```

#### 11.10.2 lastPlayedCid 不匹配导致断点续播错误

**问题**：多 P 视频中，B 站返回的 `history.lastPlayedCid` 是上次观看的 CID（可能是 P2），`history.progress` 是 P2 的进度。如果当前播放的是 P1，直接应用 `progress` 会把 P2 的进度 seek 到 P1 上。

**解决方案**：仅在 `historyCid == currentCid` 时才应用断点续播：

```kotlin
val historyCid = videoInfoRepository.lastPlayedCid.value
val historyTime = videoInfoRepository.lastPlayedTime.value
if (historyCid == _uiState.value.cid && historyTime > 0) {
    _uiState.update { it.copy(lastPlayed = historyTime) }
}
```

#### 11.10.3 切视频时旧 playData 泄漏

**问题**：`playNewVideo` 未清空 `playData`，新视频加载失败时 `resolveMediaUrls` 会使用旧 `playData` 返回错误 URL，导致播放旧视频流。

**解决方案**：`playNewVideo` 开头清空 `playData = null` 并重置全部 UI 状态（画质/编码/音频列表等）。

#### 11.10.4 isBuffering 错误时未清除

**问题**：`loadVideoWithResources` 的 catch 块和 `onError` 回调都未清除 `isBuffering`，加载失败后 UI 永远显示 loading 转圈。

**解决方案**：所有设置 `PlayerState.Error` 的地方同时 `isBuffering = false`。

#### 11.10.5 SubtitleViewModel 内联 HttpClient

**问题**：`SubtitleViewModel` 直接 `HttpClient(OkHttp)` 创建新实例，绕过了 Hilt DI，每次选择字幕都创建新 client，连接池无法复用。

**解决方案**：在 `NetworkModule` 中 `@Provides` 共享 `HttpClient` 单例，构造注入到 `SubtitleViewModel`。

#### 11.10.6 弹幕 play/pause 未与播放器同步

**问题**：5-way ViewModel 拆分后，`DanmakuViewModel` 的 `play()`/`pause()` 从未被调用，弹幕不随播放器播放/暂停而动。

**原因**：`PlayerViewModel` 无法直接调用 `DanmakuViewModel` 方法，UI 层（`VideoPlayerScreen`）需要充当协调者。

**解决方案**：在 `VideoPlayerScreen` 中添加 `LaunchedEffect` 监听播放器状态，同步调用 DanmakuViewModel：

```kotlin
// 运行同步：视频播放中且未缓冲时弹幕运行，其余情况（暂停/出错/结束/缓冲）暂停
LaunchedEffect(uiState.playerState, uiState.isBuffering) {
    if (uiState.playerState == PlayerState.Playing && !uiState.isBuffering) {
        danmakuViewModel.play()
    } else {
        danmakuViewModel.pause()
    }
}

// 倍速同步
onPlaySpeedChange = { speed ->
    playerViewModel.updatePlaySpeed(speed)
    danmakuViewModel.updateSpeed(speed)
}
```

seek 无需单独同步：弹幕引擎时钟由进度喂入（`onVideoPositionChanged`）按位置跳变自动对齐，见 11.10.9。

#### 11.10.7 直接进播放器时 cid=0 导致 playurl 请求错误

**问题**：`showVideoInfo=false` 时点击视频卡片直接进播放器，但推荐流返回的数据不含 `cid`（或 `cid=0`），播放器用 `cid=0` 调 playurl API 返回"请求错误"。

**原因**：推荐流 API (`/x/web-interface/index/top/feed/rcmd`) 不返回 `cid` 字段，`cid` 需要从视频详情 API 获取。但 `PlayerScreens.kt` 中弹幕/字幕/playurl 在 `loadVideoDetail()` **之前**就用 `route.cid=0` 调用了。

**解决方案**：调整 `PlayerScreens.kt` 中的加载顺序 — 先 `loadVideoDetail()` 获取正确 cid，再用 `actualCid` 加载弹幕/字幕/playurl：

```kotlin
// PlayerScreens.kt LaunchedEffect 内
playerViewModel.init(aid = route.aid, cid = route.cid, ...)
playerViewModel.initVideoPlayer(context)
danmakuViewModel.init()
// 先加载详情，获取正确 cid
playerViewModel.loadVideoDetail(route.aid, route.bvid)
// 再用正确 cid 加载弹幕/字幕
val actualCid = playerViewModel.uiState.value.cid
danmakuViewModel.loadDanmaku(actualCid)
danmakuViewModel.loadDanmakuMask(route.aid, actualCid)
subtitleViewModel.loadSubtitleList(route.aid, actualCid)
// 最后加载播放流
playerViewModel.loadVideoWithResources()
```

同时 `PlayerViewModel.loadVideoDetail()` 必须更新 `_uiState.cid`：

```kotlin
suspend fun loadVideoDetail(aid: Long, bvid: String = "") {
    videoInfoRepository.loadVideoDetail(aid, getApiType(), bvid)
    videoInfoRepository.videoDetail.value?.let { detail ->
        _uiState.update {
            it.copy(
                cid = detail.cid,  // 更新为正确 cid
                authorMid = detail.author.mid,
                authorName = detail.author.name,
            )
        }
    }
    // ... 断点续播逻辑 ...
}
```

#### 11.10.8 播放器↔详情页路由：保留播放器 + 播放器单例

**目标行为**：
- 播放器内点“详情”**始终在播放器之上新开详情页**，播放器保留（返回后可继续播放）；即使下层已是详情页也再开一层，保证“从播放器打开详情”语义一致。
- 浏览链路（`详情 → 播放 → 播放器 → 详情 → 推荐详情`）全部保留，可逐步返回原始播放器。
- 点播放（含 `showVideoInfo=false` 时相关视频直接播放）统一走 `NavController.navigateToVideoPlayer(route)`，**保证返回栈中只有一个播放器**。旧播放器之上还开着页面时（从播放器进入的 UP 主页、详情页，以及从它们继续进入的页面），这些页面按原顺序放回到新播放器之下，返回会回到刚才所在的页面（#366）；放回去的页面是新的返回栈条目，返回时重新加载。不要自己手写 `popUpTo<VideoPlayerRoute>`。

**历史坑**：曾把 `onGoToVideoDetail` 改成无条件 `popBackStack()`，在“直进播放器”（`showVideoInfo=false`，来源→播放器，无下层详情页）时会误退出到来源页而非打开详情。现统一由 `NavController.navigateToVideoDetailFromPlayer(aid)` 处理（恒 `navigate(VideoDetailRoute)`）。

**关键辅助**（`app/ui/navigation/`）：
- `navigateToVideoDetailFromPlayer(aid)` — 播放器内打开详情
- `navigateToVideoPlayer(route)` — 所有「进入点播播放器」的导航都必须经过这里（见上）
- `navigateFromVideoCard(data, forceDetail)` — 视频卡统一导航：番剧（有 EP ID）→ 番剧详情；否则按 `showVideoInfo` 进详情，或经 `navigateToVideoPlayer` 直进播放器；`forceDetail=true` 用于卡片“详情”操作
- `navigateToVideoById(input)` — 搜索提交入口（上游的写法）：输入是 BV 号、AV 号或视频链接时直接打开视频详情页并返回 true，不看 `showVideoInfo`；否则返回 false、不发生导航，由调用方进搜索结果页

#### 11.10.9 断点续播/切集后弹幕引擎时钟不对齐（长时间无弹幕）

**问题**：点开有观看历史的分 P（断点续播生效）或播放器内切集后，弹幕长时间空白或整体错位；手动拖一下进度条又恢复正常。首次观看（从 0 播放）则一切正常。

**根因**：akdanmaku 引擎是**自计时**实体（`DanmakuTimer` 从 0 起步、独立推进，`DataSystem` 按引擎时钟的时间窗二分选取弹幕渲染），而修复杂度此前被表达为“引擎自由走 + UI 在个别入口记得单独 seek”（仅用户 `onGoTime` 同步）。断点续播 seek 在 `PlayerViewModel.onPlay` 内部发生、切集后引擎时钟残留在旧视频位置，两者都绕过了该入口。叠加分段加载只加载目标段附近（时钟在 0 时第 1 段根本没加载），引擎窗口内无数据可渲染且不会自愈——引擎时钟要按真实时间“爬”进已加载分段才恢复。

**解决方案（结构性修复，不逐入口打补丁）**：把“引擎时钟 = 视频位置”收敛为进度喂入通道的不变量。UI 层本就以 10Hz 把 `seekerState.currentTime` 喂给 `DanmakuViewModel.onVideoPositionChanged()`，该方法除驱动分段加载外，还检测位置与引擎时钟的偏差，超过阈值（500ms，高于采样抖动、低于可感知错位）即自动 `seekTo` 引擎。任何改变视频位置的路径（断点续播、切集、用户 seek、回到开头、循环重播，含未来新增入口）自动被覆盖，无需各自记得通知弹幕。原 `DanmakuViewModel.seekTo()` 因失去存在意义而删除；seek 时的引擎暂停由缓冲同步（`isBuffering`）承接。

#### 11.10.10 断点续播：prepare 之后、起播之前 seek

原先等到第一帧渲染完（播放器 `onPlay` 回调）才 seek 到续播点：观众先看到片头闪一下再跳走，开头那段也白缓冲一遍。应在 `executePlayback` 里 `prepare()` → `seekTo(续播点)` → `start()`，播放器直接从续播点开始缓冲和起播。

#### 11.10.11 `isPlaying` 在缓冲期间恒为 false，不能当作「用户是否要播放」

**问题**：重新缓冲时 ExoPlayer 的 `isPlaying` 为 false（`playWhenReady` 仍为 true）。用 `isPlaying` 判断播放/暂停的代码会把缓冲当成已暂停：

- 缓冲期间按暂停键无效（走成了 `start()`）
- 打开评论面板、切到后台时的暂停不生效，缓冲一结束就在后台出声
- 播放器的 `onPause` 回调（`onIsPlayingChanged(false)`）在重新缓冲时也会触发，界面被显示成暂停态

**解决方案**：ViewModel 自己维护播放意图 `playbackWanted`（ExoPlayer 的 `playWhenReady` 语义），由用户操作入口（`pausePlayback` / `resumePlayback` / `togglePlayPause` / 发起加载）和 `onPlay` 回调维护：

- `togglePlayPause` 以它为准；`pausePlayback` 无条件调用 `player.pause()`（缓冲期间也能暂停）并直接把状态落成暂停
- `onPause` 回调只在 `playbackWanted == false` 时才置为暂停态
- 起播时尊重意图：加载期间用户按了暂停或离开了播放页，`executePlayback` 停在首帧不起播；数据就绪时若用户已暂停，`onReady` 收起转圈
- 任何会 `start()` 播放器的自动逻辑（如缓冲换线重播）触发之前都要核对 `playbackWanted`

#### 11.10.12 播放中缓冲换线（#339）

起播测速只取文件开头，之后的吞吐掉下来时不会报错，只会表现为持续或反复缓冲，原先只有报错才换 CDN。`PlayerViewModel.evaluateBuffering` 在起播后的缓冲上判断两个信号：单次缓冲超过 8 秒、30 秒内重新缓冲 3 次。实现要点：

- **起播阶段豁免**：用 `playbackStarted` 标记「当前媒体源出过画面」，换源重播后清零
- **拖动豁免**：`seekToTime` / `backToStart` 置 `seekRebufferExpected`，消耗掉紧接着的那次缓冲；标记由一次性 `delay` 任务在 3 秒后作废（拖到已缓冲的位置不会产生缓冲，标记不能一直留着）
- **滑动窗口不用时钟**：每个事件加一个标记并 `launch { delay(窗口); 移除标记 }`，窗口内标记的个数就是次数。全部走虚拟时间，测试里 `advanceTimeBy` 即可，不需要注入时钟
- **计时任务到点后先把引用置空再换线**：换线重播会取消「上一个计时任务」，不先摘掉会把自己取消
- 暂停时取消计时，恢复时若仍在缓冲要重新起算（播放器不会重发 `onBuffering`）

#### 11.10.13 取流不等详情：路由带着 cid 进来时并发起播

**问题**：起播前先等详情、历史、字幕、弹幕接口一个个返回，等于每看一个视频都白等几个网络往返。

**解决方案**：路由带着 cid（从详情页、历史、选集进来）时，`PlayerScreens` 先 `startVideoDetailLoad(…, playbackAlreadyRequested = true)` 再 `initVideoPlayer`，随后不等详情直接 `loadVideoWithResources()`：取流与详情并发。详情页两分钟内刚加载过的视频（`VideoInfoRepository.isDetailFresh`）直接复用，不再请求。cid 为 0 的入口（推荐卡片直进）没有 cid 可用，仍然先等详情。

#### 11.10.14 详情比取流晚到：补上断点进度，身份变了就重取

详情可能改变取流的身份：经普通视频入口进来的番剧分集（`redirect_url` 指出分集 ID，§11.8.8），或者列表项没带 cid。`loadVideoDetail(playbackAlreadyRequested = true)` 算出 `streamIdentityChanged`，为真就按新身份重取一次：

- 画面已经出来了一会儿、又没有历史进度：按当前位置重取，不退回开头（已播位置写进 `lastPlayed`）。
- 按旧身份取流已经失败：失败会收起播放意图（`failPlayback`），那不是用户暂停，重取前把意图接回来。
- 身份没变：只补断点进度（`applyLateResume`）。观众已经看了超过 5 秒就不再往回跳。

**测试**：`PlayerViewModelTest` 的「起播链路：取流不等详情」一组。

#### 11.10.15 进度上报只认已经装进播放器的那个视频

切到新视频之后、它装进播放器之前，`player.currentPosition` 还是上一个视频的位置。`loadedVideo` 记下最近一次 `playUrl` 的 (aid, cid)，`syncProgress` 先核对它等于当前状态的 (aid, cid)，不等就直接返回，不把上一个视频的进度记到新视频名下。

#### 11.10.16 换 CDN 兜底不受「自动选源」开关限制

`Prefs.autoSelectCdn` 只决定候选地址要不要测速排序。`officialCdnCandidates`（过滤 mcdn、szbdyd、IP 直连，全被过滤则保留原列表）产出的候选始终留给报错回退与缓冲换线（§11.10.12）用，关掉开关不等于放弃兜底。视频、音频两路并发测速；测速期间换过档的结果一个字段都不能落，否则之后的换线会拿旧候选重播。

#### 11.10.17 自动连播的倒计时里预取下一集

`prefetchNextPlayData` 只在连播倒计时期间给马上要播的那一集多打一次取流接口，切换过去时不必再等。预取结果按 (aid, cid, epid, 接口类型) 匹配当前请求才复用，换视频时清空。给每个看过的视频都预取只会白白增加风控的机会。


### 11.11 TV Material3 触屏适配

#### 11.11.1 tvClickable/tvSelectable 不处理触屏事件

**问题**：TV Material3 的 `tvClickable()` / `tvSelectable()` 仅处理 D-Pad Enter 键事件，不含 `pointerInput`，触屏点击完全无效。

**原因**：TV Material3 设计目标是 D-Pad 遥控器，触屏手势需要额外补充。

**解决方案**：`core/focus/TouchClickable.kt` 提供 `Modifier.touchClickable()` 扩展：

```kotlin
fun Modifier.touchClickable(
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
): Modifier = composed {
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnLongClick by rememberUpdatedState(onLongClick)
    val hasLongClick = onLongClick != null
    val focusRequester = remember { FocusRequester() }

    this
        .focusRequester(focusRequester)
        .pointerInput(hasLongClick) {
            detectTapGestures(
                onTap = {
                    runCatching { focusRequester.requestFocus() }
                    currentOnClick()
                },
                onLongPress = if (hasLongClick) { { ... } } else { null },
            )
        }
}
```

**关键要点**：

1. **不能用同一 modifier 链叠加多个 `pointerInput`**：`clickable` + `pointerInput(detectTapGestures)` 会导致内层消费 DOWN 事件，外层跳过。只能用单个 `pointerInput`
2. **`composed` + `rememberUpdatedState`**：确保回调始终为最新值
3. **触屏点击请求焦点**：通过 `FocusRequester.requestFocus()` 使焦点驱动逻辑（如 Tab 切换）在触屏模式下正常工作
4. **使用方式**：在 TV Material3 组件的 `onClick` 参数外，同时添加 `Modifier.touchClickable(onClick = ...)` 补充触屏支持

#### 11.11.2 Vector Drawable tint 不解析

**问题**：原版 BV 的 vector drawable XML 带有 `android:tint="?attr/colorControlNormal"`，在 Compose 中不解析为正确颜色，图标不可见。

**解决方案**：在 `Icon` 组件上显式指定 `tint = Color.White`：

```kotlin
Icon(
    painter = painterResource(id = iconRes),
    contentDescription = ...,
    tint = Color.White,  // 显式指定，不依赖 XML 中的 tint
)
```

#### 11.11.3 播放器设置菜单三级展开需手动更新焦点状态

**问题**：设置菜单（画质/弹幕/字幕）的二级菜单点击展开三级菜单时，三级菜单不可见或焦点不正确。

**原因**：二级菜单的 `onClick` 只展开了三级菜单的可见性，未通知父组件焦点状态变化。

**解决方案**：在二级菜单的 `onClick` 中增加 `onFocusStateChange(MenuFocusState.Items)`：

```kotlin
// PictureMenu.kt / DanmakuMenu.kt / ClosedCaptionMenu.kt
MenuItem(
    title = ...,
    onClick = {
        // 展开三级菜单
        onExpandChange(...)
        // 通知父组件焦点进入 Items 状态
        onFocusStateChange(MenuFocusState.Items)
    },
)
```

#### 11.11.4 视频铺满溢出

**问题**：播放器使用 `RESIZE_MODE_FILL` + `.fillMaxSize().aspectRatio()`，视频被拉伸溢出屏幕。

**原因**：原版 BV 用 `RESIZE_MODE_FILL` + `.fillMaxHeight().aspectRatio()` 约束尺寸。newBV 误改为 `.fillMaxSize().aspectRatio()` 导致尺寸约束失效。

**解决方案**：改用 `RESIZE_MODE_FIT` + `.fillMaxSize()`，让 `PlayerView` 自己处理 letterbox：

```kotlin
// BvVideoPlayer.kt
resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT

// VideoPlayerScreen.kt
BvVideoPlayer(
    modifier = Modifier.fillMaxSize(),  // 不再手动 aspectRatio
    videoPlayer = videoPlayer,
)
```

#### 11.11.5 播放器手势抢事件导致按钮"点不动"

**问题**：播放器底部快捷按钮（TV Material3 `Surface` + `touchClickable`）点击无反应，反而把控制器收起；偶尔生效、偶尔不生效。

**原因**：`playerGestures` 挂在播放器根节点上，它在 `awaitPointerEvent(Main)` 中对**每个**移动事件调用 `change.consume()`（即使位移还没超过拖拽阈值），并且继续跟踪已经被子组件消费的按下事件。子组件 `detectTapGestures` 的 `waitForUpOrCancellation` 只要发现 change 被消费就判定手势取消，按钮点击被吞掉，父节点的单击逻辑接手（切换控制器显隐）。真实手指点按时几乎一定有 1~2px 抖动，所以表现为"按钮点不动"。

**解决方案**：

1. `awaitFirstDown(requireUnconsumed = false)` 之后先 `onUserInteraction()`（保证按钮点击也能续期自动隐藏），再判断 `firstDown.isConsumed` → 直接 `return@awaitEachGesture`，把整个手势让给子组件
2. 累计位移超过 `viewConfiguration.touchSlop` 之前**不消费**移动事件，超过后才判定方向并消费
3. 拖拽阈值统一用 `viewConfiguration.touchSlop`，不要硬编码 10px（低于系统 slop，点按抖动就会被判成拖拽）

**回归测试**：`PlayerGestureInteractionTest#tapWithJitter_onChildButton_stillClicks` 和 `#controllerButtonRow_isClickable`（直接组合 `ControllerVideoInfoBottom`，带 2px 抖动点击播放/暂停按钮）。撤掉上述修复后前者必然失败。

#### 11.11.6 播放器手势的其他细节坑

- **亮度/音量同构**：两者都按「竖直位移 / (容器高度 × `VERTICAL_DRAG_RANGE_RATIO`)」换算成满量程比例，再各自加到 float 状态上（亮度写窗口属性、音量按比例四舍五入成系统整数格）。不要用固定像素或逐帧取整（`deltaY / 80` 每帧恒为 0，音量滑不动）
- **单击立即派发**：手写双击判定时若单击立即执行，双击暂停会先切一次控制器。单击应延迟 `viewConfiguration.doubleTapTimeoutMillis` 派发，双击时取消待派发的单击
- **亮度调节**：`window.attributes.screenBrightness` 作用于整个窗口，退出播放器**不做**还原（与官方 App 行为一致，实测不需要）；首次调节从系统亮度起跳，不要固定 0.5
- **长按倍速**：用协程 `delay(viewConfiguration.longPressTimeoutMillis)` 计时，抬手或开始拖动时结束；在 `finally` 里恢复倍速，避免播放器销毁时倍速残留
- **`pointerInput(Unit)` 闭包陈旧**：手势 modifier 用 `Modifier.composed` + `rememberUpdatedState` 包裹回调。否则 `pointerInput(Unit)` 只在首次组合时捕获回调，后续重组（如倍速变化）读到的都是旧值

### 11.12 直播播放器与弹幕 WebSocket

#### 11.12.1 HLS 直播流 #EXT-X-START 导致 BEHIND_LIVE_WINDOW

**问题**：直播播放几秒后报 `ERROR_CODE_BEHIND_LIVE_WINDOW` 错误。

**原因**：B 站直播 HLS playlist 包含 `#EXT-X-START` 标签，ExoPlayer 解析后会 seek 到该标签指定的偏移位置（通常是直播流开头），导致播放位置落后于直播窗口。

**解决方案**：
1. 自定义 `HlsPlaylistParserFactory`，在解析前剥离 `#EXT-X-START` 行
2. 在 `ExoMediaPlayer.onPlayerError()` 中检测 `ERROR_CODE_BEHIND_LIVE_WINDOW`，自动调用 `seekToDefaultPosition()` + `prepare()` 恢复（内部处理，不暴露到抽象层）

```kotlin
// ExoMediaPlayer.kt
override fun onPlayerError(error: PlaybackException) {
    if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
        mPlayer?.seekToDefaultPosition()
        mPlayer?.prepare()
        return
    }
    mPlayerEventListener?.onError(error)
}
```

#### 11.12.2 getDanmuInfo 需要 WBI 签名

**问题**：`getLiveDanmuInfo` 返回 `code=-352`（风控），弹幕 WebSocket 无法获取 token。

**原因**：B 站对 `/xlive/web-room/v1/index/getDanmuInfo` 接口要求 WBI 签名（`w_rid` + `wts`），但该路径不含 `wbi` 关键字，`encApiSign()` 拦截器不会自动签名。

**解决方案**：
1. 在 `encApiSign()` 的 `isWbiRequest` 判断中显式添加 `getDanmuInfo` 路径
2. 请求参数添加 `type=0` 和 `web_location=444.8`

```kotlin
// ApiSign.kt
val isWbiRequest =
    request.url.encodedPath.contains("wbi") ||
        request.url.encodedPath.contains("/xlive/web-room/v1/index/getDanmuInfo")

// BiliLiveHttpApi.kt
client.get("/xlive/web-room/v1/index/getDanmuInfo") {
    parameter("id", roomId)
    parameter("type", 0)
    parameter("web_location", "444.8")
}
```

#### 11.12.3 Ktor WebSocket 发送 auth 后立即 EOF

**问题**：WebSocket 连接成功，发送 auth 包后服务器立即断开（`java.io.EOFException`）。

**原因**：Ktor 的 WebSocket 插件对 HTTP 升级请求的头注入支持不完善，`BiliUserAgent` 插件的 `onRequest` 回调可能不作用于 WebSocket 握手请求，导致缺少 `Referer` / `Origin` 头，B 站服务器拒绝连接。

**解决方案**：放弃 Ktor WebSocket，改用 OkHttp `WebSocket` API 直接构建请求，显式设置 `Referer: https://live.bilibili.com/` 和 `Origin: https://www.bilibili.com`（注意 Origin 是 `www.bilibili.com` 不是 `live.bilibili.com`）：

```kotlin
val request = Request.Builder()
    .url(url)
    .header("User-Agent", webUserAgent)
    .header("Referer", "https://live.bilibili.com/")
    .header("Origin", "https://www.bilibili.com")
    .build()
wsClient.newWebSocket(request, listener)
```

#### 11.12.4 弹幕 WebSocket auth 响应未校验

**问题**：auth 失败时不报错，心跳照样发送，但收不到弹幕。

**解决方案**：解析 `OP_AUTH_REPLY`（type=8）响应体 JSON，校验 `code == 0` 后才启动心跳。认证失败则不发心跳，等待重连。

#### 11.12.5 WebSocket 帧包含多个协议包

**问题**：B 站弹幕服务器会将多个协议包拼接在同一个 WebSocket 帧中发送，只读第一个包会丢失后续弹幕。

**解决方案**：在 `handlePacketBytes` 中循环读取，按 `packetLength` 偏移，直到帧数据耗尽。压缩包（protover 2/3）解压后递归处理内嵌包。

#### 11.12.6 重连时频繁调用 getDanmuInfo 触发风控

**问题**：弹幕 WebSocket 断连后自动重连，每次重连都重新调用 `getLiveDanmuInfo` API（需 WBI 签名），频繁调用触发 -352 风控，导致 token 获取失败，弹幕永久停止。

**原因**：原实现中 `connectOnce()` 每次都调 `getLiveDanmuInfo`，且重连逻辑存在缺陷——`onFailure` 回调不会中断 `while(isActive) { delay(2000) }` 循环，导致重连实际上从未触发，WebSocket 死了就死了。

**解决方案**（参考 blbl 项目 `LiveMessageClient`）：

1. **token 只获取一次**：首次连接调 `getDanmuInfo` 获取 token + hosts 并缓存，后续重连复用缓存值
2. **仅在 auth 失败时刷新 token**：auth 返回 `code != 0` 时标记 `needRefreshToken`，下次重连重新调 `getDanmuInfo`
3. **host 轮换**：每次重连切换到下一个 host，避免一直连同一个已断开的服务器
4. **指数退避**：1s → 2s → 4s → 8s → 10s 封顶
5. **6 秒 auth 超时**：发送 auth 包后设 6 秒超时，超时关闭连接触发重连
6. **正确断连信号**：用 `CompletableDeferred` 替代 `while(delay)` 循环，`onClosed`/`onFailure` 回调完成 signal，重连循环 `await()` 后执行退避重连

#### 11.12.7 断流自动恢复

直播的连接经常被 CDN 掐断（签名地址过期、节点抖动、主播推流中断重连），以前一断就进错误态，要用户自己按重试。

**哪些情况重连**：播放器报的网络类错误与「落后于直播窗口」（`isRecoverableLiveError`），以及流结束（`onEnd`——直播流不会正常播完，不是被掐了连接就是主播下播了）。解码、音频管线的错误换地址没用，照旧直接报错。

**怎么重连**（`LivePlayerViewModel.scheduleRecovery`）：按 `RECOVERY_DELAYS_MS`（1、2、4 秒）退避后重新进房，次数用完才报「连接中断，请检查网络或切换线路」。

- 重连前先查一次房间状态：主播已经下播（`liveStatus == 0`）就直接说明，不再重连。
- 房间在播却拿不到流：抛给失败分支接着退避重试，不能停在这里（第一版就漏了这一处，被用例逮到）。
- 重新起播后稳定播放 30 秒才把次数清零，连着断的流不会无限重连。
- 用户动手（刷新、换画质、换线路）或离开直播间，次数从头算。
- 暂停着的重连只载入、不起播（播放意图同样生效）。
- 重连期间 `reconnectAttempt` 大于 0，界面把转圈旁的文案换成「连接中断，正在重连（n/3）」；报错时清零。

**测试**：`LivePlayerRecoveryTest` 的「断流自动恢复」一组。

#### 11.12.8 进房时房间信息不挡起播

`getRoomInit` 之后，房间信息（标题、分区、在线人数、主播入口）与流地址都只依赖真实房间号：`loadRoomInfo` 另起协程去取，主流程直接取流起播。房间信息拿不到不影响看直播——记一条警告，界面继续用进房时带进来的标题和封面。结果回来时核对整轮加载的代次（取消 + 代次两层），被刷新取代的那一轮直接丢弃。

#### 11.12.9 拿不到流地址时按房间状态说明原因

一律报「获取直播流地址失败」的话，主播没开播和出了故障分不开。`noStreamMessage(roomInit)` 依次看：封禁（`isLocked`）、隐藏（`isHidden`）、需要房主密码（`encrypted` 且未验证），再是未开播（`liveStatus == 0` →「主播暂时离开了，稍后再来看看」），其余才报拿不到流地址。

#### 11.12.10 直播画质跨直播间记住

`Prefs.liveQuality` 存档位标识（`LiveQuality.key`，qn * 100 + hdrType * 10 + eotf）。这一场选过就用这一场的（`currentQuality`），否则沿用上次在别的直播间选的；对方没有这一档时服务端给最接近的，`resolveCurrentKey` 保证选中态对应实际下发的档位。


### 11.13 弹幕分段加载与引擎收编

#### 11.13.1 akdanmaku `updateData` 是增量追加而非全量替换

**问题**：akdanmaku（Frost819 fork 1.0.4）的 `DanmakuPlayer.updateData()` 底层调用 `DataSystem.addItems()`，是**增量追加**语义。切视频时调用 `updateData(emptyList())` 什么都不做，旧视频弹幕残留在 `sortedData` 中，播放到对应时间点时会错误显示。

**解决方案**：收编引擎源码（`danmaku-engine/` 模块），新增 `DanmakuPlayer.clearData()` + `DataSystem.clearData()`（清空数据列表、pending 队列、idSet、当前切片窗口并移除全部实体）。切视频必须调 `clearDanmaku()` → `danmakuPlayer.clearData()`。

#### 11.13.2 引擎源码收编到 danmaku-engine 模块

**背景**：分段加载需要修改引擎（清空 API），维护独立 fork 版本成本高，直接把 AkDanmaku 1.0.4 源码（125 文件）收编进 `danmaku-engine/` 模块。

**要点**：
1. **包名保持 `com.kuaishou.akdanmaku`**：便于对照上游更新，不做包名重构
2. **依赖**：gdx 1.12.0 + ashley 1.7.4（登记 `libs.versions.toml`），`jniLibs/` 的 libgdx.so 与原 AAR 打包等价
3. **AGP 9 的 `BuildConfig`**：模块启用 `buildFeatures { buildConfig = true }`，生成类在 namespace 包下（`dev.frost819.newbv.danmaku.engine.BuildConfig`），vendored 的 `Trace.kt` 需改 import
4. **detekt 豁免**：第三方源码不参与 detekt（根 `build.gradle.kts` 按 `project.name == "danmaku-engine"` 禁用），ktlint 保持开启
5. 升级上游时重新拷贝 `library/src/main/java` + `jniLibs`，重新应用差异（见 `danmaku-engine/README.md`）

#### 11.13.3 分段大小不要硬编码，用 dm/view 元数据

**问题**：弹幕分段每段时长通常为 6 分钟，但硬编码会在服务端调整 `pageSize` 时失效，且无法做越界 clamp（请求超出总段数的分段浪费请求）。

**解决方案**：加载弹幕前先调 Web `/x/v2/dm/web/view`（非 WBI，无需签名），从 protobuf `DmWebViewReply.dmSge` 取 `pageSize`（毫秒）与 `total`；失败回退默认 360_000ms。注意 **App gRPC 的 `DmViewReply` 不含 `dmSge` 字段**，元数据固定走 Web 通道。`dmSge` proto 已存在于 `bili-api-grpc` 的 `dm.proto`（`DmWebViewReply`），无需新增 proto。

#### 11.13.4 分段加载触发用响应式 Flow 而非轮询

**问题**：fantasytyx/bv 用 `while(isActive) { loadSegment(); delay(15s) }` 轮询驱动分段加载，ViewModel 内自调度循环会让测试的 `advanceUntilIdle` 无限推进（踩坑 11.5.4 同源问题）。

**解决方案**：
1. UI 层把 `seekerState.currentTime` 喂给 `DanmakuViewModel.onVideoPositionChanged()`（写 conflated StateFlow，10Hz 调用无成本；同时承担引擎时钟对齐，见 11.10.9）
2. VM 内 `currentTimeFlow.map { 段号 }.distinctUntilChanged().collectLatest { ensureSegments(it) }`——无循环、可 `advanceUntilIdle` 安全测试
3. 初始段定位：`loadDanmaku` 元数据就绪后启动 watcher，StateFlow 订阅即收到当前值，无需显式触发
4. `collectLatest` 自带防陈旧：段号变化时自动取消旧段的 in-flight 请求；切集用 generation 计数兜底

#### 11.13.5 ktlint 插件 12.x + AGP 9：Android 模块检查静默失效

**问题**：ktlint-gradle 插件 12.1.2 无法识别 AGP 9 的内置 Kotlin（不再应用 `org.jetbrains.kotlin.android`，上游 issue #1008），导致**所有 Android 模块（app/core/data/danmaku 等）的 `ktlintCheck` 实际只检查 .kts 文件**，Kotlin 源码从未被检查——只有 JVM 模块（bili-api）正常。JVM 模块全绿造成"全项目 lint 通过"的假象。

**发现契机**：danmaku-engine 收编后要求参与 ktlint 检查，发现其 ktlint 任务根本不存在。

**解决方案**：
1. 升级 ktlint 插件 12.1.2 → 14.2.0（14.1.0 起支持 AGP 9 内置 Kotlin，任务名变为 `ktlint{Variant}SourceSetCheck`）
2. 引擎从 1.0.1 → 1.5.0 后全项目暴露 ~8700 条存量违规（danmaku-engine ~4900 条中 4093 条是上游 2 空格缩进），经决策执行全库 `ktlintFormat` 一次性修复（独立格式化提交，368 文件）
3. `ktlintFormat` 遇 `cannot be auto-corrected` 会中断：需手动修复"双 KDoc/KDoc 后接注释"（文件级 KDoc 转普通块注释 `/* */` 即可）与超长行，再重跑
4. 升级注意：detekt 与 ktlint 配置互相独立；`.editorconfig` 需要为新引擎规则（如 `standard:no-consecutive-comments`）复核既有代码

#### 11.13.6 弹幕引擎暂停时停掉帧循环

**问题**：视频暂停（或缓冲）时 `DanmakuPlayer.pause()` 只冻结引擎时钟，帧循环照旧每帧跑一遍 `engine.act()` 并重绘静止的画面，白耗 CPU 与 GPU。暂停着没关播放器、或者线路卡在缓冲时，一直如此。

**解决方案**：`FrameLoop`（`danmaku-engine/.../ui/FrameLoop.kt`）登记「有没有一帧排出去还没执行」。`updateFrame` 里按 `paused` 决定还排不排下一帧：暂停就停在当前这一帧，`start()` 再接上。

- 恢复播放时循环可能还没走到「发现暂停」的那一帧，排着的帧不能重复排，否则一条循环变成两条、越恢复越多。
- 暂停时设置或尺寸变了，`requestFrame()` 主动跑一帧（更新实体 + 重绘一遍），画面才会更新；`updateConfig` 与尺寸变化的通知里已经带上。
- `stop()` 同样停循环。`FrameLoop` 只在跑帧回调的线程（ActionThread）上读写，不加锁。

**测试**：帧循环依赖 Choreographer 与工作线程，JVM 单测覆盖不到 `DanmakuPlayer` 的接线，只有 `FrameLoop` 有单测（`FrameLoopTest`）。接线改动要在盒子上实测：暂停时进程的 CPU 占用应明显下降。

#### 11.13.7 Web 分段的下载与解析在 IO 线程

`VideoPlayRepository.getDanmakuSegment` 的 Web 分支原先直接在调用方线程上下载并解析 protobuf，而调用方是 `viewModelScope`（主线程），一段弹幕多的有上万条。现在与 App 分支一样包在 `withContext(Dispatchers.IO)` 里；过滤与转换另在 `DanmakuViewModel.filterDispatcher` 上做。


### 11.14 主题与背景

#### 11.14.1 播放器留白变灰：嵌套 BVTheme 的 Surface 会重绘底色

**问题**：16:9 屏播放 4:3 视频，左右留白不是纯黑而是深灰（`#222222`）；`modifier.background(Color.Black)` 明明在，却不生效。

**原因**：`BVTheme` 内部用 `TvSurface` 铺底，其默认 `containerColor = colorScheme.surface`。深色主题下该值为 `BVColors.DarkSurface = #222222`。播放器为了在浅色应用下固定深色覆盖层文字，在 `VideoPlayerController`/`LivePlayerController` 内**嵌套**调用了一次 `BVTheme`，于是这层 `TvSurface` 在外层 `Box(background(Color.Black))` **之上**又铺了一层 `#222222`，4:3 画面两侧露出的就是它。原版 BV 是纯深色、全应用只在 Activity 根部调一次 `BVTheme`，播放器黑底直接盖在主题 Surface 之上，所以没有这个问题。

**解决方案（方案 B）**：给 `BVTheme` 增加 `surfaceColor: Color? = null` 参数（null = `colorScheme.surface`），播放器传 `Color.Black`：

```kotlin
BVTheme(themeMode = ThemeMode.Dark, density = ..., surfaceColor = Color.Black) { ... }
```

注意：`TvSurface` 的 `contentColor` 必须**显式**给 `colorScheme.onSurface`。`SurfaceDefaults.colors` 默认是 `contentColor = contentColorFor(containerColor)`；`ColorScheme.contentColorFor` 只对配色方案中已有的容器色配对，`Color.Black` 配不上会返回 `Unspecified`，composable 版 `contentColorFor` 再用 `takeOrElse { LocalContentColor.current }` 回退到**外层继承**的内容色（浅色 App 主题下是深色文字），叠在黑底上会看不见。原实现 `containerColor = colorScheme.surface` 恰好命中 `surface` 才自动得到 `onSurface`——**改 containerColor 会连带影响 contentColor 的自动配对**。

**备选**：① 在主题内层、content 之前再铺一层黑 Box（局部绕过）；② 让 `TvSurface` 恒透明、背景交给 `MainActivity` 的 `Surface`；③ 拆分"提供配色"与"绘制 Surface"两个 composable（最彻底）。当前只有 `MainActivity` + 两个播放器 Controller 三处调用 `BVTheme`，改动面很小。

### 11.15 B 站业务上的隐性约束

#### 11.15.1 默认收藏夹可以改名

默认收藏夹是注册时自动创建的，删不掉，id 在所有收藏夹里最小，但**标题可以被用户改掉**。按标题「默认收藏夹」去找，改过名的用户点收藏只会得到「未找到默认收藏夹」。用 `defaultFavoriteFolder()`（`util/FavoriteFolders.kt`）：先按标题找，找不到取 id 最小的那个，没有任何收藏夹才提示。

### 11.16 Media3 视频效果（VideoEffect）

端侧画质增强的算法与取舍见 [`player/README.md`](player/README.md)，这里只记接线上的坑。

#### 11.16.1 播放器只能在主线程访问：配置随地址带回主线程

**问题**：首次加载时 `resolveMediaUrls` 跑在 `Dispatchers.IO` 上，在里面调 `videoPlayer.setVideoEnhance(...)`，`ExoPlayer.setVideoEffects` 抛 `Player is accessed on the wrong thread`，开着增强时播放直接失败。

**原因**：ExoPlayer 的所有接口都校验应用主线程。单测发现不了：MockK 的 mock 不校验线程，而手动切档走的是主线程路径。

**解决方案**：IO 段只算配置，随 `MediaUrls.videoEnhance` 带回，由 `replayMedia` / `executePlayback` 在主线程 `playUrl` 之前下发。回归测试 `enhancement options reach the player on the main thread when a video is first loaded`：

- 在 mock 的 answer 里记录 `Thread.currentThread()`，断言与测试线程是**同一个对象**。比对线程名不行：协程调试信息会给同一个线程挂上不同的名字
- 首次加载路径依赖真实的 IO 线程，`advanceUntilIdle()` 管不到它，要轮询 `runCurrent()`（测试里的 `awaitOnMain`）

#### 11.16.2 效果管线生效时 Media3 不上报视频尺寸

`Player.getVideoSize()` 恒为 0×0，`onVideoSizeChanged` 不触发（1.8 的已知限制）。视频尺寸要从 `onTracksChanged` 的 `Format` 里取，`ExoMediaPlayer.videoWidth / videoHeight` 在播放器没上报时回退到它。画面布局不要依赖 `PlayerView` 按视频尺寸自适应——播放页是按轨道宽高比自己算 `aspectRatio` 的，不受影响。

#### 11.16.3 效果列表的时机、输出尺寸与丢帧计数

- `setVideoEffects` 至少要在 `prepare()` 之前调用过一次。规格未知时先下发「只锐化」，拿到规格后再改（之后可以在播放中改）
- 最后一个效果的输出会被按宽高比缩放进显示区域，差 1 像素也要多一次重采样。显示区域常是奇数（854×480 的视频在 1080P 屏上是 1920×1079），所以输出取最近的整像素、不强制取偶，相差不超过 2 像素就直接对齐
- 丢帧回调按累计数量攒批（每 50 帧一次），`elapsedMs` 是从起播或上一次回调算起的窗口时长。判断「GPU 跟不上」要看密度（每秒丢几帧），不能数次数

### 11.17 图片：按显示尺寸向 CDN 请求

#### 11.17.1 封面与头像一律走 `BiliImage`

**问题**：接口返回的封面是原图，直接交给 `AsyncImage` 会把整张原图下载下来再缩小。实测同一张图原图 570 KB，首页卡片大小的封面只需要 15 KB。

**解决方案**：`BiliImage`（`app/ui/component/BiliImage.kt`）按显示区域的像素尺寸换成 CDN 缩放后的地址，规则在 `util/BiliImageUrls.kt`。

- 固定尺寸的元素直接给 `minWidth` / `minHeight`，首帧就能发出请求；尺寸未知时不发请求，避免先下一张原图。
- 实测尺寸比请求时大（首次布局、调过界面缩放）会换成更大的图。
- `ContentScale.Crop` 时默认让 CDN 居中裁剪（`crop`），画面相同而传输更少；等比显示时不裁剪。
- 高度由图片自己决定的（铺满宽度的头图）用 `intrinsicHeight = true`，只按宽度缩放，此时不看实测高度。
- 只处理 B 站图片 CDN 上的地址，其它地址原样加载。

**测试**：`BiliImageUrlsTest`。
