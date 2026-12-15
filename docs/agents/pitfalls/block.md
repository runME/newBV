# 踩坑：用户黑名单与屏蔽备份

> 本文是 [AGENTS.md](../../../AGENTS.md) 的分册：§11.21 用户黑名单与屏蔽备份。章节号与拆分前一致，其余章节见根文件和 `docs/agents/` 下的其他分册；正文里写的「§x.y」都按原章节号引用。

---

### 11.21 用户黑名单与屏蔽备份

拉黑 UP 的入口在播放器的「视频交互」弹窗（「屏蔽TA」），管理页在「设置 → 屏蔽管理」。代码：`app/data/BlockRepository.kt`、`app/viewmodel/settings/BlockViewModel.kt`、`app/ui/screen/settings/content/BlockSetting.kt`。

#### 11.21.1 黑名单只在本机，过滤发生在放进状态之前

- 存 `Prefs.blockedUsers`（JSON 列表 `BlockedUser(mid, name)`），**不动 B 站账号的「拉黑」**：那是双向的社交关系，这里只是「推荐里别再给我看」。pref 坏了（手改过）就当空名单，不让应用起不来
- 过滤在各 ViewModel **把条目追加进状态之前**（`HomeViewModel` 推荐 / 热门、`SearchResultViewModel` 视频结果、`VideoListViewModel` 相关视频），不是在界面上过滤：界面只认 `uiState`，不要让它再持有一份黑名单
- 代价：**取消屏蔽后要刷新一次**才会重新出现（推荐 `refreshRecommend`、搜索重搜、相关视频切一次视频）。不要为此改成在 UI 里 combine 黑名单——`HomeViewModel` 的用例靠同步的 `uiState.value` 断言，`stateIn` 会把它们全打乱
- 没给 `authorMid` 的条目（接口没下发）不过滤：宁可多显示，不能把一整列清空
- 推荐的「凑满 24 条再停」按过滤前的条数算，拉黑多的时候会多请求一两页，可接受

#### 11.21.2 备份文件：一份 JSON 两类规则，导入弹幕规则要逐条 POST

- `BlockBackup(version, app, exportedAt, danmakuRules, blockedUsers)`，`version` 只认 `BlockRepository.BACKUP_VERSION`；解析失败抛 `IllegalArgumentException`，界面提示「文件格式不对」
- 弹幕规则是**账号云端**的（`/x/dm/filter/user`），导出前先拉一次（没登录或拉失败就只导黑名单）；导入按 `(type, filter)` 去重后逐条 `POST /x/dm/filter/user/add`（`type` 0 关键词 / 1 正则 / 2 用户，`filter` 用户类型是 UID 的 crc32 hex），**每条之间等 300ms**：连发会触发风控。单条失败只计数，不影响其余条目
- 导入成功后调 `danmakuFilterRepository.prefetch()`：规则缓存在仓库里，不重拉播放器还在用旧的
- 文件写进 `getExternalFilesDir(DIRECTORY_DOWNLOADS)`（不需要存储权限）；导入用 `ActivityResultContracts.OpenDocument`，电视上走 DocumentsUI 选 U 盘里的文件
- 黑名单合并且去重（按 mid），已经在名单里的不重复算

#### 11.21.3 测试

`BlockRepositoryTest` / `BlockViewModelTest` 用真实的 DataStore（`Prefs.init(PreferenceDataStoreFactory.create(...))`），`mockkObject(BiliHttpApi)` 拦掉 `addDanmakuFilterRule`；`BlockViewModel` 的文件读写走 `backupFileWriter` / `backupReader` 两个 `internal var`，不碰 `Context`。
