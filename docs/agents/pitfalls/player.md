# 踩坑：播放器与直播

> 本文是 [AGENTS.md](../../../AGENTS.md) 的分册：§11.10 播放器多 ViewModel 协调与切集时序、§11.12 直播播放器与弹幕 WebSocket、§11.16 Media3 视频效果、§11.19 跳过片头 / 片尾、定时关闭、长按倍速、AI 总结、播放全部。章节号与拆分前一致，其余章节见根文件和 `docs/agents/` 下的其他分册；正文里写的「§x.y」都按原章节号引用。

---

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

#### 11.10.18 「HDR 画质」开关在取流入口过滤，不在选流处过滤

有的电视、盒子走不了 HDR 通路：HDR 流在 SDR 通路上直接显示会发灰发暗，还不如 1080P。`Prefs.hdrQualityEnabled`（默认开）关掉后，`loadPlaybackConfig` 拿到取流结果就调 `PlayData.withoutHdr()`，把 qn=125（HDR 真彩）与 qn=126（杜比视界）的视频流连同编码表条目一起去掉。之后分辨率列表、默认选流、手动切换、解码回退用的都是这同一份 `playData`，默认画质自然落到「默认分辨率」下最好的 SDR 档，也不会弹「设备不支持」的降档提示（那是用户自己关的）。

不要只在 `pickDecodableProfile` 里过滤：菜单、`codecForQuality`、`resolveMediaUrls` 的池内兜底各自读 `playData`，漏一处就会出现「菜单没有 HDR、状态里却记着 qn=125、实际播的是别的流」这种对不上的状态。8K（qn=127）不算 HDR 档——qn 只标分辨率，是不是 HDR 看内容。直播不归这条开关管：直播档位是 (qn, hdrType, eotf) 三元组、由服务端按请求给，原画本身可能就是 HDR（§11.12.10）。

---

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

---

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

---

### 11.19 自动跳过片头 / 片尾、定时关闭、长按倍速

三个都是「小改动、确定收益」的播放器功能，接线上的约定记在这里。

#### 11.19.1 跳过片头 / 片尾：范围从 `pgc/view/web/season/user/status` 来，判定在 `SkipRangesPolicy`

- `view_points`（Web `/x/player/wbi/v2`）只是章节标记，不是片头片尾范围；App 端 gRPC 的 `ViewReply` 里没有它。现在 `VideoMoreInfo.viewPoints` 类型化成 `List<VideoViewPoint>`（秒），`VideoDetail.viewPoints` 透传给进度条画章节刻度与章节名（`chapterAt`）
- 范围由 `BiliHttpApi.getPgcSeasonUserStatus(seasonId, epId)`（`GET /pgc/view/web/season/user/status`）给，`PgcSeasonUserStatusResponse.parseSkipRanges` 宽松解析：`[start, end]` 数组或 `{start, end}` / `{from, to}` 对象都认，秒转毫秒，`hasIntro/hasOutro` 为 false 或 0 时清空对应范围，非法范围丢弃。**接口的真实 JSON 形状没有凭证验证过**（`local.properties` 里没有测试账号），解析失败一律退到空范围、不跳
- `VideoInfoRepository.getPgcSkipRanges` 5 秒超时、任何失败返回 `SkipRanges.EMPTY`；只有 Web 接口有它，App 端一律不跳
- 判定在 `SkipRangesPolicy.evaluate`（纯函数，有单测）：位置落在半开区间 `[startMs, endMs)` 内就跳到区间末尾；`skipIntro`/`skipOutro` 两个偏好各管一段，默认都开
- **「本集已跳过」标记归属 `(epid, seasonId)`**（`skipFlagsFor`）：换集才清，同一集重取范围不清。用户自己拖进片头/片尾（`seekToTime`/`backToStart` → `suppressSkipAt`）只压制落点所在的那一段，并且要把标记归属到当前这一集——否则重取范围时会被当成换集清掉（回归测试 `skip flags survive reloading the ranges of the same episode`）
- 自动跳转由进度轮询驱动（`updateSeekerState` → `evaluateSkipRanges`），任何改变位置的路径（断点续播、换线重播）都会经过它；跳转前 `expectSeekRebuffer()`，别让紧随其后的缓冲被算成线路卡顿。跳完 `showShortcutTip("已跳过片头")`
- 范围迟到（详情比取流晚到）时按 `aid/epid/seasonId` 核对，换了视频就直接丢弃

#### 11.19.2 定时关闭：墙钟计时、档位即默认值、「播完本集」压过连播

- `SleepTimerOption`（`Off`/15/30/60/90 分钟/播完本集）同时是菜单项与设置项：播放器菜单选过的档位写回 `Prefs.sleepTimerMinutes`，下次进播放器按它计时（`init`）
- 倒计时按**墙钟**（`now()`，可注入）算，不用虚拟时间累加：1Hz 只是发布频率，系统休眠、卡顿后剩余时间仍然对
- 到点：`playbackWanted` 为 true 就暂停并提示「定时关闭时间到，已暂停播放」，否则只提示；不能看 `isPlaying`（缓冲期间它恒为 false，§11.10.11）
- 「播完本集」置 `stopAfterCurrentEpisode`，`onPlaybackEnded` 里优先于循环/自动连播，提示「定时关闭：本集播放结束，不再连播」
- 菜单里正在倒计时的档位显示剩余时间（`sleepTimerLabel`，向上取整到秒），控制器顶部有 `SleepTimerBadge`

#### 11.19.3 长按倍速 = 当前倍速 × 2，只有菜单选的档位才记住

- 长按走 `VideoPlayerController.longPressSpeed(current)`：`(current * 2).coerceIn(1f, 4f)`，松手回到原速；与固定切到 2x 相比，看着 1.25x 的人长按得到 2.5x
- `PlayerViewModel.selectPlaySpeed(speed, persist)` 只有预设档位（`PlaySpeed` 枚举里有）才写 `Prefs.defaultPlaySpeed`，长按的临时倍速不记

#### 11.19.4 AI 总结：B 站 `conclusion/get`，面板按需请求

- 接口 `GET /x/web-interface/view/conclusion/get`（bvid/aid、cid、up_mid）**路径里没有 `wbi` 但要 WBI 签名**，还必须带登录 Cookie（未登录 -101）。签名靠 `ApiSign.kt` 的 `encApiSign` 拦截器按路径判断，这类接口要单独列进它的 `isWbiRequest`，否则不会签
- 响应 `data.code`：-1 不支持、0 有摘要、1 无摘要；`code == 1` 且 `stid == 0` 是刚排进总结队列。`model_result` **经常是一段 JSON 字符串而不是对象**（web 端自己再 parse），`VideoAiSummaryResponse.toSummary` 两种都认，空摘要、坏结构一律落到 null
- `VideoDetailRepository.getAiSummary` 任何失败返回 null；`AiSummaryViewModel` 只在设置菜单的导航焦点落到「AI 总结」时才请求（`onNavItemFocused`），同一视频只请求一次，刷新 / 重试走 `refresh`，换视频 `reset`；请求用 `LatestRequest`，迟到结果按代次丢弃
- **未登录在 ViewModel 里就拦住**：`load`/`refresh` 先看 `Prefs.isLogin`，没登录不请求（未登录接口回 -101，`getAiSummary` 会把它吞成 null，面板就会错说「这个视频暂无 AI 总结」），直接置 `AiSummaryUiState(loginRequired = true)`，面板据此提示「AI 总结需要登录后才能查看」、不给「重试」；登录后再按「重新获取」走正常请求，`start` 要把 `loginRequired` 清掉。别再从 Composable 里读 `Prefs.isLogin` 另传一个布尔进来（曾是这样，和状态里的对不上）
- 面板 `AiSummaryMenuList` 比普通值面板宽（440dp），正文用 `ScrollableText`（超出一屏才可聚焦），提纲每行「时间 标题」选中即跳；跳转走 `onGoTime` + `closeAllControllers()`，不用进度条那套 1 秒倒计时
- 真机验证过（UGOOS AM6，已登录）：有总结的视频正文 + 提纲都出来、选中提纲跳到对应位置并收起菜单；短测试视频（`test.video.aid`）接口就是没有总结，「暂无」是真实结果，不是请求失败

#### 11.19.5 「播放全部」：队列就是播放列表，不另写一套连播

- 入口在稍后再看、收藏页网格的第一行（`PlayAllHeader`），弹窗里选顺序 / 倒序 / 随机（`PlayAllOrderDialog`）。`PersonalViewModel.playAllToView` / `playAllFavorites` 把条目排好（`orderForPlayQueue`）后调 `VideoInfoRepository.startPlayQueue`，再发 `PersonalUiEffect.OpenPlayer` 让界面**直接进播放器**（`openPlayerFromPlayAll`）。不能走 `navigateFromVideoCard`：默认会先进详情页，详情页播放时把它自己那一个视频的列表写回来，刚建好的队列就被顶掉
- **队列住在 `VideoInfoRepository.videoList` 里**，`playQueue` 只记名字、顺序和补页的加载器。播完一集走的还是 `findNextPlayTarget`「列表里的后一项」，选集面板（上键）里看到的就是队列
- **别处一填列表，队列就结束**：`updateVideoList` 会清掉 `playQueue`（详情页播放、相关视频直进、`ensureVideoList` 兜底都走它）。队列自己的写入走私有的 `replaceVideoList`
- 队列进行中 `checkAndPlayNext` 不看 `Prefs.actionAfterPlay`，一路连到末尾再 `FinishActivity`；定时关闭的「播完本集」仍然压过它（`onPlaybackEnded` 里先判）。`loadPgcEpisodes` 也跳过：换成整季分集会把队列顶掉，播完这一集就接不回收藏夹的下一项
- **分页的收藏夹边播边补**：`extendPlayQueue(currentAid)` 只在当前视频之后只剩 2 项以内时才取下一页，首帧之后（`loadAuxiliaryResourcesOnce`）和播完找下一项（`continuePlayQueue`）各触发一次，`Mutex.tryLock` 保证同一页不取两遍；补进来的按 aid 去重，队列最多 200 项（`PLAY_QUEUE_MAX_ITEMS`）。加载器把请求失败吞成 null，`PlayQueue` 把 null 和空页都当作到底，不为不存在的下一页反复重试；等页期间队列被顶掉了，迟到的页直接丢弃
- **补分 P 只看窗口**：队列可能有上百项，`updateUgcPages(preferApiType, currentAid)` 在队列进行中只给当前视频及其后 3 项补（每换一个视频重新补一次，窗口跟着走），没有队列时仍是整个列表。漏补的后果是「下一个视频还有 P2 没播就跳到了再下一个」
- 收藏夹接口不带 CID：队列项的 `cid` 给 0，播放器按详情取第一个分 P 或续播的位置；`playingPosition` 在 cid 为 0 时按 aid 找
- 测试：`PlayQueueTest`；`VideoInfoRepositoryTest` 末尾「播放全部」一组；`PersonalViewModelTest` 的「播放全部」一组；`PlayerViewModelTest` 的「播放全部的队列」一组

#### 11.19.6 空降助手（跳过恰饭片段）：只读查询社区节点，判定在 `SponsorSkipPolicy`

- **原项目已经停运**：hanydd/BilibiliSponsorBlock 在 2026-12-04 因合规通知关闭了服务端、清空了源码，作者要求不要二次分发。现在的分段来自社区自己架的节点，接口与响应格式与原来相同（`GET {baseUrl}/skipSegments?videoID=&cid=&categories=["sponsor",…]`），在 `SponsorBlockServer` 里列着主 / 备两个，设置里可换。**本功能只查询**：不提交分段、不投票、不上报观看数，也没有界面入口去做这些
- **默认关闭**（`Prefs.sponsorBlockMode = Off`）：关闭时一次请求都不发（`loadSponsorSegments` 直接返回），设置页最上面写明了会把 BV 号和分 P 号发给谁。这是一个联网的第三方功能，别把它改成默认开启
- **请求不带 B 站的任何东西**：`SponsorBlockHttpApi` 是单独的一个 Ktor 客户端，只共用 OkHttp 引擎（`useSharedBiliClient`），没有 `BiliUserAgent`、没有 `encApiSign` 拦截器、没有 Cookie。请求头是 `User-Agent: newBV/<版本>`、`Origin: newBV`、`x-ext-version`。往这个客户端上加任何 B 站的拦截器或默认请求头之前先想清楚：节点不该知道用户是谁（`SponsorBlockHttpApiTest` 里有一条用例核对不带 Cookie / Authorization / BiliDroid）
- 超时 5 秒、不重试；404 表示节点没有这个视频的分段（不是错误），其它状态码抛 `SponsorBlockHttpException`。`VideoInfoRepository.getSponsorSegments` 把一切失败吞成空列表——只影响跳不跳，不影响播放
- **节点不受我们控制**：`SponsorSegmentsParser.parse` 宽松解析、任何输入不抛异常（有固定种子的随机垃圾用例）。但筛选项很严：`cid` 必须等于请求的（分段按分 P 记，别的 P 的起止是误伤）、`actionType == "skip"`、类别在请求范围内、起止合法、`votes >= 0`、UUID 非空且不重复；按起点排序，最多 512 段
- **`SponsorCategory` 的顺序就是持久化格式**：设置里用位掩码存「勾了哪些类别」，每一位对应枚举序号（`SponsorCategoryTest` 钉住了前六个的顺序与位）。不能重排，新类别只能追加在末尾
- 加载挂在两处，都是 `loadSponsorSegments()`：`loadVideoWithResources`（路由带着 cid 进来、切集、重试）和 `loadVideoDetail`（首页直进时路由不带 cid，详情回来才知道问哪个分 P）。按 `(aid, cid)` 只问一次——重试、换画质、换线都会重新经过加载入口；迟到的应答按 key 核对，换了视频就丢
- 判定在 `SponsorSkipPolicy`（纯函数）：位置落在半开区间 `[startMs, endMs)` 内、这一段没处理过、**分段记录的视频时长与实际时长相差不超过 2 秒**（视频被重新剪辑过的分段不可信；播放器还不知道总时长时只采用没记录时长的）。自动模式跳到分段终点并提示「已跳过…」；手动模式只写 `PlayerUiState.sponsorSkipPrompt`，`SkipTips` 出「…片段，按确认键跳过」，确认键在 `VideoPlayerController` 里**先轮到它**（其次是回到开头，再次是播放 / 暂停）——提示期间想暂停得用暂停键或菜单
- **用户自己拖进去的不跳**：`seekToTime` / `backToStart` → `suppressSponsorAt`，把落点所在的所有分段记进 `sponsorSegmentsDone`；换视频才清。自动跳过自己走 `videoPlayer.seekTo`，不经过 `seekToTime`
- 落点由 `SponsorSkipPolicy.skipTarget` 算：分段终点，但最多到「总时长 − 1 秒」——正好落在末尾的话播放器立刻判播完、连播直接切走，观众来不及看到提示。落点不比当前位置晚（整段都在最后一秒里）时只记为处理过，不 seek
- **自动跳过不能往回跳**（`autoSkipTargetMs`）：seek 之后播放器可能还报一两拍旧位置，旧位置落在另一段里就会再跳一次、退回到刚跳过的地方里面。片头片尾靠「本集已跳过」标记挡住了这个；空降助手的分段是另一套标记，所以加了一条通用规则：之后的自动跳过只能落到上一次自动跳过落点的后面。用户自己 seek、换视频时清零（回归测试 `after an auto skip a later segment is still skipped…`、`a viewer seek lets auto skip jump again`）
- **片头片尾刚跳过的那一拍不判空降助手**：`evaluateSkipRanges` 返回是否跳了，跳了就等下一拍。否则恰饭分段的终点可能在片头终点之前，一跳就退回片头里，而片头已经记成跳过了（`the intro skip wins when a sponsor segment lies inside the intro`）
- **从头再播一遍要重新跳**（`sponsorLastPositionMs`）：循环播放、播完重播时位置回到 0，「已处理」的分段这一遍照常跳——位置比上一拍往回跳了 5 秒以上就当成重播，清掉标记。用户自己拖动走 `seekToTime`，那里把落点的分段记下并把比较基准置回 -1，不会被误判成重播；抖一两秒（换线重播、续播点误差）也不算（`looping back to the start skips the segments again`、`a small backwards jitter does not undo the handled segments`）
- 模式切换不用等下一个视频：判定每拍读 `Prefs.sponsorBlockMode`。手动提示正在显示时切成自动，下一拍就得跳——别写成「命中的分段没变就返回」，那样提示里已经是这一段，自动分支永远走不到。类别同理，按当前的掩码过滤
- **写这类用例必须 `setVideoPlayer(mockPlayer)`**：轮询的第一行就是 `videoPlayer ?: return`，没装播放器时什么都不判，「不跳」的断言全部假通过（第一版有两条就是这样绿的）。用 `tickAndExpectPosition` 先确认轮询真的读到了位置
- 上机验证（2026-12-16，模拟器 Pixel_8 临时 `wm density 240`、未登录、Web 接口、主节点 bsb.prts.cc）：设置页排版正常；自动模式播 `AV11039916`（BV1Zx411h7qU，片头 0–6.44 秒、片尾 459.44–464.92 秒）起播当拍跳过片头、播到片尾跳到 463.92 秒，进度条两端有绿色标记；手动模式出「片头片段，按确认键跳过」，按确认键跳过并提示「已跳过片头」；关闭时日志里没有加载记录。**没在盒子上看过**（UGOOS 当时在待机）；备用节点（只用 curl 问过）、默认不勾的类别、用户拖进分段后不跳、循环重播，都只有单测
- 测试：`SponsorSegmentsParserTest`、`SponsorBlockHttpApiTest`（MockEngine 截请求）、`SponsorBlockRepositoryTest`、`SponsorCategoryTest`（bili-api）；`PrefEnumsTest`（data）；`SponsorSkipPolicyTest`、`VideoInfoRepositoryTest` 末尾「空降助手」一组、`PlayerViewModelTest` 末尾「空降助手」一组（app）；确认键的优先级在插桩测试 `VideoPlayerControllerKeyTest`
