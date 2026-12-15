# 踩坑：B 站接口与风控

> 本文是 [AGENTS.md](../../../AGENTS.md) 的分册：§11.8 B 站接口与风控。章节号与拆分前一致，其余章节见根文件和 `docs/agents/` 下的其他分册；正文里写的「§x.y」都按原章节号引用。

---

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

**上机验证**：2026-12-13 在登录着大会员账号的盒子上（Android 9）验证过，验的是上游 PR #375 的分支（基于上游 main 的同一做法）。App 接口模式下清晰度列表出现「智能修复」、起播选中它、切到 720P 再切回来都能播；走真实的 `VideoPlayRepository` 调 `getPgcPlayData`，App 番剧接口补到了修复流，Web 番剧接口带标志位也拿到了。本分支的这版（仓库层的结构不同：拆成了 `fetchPgcFromWeb` / `fetchPgcFromApp`，多了地址签发方的判断）2026-12-14 在同一个盒子、同一个账号上装包验过（`48050aa` 的 preview 包，完整走界面）：

- **App 接口 + 「优先播放智能修复」开**（蜡笔小新第四季第 1 集，aid=11164945、epid=111820；它的普通流只有 360P）：清晰度列表是「智能修复 / 360P」，起播就落在修复流上（调试信息 `resolution: 1440 x 1080`），切到 360P（480 x 360）再切回（1440 x 1080），各自 1～2 秒内恢复播放。修复流是 `fetchRemasterFromUnite` 补进来的——番剧接口自己不下发。
- **Web 接口 + 开关关**（海尔兄弟第 1 集，aid=2216404、epid=52309）：列表是「智能修复 / 720P / 480P / 360P」，「智能修复」置顶；起播按默认档落在 720P，手动切到「智能修复」、切回 720P、再切过去，都正常恢复播放。
- 看实际播的是哪一档用「播放器调试信息」浮层的 `resolution`：解码器在 `media.codec` 进程里，本进程的日志里没有分辨率。

**没有验证的**：已登录但不是大会员的账号（Web 番剧接口会不会被拒、App 接口会不会下发修复流）；服务端拒绝标志位（`-400`）后的回退，实测的账号没有被拒过；「Web 接口 + 开关开」「App 接口 + 开关关」两种组合没有单独上机（选流与接口无关，只有取流按接口分，两边各验过一遍）。

#### 11.8.12 进度条预览缩略图：先取时间表，坏数据只能少预览、不能崩

**接口**：`/x/player/videoshot`（App 端是 `/x/v2/view/video/shot`）给若干张雪碧图（`image`，每张 `img_x_len × img_y_len` 格）和时间表 `pvdata`。时间表是大端的 uint16 数组：第一项恒为 0，不是任何一帧的起点；之后依次是各帧的起点（秒）。带 `index=1` 时时间表直接以 JSON 数组（`index`）给出，项目走的是 `pvdata`。

**选帧**：第 i 帧的画面覆盖 `[times[i], times[i+1])`，目标时刻落在「起点不晚于它的最后一帧」上。不要取「第一个不早于目标的起点」——那是后一帧，目标落在两帧之间时预览图总比进度条快一格。帧 i 在第 `i / (img_x_len * img_y_len)` 张雪碧图的第 `i % (img_x_len * img_y_len)` 格。纯逻辑在 `VideoShotExtends.frameIndexAt` / `locateFrame`。

**坏数据只能让预览缺席，不能让播放器出错**：取帧跑在组合的协程里（`VideoShot` 的 `LaunchedEffect`），从那里抛出去的异常会让整个应用崩溃。所以下面这些一律落成「不显示」：

- 没有雪碧图、格数不是正数、时间表拿不到或解析不出（长度不是 2 的倍数）、时间表只剩恒为 0 的首项：`fromVideoShot` 返回 null。先取时间表再下载雪碧图，时间表没有就不白下那几张图
- 时间表的帧数比雪碧图装得下的多：只保留前面那一段，取帧时下标才不会越界
- 某一张雪碧图下载失败：只让落在它上面的帧取不到（对应位置留 null），不丢掉整个预览；全部失败才算没有预览
- 雪碧图不是封面：不能经 `BiliImage` 按显示尺寸缩放（§11.17.1）——缩的是整张网格，切出来的格子跟着糊。要哪一格就只解哪一格，见下
- 图片比它声称的格数还小（切出来不足 1 像素）、数据不是一张能解码的图片、解码过程抛错：`decodeSpriteCell` 返回 null，且不进缓存（免得把一次失败钉死）。注意数据不是图片时 `BitmapRegionDecoder.newInstance` 抛的是 `IOException`，不是返回 null（Android 14 实测），别只写了 `?: return null` 就当兜住了

**只解码要显示的那一格**：新形态雪碧图是 4800×2700（10×10 格、单格 480×270），整张按 RGB_565 解码要 26 MB；原先按张缓存 3 张，最多 78 MB 常驻，而预览一次只显示约 0.25 MB 的一格。现在 `decodeSpriteCell` 用 `BitmapRegionDecoder` 只解目标格（格子尺寸按图片实际宽高除以格数算，不信接口给的 `img_x_size`），缓存按 `allocationByteCount` 计容量（`VideoShotImageCache.DEFAULT_MAX_BYTES`，8 MB，约 30 格）。**三参的 `BitmapRegionDecoder.newInstance(byte[], int, int)` 是 Android 12（API 31）才加的**，之前只有带 `isShareable` 的四参版；直接调三参版在 Android 12 以下会 `NoSuchMethodError`，被 `runCatching` 吞掉就是「老电视盒子上预览全没」而没有任何报错，所以 `decodeSpriteCell` 按 `SDK_INT` 分支，这里的 lint `NewApi` 不是误报。同一格的并发解码用一把 `Mutex` 串行化去重，不要用「放进 map 里共享的 `Deferred`」：宿主协程被取消时（用户继续拖动，上一轮取帧作废），正等它的下一轮也会跟着收到 `CancellationException`，这一下就没有预览。

**什么时候加载**：首帧出来之后（`PlayerViewModel.loadAuxiliaryResourcesOnce`），不和起播抢带宽；同一个视频只加载一次，换视频时清空。雪碧图是整张下载的（新形态每张 200 KB 上下），长视频十余张，这部分流量没省。

**测试**：`VideoShotTest`（下载顺序与各种退化）、`VideoShotExtendsTest`（选帧与定位）、`VideoShotFrameDecodeTest`（插桩：合成雪碧图逐格验像素、缓存键、坏数据）、`PlayerViewModelTest` 的 `video shot and pages wait for the first frame`。

#### 11.8.13 路径不含 `wbi` 但要 WBI 签名的接口：加进 `encApiSign` 的名单

`ApiSign.kt` 的 `encApiSign` 拦截器按**路径里有没有 `wbi`** 决定要不要签 `w_rid`/`wts`，少数接口（`/pgc/player/web/playurl`、`/xlive/web-room/v1/index/getDanmuInfo`、`/x/web-interface/view/conclusion/get`）路径里没有这个词却要签。新接这类接口时记得在 `isWbiRequest` 里加一行，否则请求回 -403 或空数据，而且日志里看不出原因（只会看到「没有签名」）。
