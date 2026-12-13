# 常见模式参考

> 本文是 [AGENTS.md](../../AGENTS.md) 的分册：§8 常见模式参考。章节号与拆分前一致，其余章节见根文件和 `docs/agents/` 下的其他分册；正文里写的「§x.y」都按原章节号引用。

---

## 8. 常见模式参考

### 8.1 网络请求 + Repository 模式

参考原版 `bv/bili-api/.../repositories/VideoPlayRepository.kt`，但用 Hilt 注入 + Result 封装。

### 8.2 Compose TV 焦点管理

- 使用 Compose 官方 `focusRestorer` 保持列表焦点
- `core` 模块提供 `focusedBorder` / `focusedScale` 扩展（`FocusExt.kt`）
- `focusedBorder` 根据 `InteractionTracker` 的 `InputMethod` 动态显示：触屏时隐藏，遥控器时显示
- `KeyEventExt` 提供 D-Pad 方向键判断扩展（`isDpadUp` / `isDpadDown` / `isConfirm` 等）

#### 8.2.1 路由跳转后的焦点恢复（强制）

**所有涉及路由跳转的可聚焦元素（按钮、卡片、Chip 等）必须接入 `FocusSaver`**，否则用户从目标页返回后焦点会落在错误的元素上。

项目提供统一的焦点恢复器 `FocusSaver`（`app/ui/component/FocusSaver.kt`），使用 String key，适用于列表/网格（key = `"item_$index"`）和混合布局（key = `"cover"`、`"like"` 等）。

**两种使用模式**：

| 模式 | 适用场景 | 创建方式 | 示例 |
|---|---|---|---|
| **共享 FocusSaver** | MainScreen 内的页面（导航栏 + 内容区共享） | MainScreen 创建，通过参数传递给子组件 | 首页推荐网格、直播浏览页 |
| **独立 FocusSaver** | 独立导航目的地（详情页、设置页等） | 页面内 `rememberFocusSaver()` 创建 | 视频详情页、设置页 |

**共享模式**（MainScreen 内）：导航栏和内容区共享同一个 FocusSaver，避免多个独立 saver 竞争焦点（如返回详情页后焦点错误落在导航栏设置按钮上）。每个内容页用唯一 key 前缀（如 `"rcmd_$index"`、`"popular_$index"`）避免 AnimatedContent 切换时 key 冲突。

**使用步骤（3 步）**：

```kotlin
// 1. 创建 FocusSaver（独立页面）或接收参数（MainScreen 子页面）
val focusSaver = rememberFocusSaver()

// 2. 在屏幕顶层调用 RestoreFocus()，用于返回时恢复焦点
focusSaver.RestoreFocus()

// 3. 每个可聚焦元素接入：使用 focusSaverItem 扩展
Card(
    modifier = Modifier.focusSaverItem(focusSaver, "cover"),
    onClick = { navController.navigate(...) },
) { ... }

// LazyRow 中的 item 同样需要接入（每个 item 用唯一 key）
items(detail.tags) { tag ->
    val tagKey = "tag_${tag.id}"
    SuggestionChip(
        onClick = { navController.navigate(...) },
        modifier = Modifier.focusSaverItem(focusSaver, tagKey),
    ) { Text(tag.name) }
}
```

**关键注意事项**：

1. **LazyRow / LazyColumn 中的 item**：`RestoreFocus()` 内置 50ms 延迟，确保 LazyRow 子项完成组合后再请求焦点。如果跳过这一步，`focusRequesterFor(key)` 返回的 `FocusRequester` 尚未与实际节点绑定，`requestFocus()` 会静默失败
2. **首次进入页面**：`savedKeyValue()` 为空时，手动 `requestFocus()` 到默认元素（如封面卡片）
3. **key 唯一性**：列表 item 的 key 必须包含唯一标识（如 `"tag_${tag.id}"`），不能用纯索引（滚动后索引变化导致恢复到错误 item）
4. **`FocusSaver` 用 `rememberSaveable`**：跨配置变更（如旋转）和进程恢复保持焦点 key
5. **MainScreen 内的页面用共享 FocusSaver**：通过参数传递，不要自建。key 加页面前缀（如 `"rcmd_$index"`、`"live_rec_$roomId"`）避免 AnimatedContent 切换时冲突

### 8.3 DataStore Prefs

参考原版 `bv/app/.../util/Prefs.kt` 的 `PrefDelegate` 模式，但迁移到 `data/datastore/` 模块。

### 8.4 播放器状态机

参考原版 `bv/app/.../ui/state/PlayerUiState.kt` 的 sealed class 设计。

### 8.5 图片加载

封面、头像一律用 `BiliImage`（`app/ui/component/BiliImage.kt`），它按显示区域的像素尺寸向 CDN 要缩放后的图，规则与注意事项见 §11.17.1。新写的界面不要直接拿 `AsyncImage` 加载 B 站的封面。
