<div align="center">

<img src="app/src/main/res/drawable/ic_banner.webp" style="border-radius: 24px; margin-top: 32px;"/>

# newBV

**BV 的架构重构版**

[![Android Sdk Require](https://img.shields.io/badge/Android-5.0%2B-informational?logo=android)](https://apilevels.com/#:~:text=Jetpack%20Compose%20requires%20a%20minSdk%20of%2021%20or%20higher)
[![License](https://img.shields.io/badge/license-MIT-blue)](./LICENSE)
[![Release](https://img.shields.io/github/v/release/Frost819/newBV?label=release&logo=github)](../../releases)

**newBV 不支持在中国大陆地区内使用，如有相关使用需求请使用 [云视听小电视](https://app.bilibili.com)**

</div>

---

newBV 是基于 [BV](https://github.com/aaa1115910/bv) 重构的 [哔哩哔哩](https://www.bilibili.com) 第三方 `Android TV`
客户端，使用 `Jetpack Compose` 开发，支持 `Android 5.0+`（minSdk 21）。

**这不是 BV 的 1:1 复刻，而是架构重构 + 功能增强。保留了原版 BV 核心使用体验的同时，新增了许多呼声很高的功能，并重构了软件架构。**

> 原版 BV 的代码仍保留在本仓库的 [`bv-feature`](../../tree/bv-feature) 分支。

## 基于 BV 的升级点

### 功能升级

- **直播观看**：直播首页（推荐 / 分区 / 关注 / 直播排行榜）、直播播放（HLS/FLV，多线路手动切换）、HDR 档位（按设备解码能力过滤与展示）、WebSocket 实时弹幕、实时人气、断流自动重连（下播即停）、画质跨直播间记忆、未开播 / 封禁 / 隐藏分别提示
- **评论**：详情页评论预览、独立评论弹窗（全部 / 热门、无限滚动、楼中楼、评论点赞）、根评论楼中楼预览、评论相对时间、回复手动分页、播放器内评论
- **缓存自动清理**：缓存阈值可调（50/100/200/500MB / 不限制）、LRU 自动清理、手动清理、日志占用查看及清理
- **触屏适配**：D-pad / 触屏运行时双模式，播放器手势（快进 / 亮度 / 音量）
- **主题**：黑夜 / 白天 / 跟随系统三档，全新品牌配色
- **视频卡片已播进度条**：历史 / 稍后再看 / UP 主页卡片显示观看进度
- **播放器增强**：点赞·投币·收藏快捷键（长按一键三连）、同时观看人数、自定义快捷键触发提示、起播自动降档与线路切换提示、打开详情 / UP 主空间返回后续播、弹幕分段加载（基于AkDanmaku自研 `danmaku-engine`）、起播不等详情（取流与详情并发）、自动连播预取下一集、换 CDN 兜底、30 秒回看缓冲
- **搜索直达**：搜索框里输入 BV 号 / AV 号 / 视频链接直接打开对应视频（前缀不分大小写）
- **稳定性**：偏好文件损坏、读不出、写不进都不崩溃；登录凭证不进云备份；崩溃日志自动轮转；换号、退出登录后不残留上一个账号的数据与请求
- **画质**：智能修复流（B 站服务端修复的独立清晰度，需大会员，可设为优先）、端侧画质增强（GPU 锐化 + 双三次放大，关闭 / 自动 / 始终开启，掉帧自动降档）
- **诊断与崩溃**：关键操作诊断日志 + 局域网日志网页端；本地崩溃日志 + 可选自建端点上报

### 架构

- 单 Activity + Navigation-Compose
- 完全基于 StateFlow 重构，单向数据流（UDF）
- Hilt 依赖注入
- 仅 Media3 播放器，VOD + Live 双兼容
- 完全删除代理逻辑（ProxyArea / Ali CDN 等）
- 模块化拆分：`app` / `core` / `data` / `bili-api` / `player` / `danmaku` / `danmaku-engine` / `bili-subtitle`

### 性能

在 TV 1080p 模拟器（x86 / API 28）、release 混淆构建下与原版 BV 对比：

| 指标 | newBV | 原版 BV | 提升 |
|---|---|---|---|
| 冷启动 → 首页首帧 | 576 ms | 1076 ms | **快 46.5%**（约 1.87×） |
| Release APK 体积 | 7.20 MiB | 11.97 MiB | **小 39.8%**（约 1.66×） |

其它针对性优化（同一张封面实测）：

- 封面 / 头像按显示尺寸向 CDN 请求缩放后的图：原图 570 KB，首页卡片大小只要 15 KB
- 视频暂停或缓冲时弹幕引擎停止出帧，不再逐帧重绘静止画面
- 未聚焦的卡片不再运行焦点边框动画；弹幕分段的下载与解析离开主线程

### 测试

- 2600+ 个单元测试（JUnit 5 + MockK + Turbine），回归用例逐个做过变异验证
- 接口集成测试（`bili-api` 的 `integrationTest` source set，需真实凭证与网络）

## 构建

### 环境要求

- JDK 17
- Android SDK（compileSdk 36）
- Apple Silicon Mac 无需安装 Rosetta 2：gRPC ≥ 1.76.0 的代码生成插件是 x86_64 + arm64 通用二进制

### 构建类型

| 构建类型 | 混淆 / 资源压缩 | 签名与包名 | 用途 |
|---|---|---|---|
| `debug` | 无 | debug 签名，`.debug` 后缀 | 开发调试（`./gradlew assembleDebug`） |
| `preview` | 有，与 release 一致 | debug 签名，`.debug` 后缀 | 在真机上验证（`./gradlew assemblePreview`）：跑的是和正式包相同的优化后的代码，又能在本地直接安装 |
| `release` | 有 | 正式签名 | 发布包，签名密钥只在 CI 上 |

## 开发文档

- [AGENTS.md](AGENTS.md) — AI 协作开发规范（架构决策、代码规范、测试策略、踩坑经验）
- [player/README.md](player/README.md) — 画质增强设计说明（智能修复、端侧锐化与放大）
- [更新日志](../../releases) — 各版本发布说明与 APK 下载

## 致谢

- [aaa1115910/bv](https://github.com/aaa1115910/bv) — 本项目源自 BV 的重构
- [cat3399/blbl](https://github.com/cat3399/blbl) — 部分实现（弹幕分段加载等）参考 / 移植自该项目
- [akdanmaku](https://github.com/Frost819/AkDanmaku) — 弹幕渲染引擎

## License

[MIT](LICENSE) © aaa1115910, Frost819
