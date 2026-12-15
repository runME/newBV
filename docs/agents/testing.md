# 测试规范与踩坑

> 本文是 [AGENTS.md](../../AGENTS.md) 的分册：§5 测试规范、§11.5 测试踩坑、§11.9 bili-api 集成测试与单元测试分离。章节号与拆分前一致，其余章节见根文件和 `docs/agents/` 下的其他分册；正文里写的「§x.y」都按原章节号引用。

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
    // mockk 把 JUnit Jupiter 带成编译期依赖：插桩测试用 JUnit4 runner，设备上用不到它，
    // 多份 META-INF/LICENSE.md 还会让测试 APK 的 mergeDebugAndroidTestJavaResource 失败
    androidTestImplementation("io.mockk:mockk-android:1.13.10") {
        exclude(group = "org.junit.jupiter")
    }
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

### 5.6 属性测试与模糊测试

纯函数（编码转换、签名、解析器）除了手写用例，还要用 Kotest 的属性测试跑一批随机输入，断言的是**不变量**和**坏数据不崩**。依赖：`io.kotest:kotest-property`（`libs.kotest.property`），`forAll` 是挂起函数，用例写在 `runTest { }` 里。

```kotlin
@Test
fun `av2bv then bv2av round-trips any aid below 2 to the 51st`() {
    runTest {
        forAll(Arb.long(1L until MAX_AID)) { aid ->
            AvBvConverter.bv2av(AvBvConverter.av2bv(aid)) == aid
        }
    }
}
```

写法上的坑（Kotest 6.2）：

- `Arb.int` / `Arb.long` / `Arb.string` / `Arb.byteArray` / `Arb.map` / `Arb.list` / `Arb.bind` 都是扩展函数，必须 `import io.kotest.property.arbitrary.*`，否则报未解析引用
- `Arb.byteArray(lengthArb, Arb.byte())`：第一个参数是长度生成器，第二个是元素生成器；`Arb.byteArray(range)` 这种写法不存在
- 不加 `runTest` 直接调 `forAll` 编译不过（它是 `suspend`）

已有的几组：

| 被测对象 | 文件 | 断言 |
|---|---|---|
| BV/AV 互转 | `bili-api` `util/AvBvConverterTest` 末尾「属性测试」一组 | 任意 `< 2^51` 的 aid 往返不变、输出总是合法 bvid、不同 aid 不碰撞；base58 字母表之外的 `bv2av` 不抛异常 |
| Wbi 签名 | `bili-api` `http/util/ApiSignTest` | `getMixinKey` 对任意长度输入都返回 32 位；`wbiRid` 对任意参数表都是 32 位十六进制 |
| 弹幕 protobuf / seg.so | `bili-api` `http/entity/danmaku/DanmakuSegFuzzTest` | 任意字节串喂给 `DanmakuData.fromString` 不抛异常（解析不了返回 null，调用方 `?.let`）；`zlibDecompress` 对坏数据抛明确异常，Inflater 在 `finally` 里 `end()` |
| 字幕解析 | `bili-subtitle` `SubtitleFuzzTest` | 任意文本喂给 `fromSrtString` 不抛异常（空串给空列表）；合法 SRT 的往返不变量 |

与 §11.9 一样：这些用例不碰网络，跑在普通 `./gradlew test` 里。

---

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
- 模拟「进程被回收后重进」用 `StateRestorationTester(composeRule)`：Compose 1.9 里它不是 `TestRule`，不能挂 `@Rule`（会报 `must return an implementation of MethodRule or TestRule`）；在它的 `setContent` 里读一个可替换的 ViewModel 变量，`emulateSavedInstanceStateRestore()` 会带着恢复出来的 saved state 重新执行内容 lambda，换上新 ViewModel 就等于「新进程 + 恢复的 Tab」（见 `RegionTabRestoreTest`）
- `TopNav` 的 Tab 选中靠焦点：先 `requestFocus()` 第一个 Tab，再 `performKeyInput { pressKey(Key.DirectionRight) }` 移到下一个。直接对非首个 Tab `requestFocus()` 落不下焦点（TabRow 的 focusRestorer 还没接管），`onSelectedChanged` 不会触发
- 要 mock final 的 ViewModel 得加 `androidTestImplementation(libs.mockk.android)`，见 §5.3.1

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

#### 11.5.20 验证 Ktor 流式响应：三个会卡死测试的坑

`BiliHttpApiDownloadTest` 用 MockEngine 验证「响应体没有被整段缓冲」（服务端先发一段、剩下的等测试放行）。写这个用例时在 Ktor 3.1.3 上连踩三个坑，表现都是**测试挂死而不是失败**：

- **`skipSavingBody()` 不省内存**：`client.get(url) { skipSavingBody() }` 返回前照样把整个响应体读进内存——`HttpStatement.fetchResponse` 无条件调用 `save(call)`，`skipSavingBody` 只是关掉「可重复读」的包装。真要流式只能走 `prepareGet(url).execute { response -> … }`，响应体只在块内有效，所以 `downloadAsStream` 的签名是块式的（`(InputStream) -> T`）。写「不会被整段缓冲」的用例时，不要被 `skipSavingBody` 这个名字骗了
- **`toInputStream()` 的 `read(b, off, 0)` 会阻塞**：`InputStream` 的契约是长度为 0 时立即返回 0，Ktor 3.1.3 的实现在缓冲区耗尽时照样 `awaitContent()`。而 `readNBytes` / `readBytes` 每读完一块都会调一次 `read(buf, n, 0)`，生产者一暂停就永远等下去；`withTimeout` 取消不了阻塞读，`runTest`/`runBlocking` 不会结束，Gradle 也不会报超时（没有 JUnit `@Timeout` 的话会一直挂着）。测试里用显式 `read(buf, off, len)` 且 `len > 0` 的辅助函数读流，并给用例加 `@Timeout` 兜底。走 okio（`InputStream.source().buffer()`）的产品代码不会传 0，不受影响
- **`writer(scope, autoFlush = true) { }` 的 `autoFlush` 被忽略**：内部固定 `ByteChannel()`，写完的数据留在写缓冲里，读端看不到。夹具里写完一段要显式 `channel.flush()` 再去等放行

排查这类挂死：`jstack` 看测试进程，栈顶停在 `BlockingKt.toInputStream$1.blockingWait` 就是第二、三条；停在 `SavedCallKt.save` 就是第一条。

---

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

#### 11.5.21 必须用 JDK 17 跑测试：JDK 25 下 MockK 的对象 mock 静默失效

项目锁定 JDK 17，但机器上默认的 `java` 可能是更新的 LTS（Mac 上 Homebrew 装的 OpenJDK 25）。用它跑 `./gradlew test` 时 **`mockkObject` 完全不生效**：`every { Prefs.xxx } returns …` 没有异常，读到的却是真实 DataStore 的值，`bili-api` 一下子挂 74 个用例，错误信息五花八门（找不到 `local.properties`、NPE、断言值不对），根本不像同一个原因。**跑任何测试前先 `export JAVA_HOME=<JDK 17 路径>`**（`java -version` 要看到 17.x），别去逐个修用例。
