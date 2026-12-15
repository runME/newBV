# 踩坑：用户黑名单与备份

> 本文是 [AGENTS.md](../../../AGENTS.md) 的分册：§11.21 用户黑名单与备份。章节号与拆分前一致，其余章节见根文件和 `docs/agents/` 下的其他分册；正文里写的「§x.y」都按原章节号引用。

---

### 11.21 用户黑名单与备份

拉黑 UP 的入口在播放器的「视频交互」弹窗（「屏蔽TA」），管理页在「设置 → 屏蔽管理」。代码：`app/data/BlockRepository.kt`、`app/viewmodel/settings/BlockViewModel.kt`、`app/ui/screen/settings/content/BlockSetting.kt`。

设置、黑名单、弹幕规则的导出 / 导入在「设置 → 备份与恢复」。代码：`app/viewmodel/settings/BackupViewModel.kt`、`app/ui/screen/settings/content/BackupSetting.kt`；文件内容的编解码在 `BlockRepository`，设置的导出 / 导入在 `Prefs.exportSettings` / `Prefs.importSettings`（`data/datastore/SettingsBackup.kt`）。

#### 11.21.1 黑名单只在本机，过滤发生在放进状态之前

- 存 `Prefs.blockedUsers`（JSON 列表 `BlockedUser(mid, name)`），**不动 B 站账号的「拉黑」**：那是双向的社交关系，这里只是「推荐里别再给我看」。pref 坏了（手改过）就当空名单，不让应用起不来
- 过滤在各 ViewModel **把条目追加进状态之前**（`HomeViewModel` 推荐 / 热门、`SearchResultViewModel` 视频结果、`VideoListViewModel` 相关视频），不是在界面上过滤：界面只认 `uiState`，不要让它再持有一份黑名单
- 代价：**取消屏蔽后要刷新一次**才会重新出现（推荐 `refreshRecommend`、搜索重搜、相关视频切一次视频）。不要为此改成在 UI 里 combine 黑名单——`HomeViewModel` 的用例靠同步的 `uiState.value` 断言，`stateIn` 会把它们全打乱
- 没给 `authorMid` 的条目（接口没下发）不过滤：宁可多显示，不能把一整列清空
- 推荐的「凑满 24 条再停」按过滤前的条数算，拉黑多的时候会多请求一两页，可接受

#### 11.21.2 备份文件：一份 JSON 三样东西，导入弹幕规则要逐条 POST

- `BlockBackup(version, app, exportedAt, settings, danmakuRules, blockedUsers)`，`version` 只认 `BlockRepository.BACKUP_VERSION`；解析失败抛 `IllegalArgumentException`，界面提示「导入失败」
- `settings` 是后加的，版本号没动：旧版本的文件解析出来 `settings` 为空，照常导入黑名单和弹幕规则；旧版本的应用读到新文件会忽略 `settings`（`ignoreUnknownKeys`），不会导入失败
- **设置按 DataStore 键名存，值是持久化后的原值**（枚举是序号，不是名字），不另记类型。导入按本机这个键当前值的类型去读，所以：
  - 本机不认识的键（旧版本的、更新版本才有的）跳过；类型对不上、不是有限数的值也跳过——坏一项只坏一项，不让整个导入失败
  - `density`（界面缩放）导入时拉回 0.5 ~ 5.0：太大或太小会让界面没法用，连改回去的设置页都点不到。别的设置跳过就行，这一项不行
  - 导入是内存立刻生效、所有设置合并成一次写盘（`Prefs.importSettings`）。主题、缩放跟着 Flow 实时变，其余在下次读到时生效，页面上写明了「个别设置重启应用后才生效」
- **登录凭证、账号标识、设备身份、黑名单不进 `settings`**：这些键在 `Prefs` 里用 `localOnlyPref` 声明，导出时过滤掉，导入时即使文件里有也不认（文件随时会被拷走、发给别人）。`blockedUsers` 有自己的字段，导入时是和本机名单合并，所以不重复收在设置里。新加偏好怎么归类见 `build-and-data.md` §11.7.8
- **kotlinx 的 `intOrNull` / `longOrNull` 对个别内容会抛异常，不是给 null**：内容以引号开头、后面跟数字（`"0`）时抛 `StringIndexOutOfBounds`。`SettingsBackup.decode` 把数字解析全部兜住了；用别的 `*OrNull` 解析外部输入前先确认它不抛（`SettingsBackupTest` 里有一条固定的回归用例和一组随机输入）
- 弹幕规则是**账号云端**的（`/x/dm/filter/user`），导出前先拉一次（没登录或拉失败就没有这一部分）；导入按 `(type, filter)` 去重后逐条 `POST /x/dm/filter/user/add`（`type` 0 关键词 / 1 正则 / 2 用户，`filter` 用户类型是 UID 的 crc32 hex），**每条之间等 300ms**：连发会触发风控。单条失败只计数，不影响其余条目
- 导入成功后调 `danmakuFilterRepository.prefetch()`：规则缓存在仓库里，不重拉播放器还在用旧的
- 设置最先导入：后面的请求要用到的偏好（接口类型等）先到位。合并黑名单在主线程上做（`BlockRepository` 不是线程安全的），读文件走 IO
- 文件名 `newbv-backup-<yyyyMMdd-HHmmss>.json`，写进 `getExternalFilesDir(DIRECTORY_DOWNLOADS)`（不需要存储权限）；导入用 `ActivityResultContracts.OpenDocument`，电视上走 DocumentsUI 选 U 盘里的文件
- 黑名单合并且去重（按 mid），已经在名单里的不重复算

#### 11.21.3 `uiEffect` 没人收集，提示就没人看见

第一版的导出 / 导入结果走 `BlockViewModel.uiEffect`（`MutableSharedFlow(extraBufferCapacity = 4)`），但「屏蔽管理」页没有收集它——只有播放器收集了，而播放器不会触发导出。结果点「导出屏蔽备份」后用户只看到标题短暂变成「正在处理…」，导出路径和失败原因都发进了一个没有订阅者的流里，不报错、不崩、单测全绿（单测自己订阅了 `uiEffect`）。

- `extraBufferCapacity` 让无订阅者的 `emit` 不挂起也不报错，**这类问题只能靠在真机上点一遍发现**。新增一个发 `uiEffect` 的 ViewModel，要核对**每一个**用到它的页面都收集了
- 备份页现在把结果留在页面上（一行可换行的文字），不弹 Toast：导出路径有一长串，电视上 Toast 显示不全

#### 11.21.4 测试

`BlockRepositoryTest` / `BackupViewModelTest` 用真实的 DataStore（`Prefs.init(PreferenceDataStoreFactory.create(...))`），`mockkObject(BiliHttpApi)` 拦掉 `addDanmakuFilterRule`；`BackupViewModel` 的文件读写走 `backupFileWriter` / `backupReader` 两个 `internal var`，不碰 `Context`。

数据层的用例在 `data` 模块：`SettingsBackupTest`（值的编解码、坏内容不抛）、`PrefsBackupTest`（导出不含凭证、导入后内存和磁盘一致、坏文件只坏一项、每个键都归了类）。最后一条用反射读 `PrefKeys` 的全部键：**新加一个偏好不归类，这条用例会红**。
