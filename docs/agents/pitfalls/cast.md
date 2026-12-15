# 踩坑：投屏接收端（SSDP + NVA）

> 本文是 [AGENTS.md](../../../AGENTS.md) 的分册：§11.18 投屏接收端。章节号与拆分前一致，其余章节见根文件和 `docs/agents/` 下的其他分册；正文里写的「§x.y」都按原章节号引用。

---

### 11.18 投屏接收端（SSDP + NVA）

让手机 B 站 App 的投屏列表里出现 newBV 的代码在 `app/network/cast/`。它**不只是标准 DLNA**：手机 App 投屏走的是 B 站自家的 Nirvana/NVA 协议，光实现 DLNA 发送端手机看不到。协议照抄 [ATV-Bilibili-demo](https://github.com/yichengchen/ATV-Bilibili-demo) 的 `BilibiliLive/Module/DLNA/`，参考文件在仓库外的 `/tmp/castref/`（`NVASocket.swift`、`BiliBiliUpnpDMR.swift`、`DLNAInfo.xml`、`NirvanaControl.xml`、`AvTransportScpd.xml`）。

#### 11.18.1 协议要点

| 环节 | 做法 | 代码 |
|---|---|---|
| 发现 | UDP 1900 绑定 + 加入 `239.255.255.250`；收到含 `ssdp:discover` 的数据报就回 `LOCATION: http://<ip>:<port>/description.xml`；每秒组播一次 `NOTIFY ssdp:alive`（NT = MediaRenderer:1） | `Ssdp.kt`、`SsdpResponder.kt` |
| 设备描述 | `assets/cast/DLNAInfo.xml`，`{{UUID}}`/`{{NAME}}` 替换；字段与云视听一致（`modelDescription` = 云视听小电视、`NirvanaControl:3` 服务） | `CastXml.kt` |
| SCPD | `/dlna/NirvanaControl.xml`、`/dlna/AVTransport.xml`；`/AVTransport/action` 原样回显，`/AVTransport/event` 回 500 | `CastHttpServer.kt` |
| 长连接 | `SETUP /projection`（带 `Session` 头）→ `200` + 头 `Session`/`NvaVersion: 1`/`Connection: Keep-Alive`/`UUID`/`User-Agent: Linux/3.0.0 UPnP/1.0 Platinum/1.0.5.13`，正文固定三个字节 `NVA`，没有 Content-Length；之后连接上只有 NVA 帧 | `CastHttpServer.handleSetup` |
| NVA 帧 | 整数大端；`[type][paramCount][version u32]`，`paramCount == 0` 心跳；否则 `[0x01][cmdLen][cmd 倒序]`，命令帧（`0xE0`）再接 `[actionLen][action]`，`paramCount == 3` 再接 `[bodyLen u32][body]`。电视端：应答 `0xC0`（`0x01` 带正文 / `0x00` 空）、上报 `0xE0 0x03`（command **不**倒序）、心跳 `0xE4` | `NvaFrame.kt` |
| 版本号 | 跟参考实现一致：每收到一帧先把发送端的版本号同步成帧里的值，之后每发一帧加一 | `NvaFrameWriter.sync` |
| 命令 | `Play`（`roomId`/`aid`/`cid`/`epid`）、`PlayUrl`（标识在 `nva_ext` 查询参数的 JSON `content` 节点里）、`Pause`/`Resume`/`Seek`（`seekTs` 秒）/`Stop`/`SwitchDanmaku`（`open`）；`GetVolume` 回 `{"volume":30}`，其它都回空应答 | `CastCommand.kt`、`CastFrameHandler.kt` |
| 上报 | `OnPlayState {"playState":3..7}`（加载中/播放中/已暂停/已结束/已停止）、`OnProgress {"duration","position"}`（秒） | `CastReport.encode()` |

#### 11.18.2 接线

- `CastReceiver`（`@Singleton`，`@Inject` 构造）在 `BVApplication` 按 `Prefs.castReceiverEnabled`（默认开）于 IO 线程启动；「其他设置」里的开关经 `CastSettingViewModel` 立刻启停
- `start()`/`stop()` 都阻塞（绑定端口、加入组播组），不能在主线程调
- 指令走 `CastCommandBus.commands`（`SharedFlow`）：**播放指令由 `AppNavHost` 落成导航**（点播经 `navigateToVideoPlayer`，直播 `navigate(LivePlayerRoute)`），`PlayerViewModel` 处理暂停/继续/跳转/停止，`DanmakuViewModel` 处理弹幕开关；三方各自只认自己的指令，播放器不重复处理 `PlayVideo`
- 回报走 `CastCommandBus.reports`：`CastReceiver` 只在**有 NVA 会话连着时**才收集（`CastHttpServer.sessionCount`），播放器用 `hasReportSubscribers` 决定要不要报进度；进度按整秒报（轮询 100ms 一次）
- 只接收 aid/cid/epid/roomId，不播手机给的流地址：播放器用自己的登录态重新取流
- 没有局域网地址（网线没插 / Wi-Fi 没连）时 `start()` 返回 false；端口 9958 被占时退到任意空闲端口（LOCATION 带实际端口）

#### 11.18.3 没验证到的

- `SsdpResponder`（UDP 组播）和 `LocalAddresses` 没有单测，只在 `CastHttpServerTest` 里用裸 socket 把 HTTP + NVA 长连接在回环地址上走了一遍；真机上「手机投屏列表出现本机 → 投屏 → 暂停/进度回传」要拿手机实测
- 手机端对 `\r\n` 行尾、`friendlyName` 非中文、UUID 前缀 `atvbilibili&` 的依赖都来自参考实现，没有抓包对照

#### 11.18.4 权限与安全

- Manifest 新增 `ACCESS_NETWORK_STATE`、`ACCESS_WIFI_STATE`、`CHANGE_WIFI_MULTICAST_STATE`（Wi-Fi 省电会丢组播，要拿 `WifiManager.MulticastLock`，有线不受影响）；`INTERNET` 由 player 模块声明
- 局域网内任何人都能让电视播放 aid/cid/epid 指定的视频，与任何 DLNA 接收端一样；介意的话在「其他设置」关掉
- 日志里只有动作名与 aid/cid，不记正文（PlayUrl 的正文带手机账号的签名地址）
