# 踩坑：诊断包一键导出、局域网页面

> 本文是 [AGENTS.md](../../../AGENTS.md) 的分册：§11.22 诊断包一键导出、§11.23 手机辅助输入。章节号与拆分前一致，其余章节见根文件和 `docs/agents/` 下的其他分册；正文里写的「§x.y」都按原章节号引用。

---

### 11.22 诊断包一键导出

诊断包把设备信息、编解码能力、网络诊断、当前 logcat 与最近几份日志打成一个 zip，经局域网日志页下载，用来排查特定机型的问题（如 #348 小米电视 4A 4K 播放、#360 TCL 电视安装失败）。代码在 `app/.../diagnostics/`，接入点在 `network/HttpServer.kt` 与 `LogViewerViewModel`。

#### 11.22.1 两条入口，一个来源

- **网页端**：右上角「诊断包」按钮 → `POST /api/diagnostics/export`，服务端生成后直接把 zip 当附件回下来（`server.js` 的 `exportDiagnostics()`，与手动日志一样走表单 POST 到新标签页）
- **电视端**：日志页「导出诊断包」按确认 → `LogViewerViewModel.exportDiagnostics()` 生成；焦点停在这一项时右侧二维码切到 `GET /api/diagnostics/<文件名>?token=…`，手机扫码下载

两条路由都以 [DiagnosticsBundleStore]（`network/DiagnosticsBundleStore.kt`）为来源：`create()` 生成、`list()` 列出。实现是 `DiagnosticsCollector`，由 `NetworkModule.provideDiagnosticsBundleStore` 以单例提供，输出目录 `cacheDir/diagnostics`。

- `POST` 才能生成：要跑 logcat / getprop / 网络探测，有副作用且耗时数秒，GET（浏览器预加载、扫码探测）回 405，与手动日志同一套规矩
- 下载只认 `DiagnosticsBundleStore.isBundleFileName`：`newbv_diagnostics_<yyyyMMdd>-<HHmmss>.zip`，同一秒再生成时带 `_<序号>`。别的名字一律 403，没有「按路径找文件」这回事
- 服务端生成放在 `withContext(Dispatchers.IO)`，不占 Ktor 的事件线程；ViewModel 的 `exportDiagnostics` 用 `diagnosticsExporting` 标志同步防重入（标志在 `launch` 之前置位，连按确认键时第二次调用可能先于协程调度）

#### 11.22.2 包里有什么

| 条目 | 内容 | 来源 |
|---|---|---|
| `manifest.txt` | 生成时刻、应用与设备概要、各条目大小、跳过 / 截断说明 | `DiagnosticsBundle.write` |
| `device.txt` | Build 字段、fingerprint、安全补丁、ABI、整机内存与本进程 PSS、存储、显示（分辨率、刷新率、所有 Mode、HDR 类型）、语言 | `DiagnosticsCollector.deviceReport` |
| `getprop.txt` | `getprop` 全文，键名含 `serial` / `mac` 的值换成 `***` | `DiagnosticsCommands.sanitizeGetProp` |
| `app.txt` | 版本、安装时间与安装来源、签名证书 SHA-256、min/target SDK、安装时选的 ABI 目录（`arm` 还是 `arm64`）、构建类型，以及**白名单**里的播放 / 网络设置 | `DiagnosticsCollector.appReport` |
| `codecs.txt` | 「编解码信息」页每个条目的纯文本版 | `CodecReport.format(CodecUtil.parseCodecs())` |
| `format_support.txt` | 12 条 B 站常见规格（AVC / HEVC / AV1 / 杜比视界 × 720p–4K）的解码能力矩阵，hw / sw 两列 | `FormatSupportReport` + `MediaCodecVideoRenderer.supportsFormat` |
| `network.txt` | 活动网络、IP / DNS / 网关、IPv6、代理、私有 DNS；应用自身 OkHttp 栈对各域名的 HEAD 探测（DNS 耗时、地址、状态码、协议、TLS 版本 / 套件）；对主接口地址 ping 3 次 | `NetworkReport` / `NetworkProber` |
| `logcat.txt` | 当前 logcat（API 24+ 只取本进程） | `CrashHandler.collectLogcatText()` |
| `logs` 目录 | 最近 5 份手动 + 5 份崩溃日志 | `CrashHandler.listManualLogs / listCrashLogs` |

单条文本上限 512K 字符、单个附件上限 8 MB，超出的截断 / 跳过并在清单里注明；目录里只保留最新 3 份。UGOOS AM6（Android 9，32 位）上一份空包约 12 KB，带 logcat 约 15 KB。

**没有 `dumpsys`**：第一版收了 `dumpsys display / media.codec / package / meminfo`，真机上四条全是 `Permission Denial … missing android.permission.DUMP`（第三方应用拿不到的 signature 级权限）和 `Can't find service: media.codec`。同样的信息改从不需要权限的地方取：显示走 `Display.getMetrics / supportedModes / getHdrCapabilities`，本进程内存走 `Debug.getMemoryInfo`，包信息走 `PackageInfo` / `ApplicationInfo`。

#### 11.22.3 凭证不进包：三层

1. **不采集**：`app.txt` 只列与播放 / 网络有关的白名单设置，`isLogin` 只记布尔；`Prefs` 的凭证字段与账号表不读
2. **子进程输出过筛**：`getprop` 遮序列号与 MAC；logcat 本来就按 §3.5 不带凭证
3. **写包前最后一道闸**：所有文本（含附件）经 `DiagnosticsRedactor.redact`——`SESSDATA=` / `bili_jct=` / `access_token=` / `refresh_token=` / `access_key=` / `sid=`（词边界，值为空的不动）、`"access_token":"…"`、`Authorization: Bearer …` 的值换成 `***`，键名保留

清单末尾仍提醒「日志里可能有账号标识与观看记录」：脱敏管的是凭证，不是账号标识。

#### 11.22.4 踩过的点

- **KDoc 里不能出现 `/*`**：Kotlin 块注释可嵌套，`dumps/*.txt` 这种写法会让整个文件从那一行起变成注释（§11.6.11 的 `homeFeedScroll/*` 是同一个坑）。写成「`dumps` 目录下的 `*.txt`」
- **`Build.TAGS` 是 String**（`release-keys`），不是数组；HDR 类型常量在 `Display.HdrCapabilities.HDR_TYPE_*`，不在 `Display` 上；`NetworkInfo.subtype` 是 Int，名字在 `subtypeName`
- **签名摘要要带标志取**：`getPackageInfo(pkg, 0)` 的 `signingInfo` 为 null，要 `GET_SIGNING_CERTIFICATES`（API 28+）或旧的 `GET_SIGNATURES`
- **网关别取第一条路由**：IPv6 的默认路由网关是 `::`，要按 `InetAddress.isAnyLocalAddress` 过滤掉它和 `0.0.0.0`
- **Media3 的格式支持值是 0–3**：`FORMAT_UNSUPPORTED_TYPE = 0`、`UNSUPPORTED_SUBTYPE = 1`、`EXCEEDS_CAPABILITIES = 2`、`HANDLED = 3`，掩码 `FORMAT_SUPPORT_MASK = 0b11`（不是独立的位）。查询失败的哨兵要选低两位为 `0b11` 以外的值（用 `-1`→`unknown`），别用 `Int.MIN_VALUE`——它会被标成 `unsupported-type`
- **`Process.destroyForcibly()` 是 API 26 才有的**：minSdk 21 不能直接调。Android 上 `destroy()` 本来就是 SIGKILL，够用
- **子进程要有看门狗**：`dumpsys` 在个别 ROM 上不退出或吐上兆文本。`DiagnosticsCommands.run` 用 `Timer` 到点杀进程、按字符上限截断，两者都保证返回
- **OkHttp 的 `callTimeout` 掐不断 DNS**：`InetAddress.getAllByName` 不可中断，系统解析器重试能等十几秒。探测并发跑，`invokeAll` 给 20 秒总预算，超时的条目不出现；线程池用守护线程，别卡住进程
- **探测用应用自己的客户端**：`BiliOkHttpClient.instance`（带地址族偏好的 `BiliDns`）；视频 CDN 用播放器的 `OkHttpClient`（带 bilivideo 的自定义 CA），结论才与播放时一致。HEAD、不带 cookie、不读响应体；状态码本身不重要（CDN 根路径多半 403/404），DNS + TLS + 有没有回包才重要
- **单元测试里系统代理会捣乱**：开发机开了全局代理时，解析不了的域名也会经代理回成 502。`NetworkReportTest` 用 `Proxy.NO_PROXY` 的客户端
- **`android.util.Range` 在 JVM 单测里构造不了**（stub 抛 "Method ... not mocked"）：`CodecReportTest` 不喂帧率区间，帧率那几行由 `DiagnosticsCollectorTest`（插桩）在真机上覆盖
- **zip 条目名不信任外部**：`DiagnosticsBundle.safeEntryName` 只留 `[A-Za-z0-9_./-]`、逐段去首尾点与下划线、丢掉空段与 `..`；日志文件名里的冒号也换成下划线（Windows 解压器不吃带冒号的条目名）
- **先写 `.part` 再改名**：被 `list()` 列出来、下载到的一定是写完整的包；中途失败不留半截文件

---

### 11.23 手机辅助输入：复用带访问码的局域网服务

遥控器上的搜索很难用（应用内键盘只有大写字母和数字）。手机扫码打开一个局域网页面，在上面输入搜索词、点发送，电视直接去搜；
网页里还能按 UID 拉黑、取消屏蔽。代码：`network/RemoteInput.kt`（`RemoteInputService`）、`network/HttpServer.kt` 的 `remoteInputRoutes`、
`ui/component/dialog/PhoneInputDialog.kt`（二维码弹窗）、入口在搜索输入页（`PhoneInputButton`）和「屏蔽管理」页（「用手机管理」）。

#### 11.23.1 服务什么时候开

用的是日志页那个服务（`HttpServer`，随机端口，每次启动换访问码），去留按两条一起算：

- 页面在用：`SearchInputContent`、`SearchResultContent` 进组合时 `retain(owner, search = true)`，离开时 `release`；二维码弹窗自己再 retain 一个
- 页内搜索的输入弹窗（历史 / 收藏 / UP 空间页的 `InPageSearchDialog`）开着时 `retainFilter(owner)`，关弹窗 `releaseFilter`。它也算一个在用的页面：
  别的页面都走了，只要弹窗还开着，服务不停
- 用户打开过二维码：弹窗出现时 `activate()`。只是选到了搜索页、没碰过这个功能，不开服务

最后一个页面离开时，`activated` 一并复位——下次进来要重新扫码，不在用户没察觉的时候把局域网服务开回去。`release` 之后地址立刻变成 null
（二维码马上收起），停服务本身要一两秒，排在 IO 线程上做。

和日志页不会同时占用服务（日志页在设置里，搜索页在主页，导航上碰不到一起）。要是以后能从搜索页进日志页，得先把「离开日志页就停服务」
改成按使用者计数。

#### 11.23.2 搜索词由 AppNavHost 落地

搜索输入页跳到结果页之后自己就不在屏幕上了，收集搜索词的东西必须一直在组合树里——只有 `AppNavHost` 是，投屏指令也是这么落地的
（`LaunchedEffect(remoteInput, navController)`）。人在结果页时手机接着发也搜：已经在结果页上就把那一页换掉（`popUpTo` + `inclusive`），
不然每发一个词都压一层。

- `RemoteInputService.submitSearch` 先记搜索历史再发事件；搜索输入页回到屏幕上时调 `refreshHistories()` 对一遍列表（历史是服务那边记的）
- 只有 `search = true` 的页面在时才收搜索词，否则手机页收到 409、搜索框隐藏：不把人从播放器、详情页里拽出来
- 页内搜索的弹窗在等词时（`retainFilter`），`submitSearch` 把词发到 `filterKeywords` 而不是 `keywords`：弹窗收到就应用到当前页面，
  不记搜索历史，`AppNavHost` 那条跳页的路也不会走。弹窗和搜索页同时在时以弹窗为先——它是用户此刻正在做的事。
  `HttpServer` 的路由和手机页面不用知道这些：`acceptsSearch()` 对两种都返回 true，手机页的提示「已发送，看电视」两种都对
- `PhoneInputDialog(description = …)`：默认的说明写的是「电视直接开始搜索」，页内搜索的弹窗要换成自己的说法
- 搜索词不进日志，只记长度

#### 11.23.3 踩过的点

- **响应体只在一处编码**：`respondJson` 接对象、自己编码；有一处传了已经编码好的字符串，手机拿到的是被编码了两遍的 JSON
- **响应用的 `Json` 不编码默认值**：`OkResponse(ok: Boolean = true)` 序列化出来是 `{}`。响应体里的字段不要给默认值
- **排队的启停要合并**：进了又出、出了又进时，前面积压的「起」会让二维码亮一下、随后的「停」再把它灭掉，扫到那一瞬间的人拿到的是马上作废的
  访问码。`updateServer` 给每次决定编一个递增的代次，排队的操作只做代次最新的那一个
- `BlockRepository` 不是线程安全的（写在主线程）：服务里 `block` / `unblock` 用 `withContext(Dispatchers.Main.immediate)` 跳回去
- **二维码弹窗要按可用高度排**：电视可用高度 720dp，手机横屏只有 411dp。照电视的尺寸排（200dp 二维码加三段文字和按钮）
  会被 Surface 裁掉下半截，地址和关闭按钮都看不见（2026-12-16 在模拟器上看到的，density 420）。`PhoneInputDialog` 用
  `BoxWithConstraints` 看可用高度，不到 460dp 换紧凑排法（二维码 130dp、说明只留一句），整列再加 `verticalScroll` 兜底。别的弹窗在矮屏上也要这样看一眼
- 页面是 Kotlin 原始字符串里的内联 HTML：**脚本里不能出现 `$`**（后面跟字母会被当成模板），所以用的是 `byId()`，不是 `$()`。
  名字一律 `textContent` 写进页面，不拼 HTML；用例里有一条断言页面里没有 `innerHTML`
- 带 `?token=` 进 `/input` 和进 `/` 一样：种 Cookie 后 302 回自身，访问码不留在手机的浏览历史里；没带访问码时的表单提交回原来的那一页
- 取局域网地址的函数挪成了 `network/LocalAddress.kt` 的 `localIpv4Address`，日志页和这里共用
- 「手机输入」按钮放在搜索框那一行里：软键盘那一列是照着 1080p 竖着排满的，多出任何一行都会把键盘最底下那排顶出屏幕

#### 11.23.4 测试与没验证的部分

- `HttpServerTest`「手机辅助输入」一组：页面、种 Cookie、没配置时整组 404、搜索词的裁剪与校验、没人接收时的 409、黑名单的增删查、写接口的 GET 是 405、访问码一样要带
- `RemoteInputServiceTest`：开了二维码、有页面在用才启动；最后一个页面离开要重新扫码；retain 计数；只有搜索页在时才收词；
  收下的词记历史；快速进出不留下死掉的服务。页内搜索的三条：弹窗在时词只走 `filterKeywords`、不记历史；弹窗优先于同时在的搜索页，
  弹窗关了之后词回到搜索那条路；只有弹窗时服务由它撑着，关掉就停

**还没在盒子上用真手机试过**（2026-12-16，盒子当时在待机）：二维码能不能扫、Mac / 手机的浏览器能不能打开电视上的地址、
发搜索词后电视的跳转与焦点。页面的脚本只做过语法检查（`node --check`）和「调用的路径都有路由」的核对。

不用真手机也能把「手机发词 → 电视」这一段走一遍（2026-12-16 验页内搜索时做过）：`uiautomator dump` 把二维码弹窗里的地址读进文件
（访问码不进对话输出），`adb forward tcp:18080 tcp:<端口>`，在电脑上 `curl` 带 `?token=` 进一次 `/input` 种 Cookie 存进 jar，
再带着 jar `POST /api/input/search`。这只能证明服务端这一侧，证明不了扫码和手机浏览器。
