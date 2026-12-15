# 接口开发规范

> 本文是 [AGENTS.md](../../AGENTS.md) 的分册：§4 接口开发规范、§11.15 B 站业务上的隐性约束。章节号与拆分前一致，其余章节见根文件和 `docs/agents/` 下的其他分册；正文里写的「§x.y」都按原章节号引用。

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

### 4.6 非 B 站的第三方接口要隔离

空降助手（跳过恰饭片段，`SponsorBlockHttpApi`）是目前唯一的第三方接口，做法记在这里，以后再接别的照此办理：

- **单独的 Ktor 客户端**，只共用 OkHttp 引擎（`useSharedBiliClient`，连接池与超时复用）：不加 `BiliUserAgent`、不挂 `encApiSign` 这类签名拦截器、不带 Cookie。节点不该知道用户是谁，日志里也不记响应体
- **默认关闭、设置页写明**：联网的对象、发出去的内容（这里是 BV 号和分 P 号）写在设置页最上面，用户知情才打开；关闭时一次请求都不发
- 请求头用 `User-Agent: <客户端名>/<版本>` 表明身份。bili-api 是纯 JVM 模块，看不到 `BuildConfig`：版本由 `BVApplication.onCreate` 写进 `SponsorBlockHttpApi.clientVersion`
- 超时短（5 秒）、不重试、失败一律退到「没有数据」；节点是别人架的，响应什么形状都可能出现，解析要宽松且任何输入不抛异常（`SponsorSegmentsParser`）
- 第三方节点的地址写在枚举里（`SponsorBlockServer`），`code` 是持久化编号：已发布的编号不要改、不要复用。加节点是追加，不要删旧的——用户存的偏好靠它还原，删了会落到默认节点上
- 这类功能**不建议提给上游**：原项目是因合规通知停运的，上游要不要承担这个风险由上游维护者决定

---

### 11.15 B 站业务上的隐性约束

#### 11.15.1 默认收藏夹可以改名

默认收藏夹是注册时自动创建的，删不掉，id 在所有收藏夹里最小，但**标题可以被用户改掉**。按标题「默认收藏夹」去找，改过名的用户点收藏只会得到「未找到默认收藏夹」。用 `defaultFavoriteFolder()`（`util/FavoriteFolders.kt`）：先按标题找，找不到取 id 最小的那个，没有任何收藏夹才提示。
