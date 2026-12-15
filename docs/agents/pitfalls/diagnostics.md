# 踩坑：诊断包一键导出

> 本文是 [AGENTS.md](../../../AGENTS.md) 的分册：§11.22 诊断包一键导出。章节号与拆分前一致，其余章节见根文件和 `docs/agents/` 下的其他分册；正文里写的「§x.y」都按原章节号引用。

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
