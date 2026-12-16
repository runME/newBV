# 踩坑：Android TV 界面

> 本文是 [AGENTS.md](../../../AGENTS.md) 的分册：§11.1 Android TV 适配、§11.2 Compose TV 焦点管理、§11.3 StateFlow 与 Compose、§11.11 TV Material3 触屏适配、§11.14 主题与背景、§11.17 图片按显示尺寸向 CDN 请求。章节号与拆分前一致，其余章节见根文件和 `docs/agents/` 下的其他分册；正文里写的「§x.y」都按原章节号引用。

---

### 11.1 Android TV 适配

#### 11.1.1 Manifest Launcher Category

Android TV 的首页只显示 `LEANBACK_LAUNCHER`，不认 `LAUNCHER`（手机用）。不设置则 App 不出现在 TV 桌面应用列表中。

```xml
<!-- ✅ 正确：TV -->
<category android:name="android.intent.category.LEANBACK_LAUNCHER" />

<!-- ❌ 错误：手机 -->
<category android:name="android.intent.category.LAUNCHER" />
```

#### 11.1.2 density 适配

1080p TV 模拟器系统 density 为 320（即 320/160 = 2.0f）。在 `MainActivity.setContent` 中需设置 `LocalDensity.current.density = 2.0f`，否则 UI 元素尺寸异常。

#### 11.1.3 自定义 Typography

TV 观看距离远（3m+），Compose 默认字号偏小。需在 `core/theme/Typography.kt` 中自定义字号，比 Material3 默认大 1.2-1.5 倍。

#### 11.1.4 HTTP 明文流量

正式包（release / preview）的网络安全配置默认禁止明文流量、只信任系统 CA。接口会原样下发 `http://` 的地址
（封面图、部分 CDN 的视频与直播流，其中 PCDN 节点只有 HTTP），所以只对 B 站 CDN 按域名放行明文，
配置在 `app/src/main/res/xml/network_security_config.xml`：

```xml
<base-config cleartextTrafficPermitted="false">
    <trust-anchors>
        <certificates src="system" />
    </trust-anchors>
</base-config>
<domain-config cleartextTrafficPermitted="true">
    <!-- 视频 / 直播 CDN：upos-sz-mirror*、cn-*；PCDN：*.mcdn.bilivideo.cn:4483、*.szbdyd.com；海外：*.akamaized.net -->
    <domain includeSubdomains="true">bilivideo.com</domain>
    <domain includeSubdomains="true">bilivideo.cn</domain>
    <domain includeSubdomains="true">szbdyd.com</domain>
    <domain includeSubdomains="true">akamaized.net</domain>
    <!-- 图片：i0/i1/i2.hdslb.com、archive.biliimg.com -->
    <domain includeSubdomains="true">hdslb.com</domain>
    <domain includeSubdomains="true">biliimg.com</domain>
</domain-config>
```

- **不要改回全局明文 + 信任用户 CA**（2026-07 为了修封面图不显示曾这么写过）：信任用户 CA 意味着任何装了代理证书的网络都能解密应用流量。
  `NetworkSecurityConfigTest` 解析这份 XML，把「默认禁止、只放行上述域名、不信任用户 CA」钉住
- debug 包用的是 `app/src/debug/res/xml/` 下的同名文件：全局允许明文并信任用户安装的 CA，只为抓包和连本地假服务，不随正式包分发
- B 站图片 CDN 都支持 HTTPS：`BiliImageUrls` 把 `http://` 和协议相对地址统一升级为 `https://`，白名单只是给没经过它的地址兜底
- 直接以「IP:端口」下发的 PCDN 地址没法按域名放行，会被拦下后走换源回退。排查时用 `adb shell tcpdump` 抓明文流量看 Host，
  遇到新的 B 站域名先加进配置和 `NetworkSecurityConfigTest`

### 11.2 Compose TV 焦点管理

#### 11.2.1 弹窗必须用 Dialog 而非 AnimatedVisibility

**问题**：用 `AnimatedVisibility` + 全屏 `Box` + `.focusable()` 实现弹窗，D-Pad 方向键会穿透到下层内容（如左侧导航栏），`.focusable()` 无法阻止。

**原因**：`AnimatedVisibility` 只是叠层在内容上，Compose 焦点系统仍可在所有可见的 focusable 节点间导航。

**解决方案**：使用 `Dialog`，它创建独立窗口，焦点被正确限制在弹窗内。

```kotlin
// ✅ 正确：Dialog 创建独立窗口，焦点不外逃
Dialog(
    onDismissRequest = { showPanel = false },
    properties = DialogProperties(usePlatformDefaultWidth = false),
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.6f)),
    ) {
        PanelContent(
            modifier = Modifier
                .align(Alignment.Center)
                .width(400.dp),
        )
    }
}

// ❌ 错误：AnimatedVisibility 焦点会穿透
AnimatedVisibility(visible = showPanel) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.6f))
            .focusable(),  // 无效，D-Pad 仍可逃逸
    ) { ... }
}
```

#### 11.2.2 AnimatedVisibility 需手动请求焦点

`AnimatedVisibility` 内容出现时不会自动聚焦。需要：

```kotlin
val focusRequester = remember { FocusRequester() }
LaunchedEffect(Unit) {
    runCatching { focusRequester.requestFocus() }
}
BackHandler { visible = false }  // 同时处理返回键
```

#### 11.2.3 TV Material3 Card 选中框

TV Material3 的 `Card` 自带 `border` 参数。**不要**在 modifier 上再叠加 `focusedBorder()` 扩展，否则选中时出现双层边框。

```kotlin
// ✅ 正确：用 CardDefaults.border
Card(
    border = CardDefaults.border(focusedBorder = Border(width = 2.dp, color = ...)),
) { ... }

// ❌ 错误：叠加 focusedBorder modifier 导致双层
Card(
    modifier = Modifier.focusedBorder(),
) { ... }
```

#### 11.2.4 弹窗宽度限制

弹窗组件内部不要用 `fillMaxWidth()`（撑满屏幕宽度太大），应由调用方通过 `Modifier.width(400.dp)` 控制宽度。

#### 11.2.5 路由跳转返回后焦点丢失

**问题**：详情页有多个可聚焦元素（封面、UP 按钮、点赞、投币、收藏、Tag Chip 等）。用户点击某个元素跳转到目标页，返回后焦点落在错误位置（如最后一个可聚焦元素）或丢失。

**原因**：Compose Navigation 路由跳转时，源页面被移出 composition；返回时重新组合，焦点系统不知道之前哪个元素有焦点，默认聚焦到第一个或最后一个可聚焦节点。

**解决方案**：所有涉及路由跳转的可聚焦元素必须接入 `FocusSaver`（见 §8.2.1）。核心原理：
- 元素获得焦点时，通过 `onFocusChanged` 保存 key 到 `rememberSaveable` 状态
- 页面重新组合后，`RestoreFocus()` 读取保存的 key，通过对应的 `FocusRequester` 重新请求焦点
- LazyRow 中的 item 需加 50ms 延迟等待子项组合完成（`RestoreFocus()` 已内置）

**常见遗漏**：LazyRow / LazyColumn 中的可点击 item（如 Tag Chip、相关视频卡片）容易忘记接入焦点追踪，导致从这些 item 跳转返回后焦点恢复到其他元素。

#### 11.2.6 Dialog 初始焦点：首次布局后只请求一次

**问题**：对话框的初始焦点要么请求不到（内容还没组合，`requestFocus()` 静默失败，打开后对话框里没有元素获得焦点），要么每次重新布局都被抢回初始位置——遥控器把焦点移到别的项上，一有布局变化就被拉回第一项（部分电视 ROM 上按一下键就触发重新布局）。

**原因**：Dialog 内容在独立的子组合里，比外层的 `LaunchedEffect` 晚应用，在外层请求时 FocusRequester 还没绑定到节点；内容内部的 `LaunchedEffect` 又早于首次布局，此时经容器回退到「第一个可聚焦后代」的请求不生效。而无条件写在 `onGloballyPositioned` 里，则此后每次重新布局都会再请求一次。

**解决方案**：用 `InitialFocusRequest`（`ui/component/dialog/InitialFocusRequest.kt`），经 `Modifier.onGloballyPositioned` 挂在对话框内容上，首次布局完成后只请求一次。FocusRequester 绑在目标可聚焦节点上；绑在不可聚焦的容器上时，聚焦它的第一个可聚焦后代。不要把初始焦点请求写在 Dialog 外层。

#### 11.2.7 TV FilterChip 聚焦时容器反色，文字颜色不能写死

**问题**：搜索筛选弹窗里，已选中的筛选项聚焦后变成白底白字。

**原因**：TV Material3 的 Chip 聚焦时容器反色成 `inverseSurface`，而选中项的文字色仍取选中态的浅色。

**解决方案**：不要给 Chip 里的文字写死颜色，由 Chip 按焦点/选中状态下发内容色；并显式把「聚焦 + 选中」的内容色指定为 `inverseOnSurface`（`FilterChipDefaults.colors(focusedSelectedContentColor = ...)`）。参考 `SearchResultFilter.kt` 的 `FilterChipGroup`。

#### 11.2.8 用方向键滚动的长文本：focusable 必须包在滚动容器外面

**问题**：长评论展开后限高滚动，想让它成为独立的焦点停靠点（聚焦后上下键先在正文内滚动，滚到头再把焦点交给上/下一个元素）。但焦点从下面的按钮往上走时进不到正文。

**原因**：`focusable()` 写在 `verticalScroll()` 里面时，焦点节点的范围是整篇全文，方向搜索时它和下方按钮在纵向上重叠，会被判定为「不在上方」而直接略过。

**解决方案**（`CommentsDialog.kt` 的 `CommentMessage`）：

```kotlin
Box(
    modifier = modifier
        .heightIn(max = ...)                 // 限高
        .onPreviewKeyEvent { /* 上下键滚动正文 */ }
        .onFocusChanged { ... }
        .focusable(enabled = scrollable),    // 焦点节点 = 限高后的可视区域
) {
    Box(modifier = Modifier.verticalScroll(scrollState)) { Text(text) }
}
```

- `scrollable = scrollState.maxValue > 0`：全文放得下时不可聚焦，不额外占用一次方向键（`maxValue` 首次布局后才有值，读取它会自动订阅）
- `onPreviewKeyEvent` 只处理 KeyDown：把焦点移进来的那一次按键（KeyDown 派发给上一个焦点）不会重复触发滚动
- 滚动方向上还有内容才消费按键，到头后返回 `false` 交给列表移动焦点
- 按住不放时系统连发 KeyDown（`repeatCount > 0`），此时改为逐行推进而不是每次翻一屏

#### 11.2.9 确认键：手写按键处理用 `isConfirm()`，不要自己列键

**问题**：同一屏里，普通的 TV Material 按钮按得动，播放器和设置菜单却对遥控器的 OK 键没反应；换一个遥控器又都正常。

**原因**：遥控器、飞鼠、带键盘的遥控器，OK 键发的不一定是 D-Pad 中心或 Enter，有的是**数字键盘 Enter**（keycode 160）。Compose Foundation 的 `clickable` 和 TV Material 的 `Surface(onClick)` 都认它（TV Material 1.1.0 的 `acceptableEnterClickKeys` 是 `[DPAD_CENTER, ENTER, NUMPAD_ENTER]`），所以普通按钮没问题。`onKeyEvent` / `onPreviewKeyEvent` 里手写的判断则各写一份 `listOf(Key.Enter, Key.DirectionCenter)`，数字键盘 Enter 落不进任何分支；「非确认键的 KeyUp 吞掉」那种写法还会把它的 KeyUp 一起吞了，被聚焦的普通按钮也跟着点不动。

**解决方案**：

- 确认键只在 `core/focus/KeyEventExt.kt` 定义一份：`CONFIRM_KEYS`（D-Pad 中心、Enter、数字键盘 Enter），播放控制另加空格是 `PLAY_CONTROL_CONFIRM_KEYS`。判断用 `event.isConfirm()` / `event.isConfirmOrSpace()`；要在 `when (key)` 里枚举的用 `in CONFIRM_KEYS`。按键处理里不要出现 `Key.Enter`、`Key.DirectionCenter` 的字面比较——`grep -rn 'Key\.\(DirectionCenter\|Enter\)' app/src/main` 应该没有结果
- 「放行确认键的 KeyUp、吞掉其余 KeyUp」的预览处理，放行条件也用 `isConfirm()`：菜单项的点击靠 KeyUp 触发，这里少放行一个键，聚焦的项就收不到
- 回归测试是 `core` 的 `KeyEventExtTest`：用 MockK 造 `android.view.KeyEvent`，走的是和真机一样的「Android 键码 → Compose `Key`」映射，JVM 上跑

#### 11.2.10 焦点 key 跟着内容走，位置只当退路

**问题**：在历史页第 12 个卡片上打开视频，在播放器里又从 UP 主页看了别的视频（或用「播放全部」连看几集），回到历史页，焦点落在上面第几个卡片上，而不是刚才看的那一条。

**原因**：key 用下标（`"history_$index"`）时，`FocusSaver` 存的是「当时第几项」。离开页面期间列表变了——`mergeHistory` 把新记录插到最前面、已有记录保持原位——同一个下标上换成了别的内容，焦点就恢复到邻居身上。

只换成内容 key 也不够：内容本身没了（取消收藏、从稍后再看删除）之后，`RestoreFocus` 找不到对应的 requester，什么都不做，页面里就没有节点持有焦点。下标写法在这种场景下反而是对的（焦点落在补到这一格的项上）。两种写法各对一半，所以每一项两个 key 都要。

**解决方案**：会变动的列表，每一项都写两个 key。

```kotlin
modifier =
    Modifier.focusSaverItem(
        focusSaver,
        "history_${item.stableKey}",      // 内容 key：这一条内容是谁
        slotKey = "history_slot_$index",   // 位置 key：它在列表的第几格
    )
```

恢复时内容 key 还在就回原内容；不在了就回占着这一格的项；这一格也没了就不动。位置标识和内容 key 要用不同的前缀，两者登记在同一张表里。

- 内容身份用现成的：历史的 `HistoryItem.stableKey`、稍后再看的 `oid`、收藏的 `id`、关注的 `mid`、搜索历史的词。同一个 `FocusSaver` 被多个列表共用时（主页各 Tab 共用一个），前缀里带上列表名
- 推荐流、热门这类拉取之后内容不会换位的信息流，继续用下标没有问题
- 页面停留期间的删除不用管：`mutableStateListOf` 原地增删，Compose 自己会把焦点留在同一位置（见 `ToViewScreen` 的注释）
- 测试是 `FocusSaverTest`（JVM，把「请求焦点」换成记录器，看它挑了谁）

#### 11.2.11 页内搜索：入口节点不能跟着列表一起没了

历史、收藏、UP 空间三页各有一个页内搜索（`ui/component/search/InPageSearch.kt`：`InPageSearchButton` 入口 +
`InPageSearchDialog` 输入弹窗）。接进别的列表页时注意下面几条。

**问题**：历史页原来在没有记录时提前返回，整页只有居中的一句「没有观看记录」。加上搜索之后，搜不到东西的那一刻
列表被清空，页面切换到那一句——原来聚焦的搜索按钮随网格一起被移除。聚焦的节点一被移除，整棵焦点树都会被清空
（`ListFooterTip` 里为重试按钮绕的就是这个坑），遥控器按什么都不动。

**解决**：空列表的提示做成网格里的一项，不再提前返回。搜索按钮是网格的第一个整行、带固定的 `key`，列表清空、
换成搜索结果、再清回来，它一直是同一个节点，焦点不用人管。页面里任何时候都至少有一个可聚焦的节点。

其余几条：

- **弹窗**沿用 `Dialog` + `InitialFocusRequest`（§11.2.1、§11.2.6），初始焦点在软键盘的 A 上。输入框只用来显示，
  不做成可聚焦的文本框：方向键按上去不会弹出系统输入法。软键盘只有 A–Z、0–9，中文靠手机输入，所以输入框旁边
  放着 `PhoneInputButton`
- **手机发来的词要有人接**：弹窗开着时 `RemoteInputService.retainFilter(owner)`，关弹窗 `releaseFilter`。这期间
  手机发的词走 `filterKeywords`，由弹窗收集后直接应用，不跳到搜索结果页、不记搜索历史（见
  [diagnostics.md](diagnostics.md) §11.23.2）。漏了这一步，手机一发词就被拽去全站搜索
- **`PhoneInputDialog` 要换说明文字**：默认说的是「电视直接开始搜索」，页内搜索要传 `description`，不然手机那头的人
  以为会跳到搜索结果页
- **关键词什么时候留着**：历史、空间页刷新时保留（重搜第一页）；收藏页**换收藏夹就清掉**（按上一个夹子的词筛，
  这个夹子看着像空了），刷新时留着——刷新会落回第一个收藏夹，`refreshFavorite` 已经把 `currentFolderId` 清成 -1，
  不算换夹子；退出登录、换号一律清掉。空白的关键词等于取消搜索，由 ViewModel 分（`searchHistory` /
  `searchFavorites` / `searchVideos`），界面只管把词交上去
- **「播放全部」的补页要带着关键词**（`favoriteQueuePageLoader`）：队列是筛过的，补页不带词的话连播会接到不匹配的视频
- 按关键词搜的时候分页状态从头来：历史改按页码（搜索接口不看游标），空间页的 `videoPage` 重置。
  `loading` 在发起点同步置上（同 `UserSpaceViewModel.loadVideos` 的做法），紧接着的重复调用会被防重入拦下
- 「删除」键按码点删（`dropLastCodePoint`）：手机发来的词里有 emoji 时只删一个 char 会剩下半个代理项
- **网格里整行的入口按钮要拿 `Row` 套一层**：整行的 item 会把按钮拉满一行（历史页第一版就是这样，一整条浅色横条），
  套住后它只占内容那么宽。收藏页那一行本来就放着「播放全部」，不受影响
- 从上方 Tab 往下按，落点按二维就近算：历史页的「重试」按钮在 Tab 正下方时，DOWN 落在它上面而不是左上角的搜索按钮，
  再按 LEFT 才到。要紧的是页面里始终有节点持焦，落点本身不用强求

**验证记录（2026-12-16，模拟器 Pixel_8、density 240、r348 debug 包、未登录）**

- UP 空间页对着真实服务端走通：搜「4K」只剩一条、按钮变成「搜索「4K」」；弹窗关掉后焦点回到按钮，DOWN 到卡片；
  再开弹窗时词已经填好、多了「清除搜索」；搜没有的词显示「这个 UP 的投稿里没有匹配「zz」的视频」，焦点还在按钮上；
  「清除搜索」回到全部投稿
- 历史页未登录：入口、弹窗、焦点都对，搜索请求发出去回 -101，显示成可重试的失败
- 手机输入没有真手机，用 `adb forward` + `curl` 冒充：页内搜索弹窗开着时 `acceptsSearch` 为 true，POST 的词直接应用到了
  当前页面，两个弹窗都关了，没有跳到搜索结果页（日志里没有 `[INPUT] search from phone`），弹窗关了服务就停

**同一天在登录着的盒子上验过的**（UGOOS AM6B PLUS，r350 preview 包，只读操作、没点任何卡片）：

- 个人页页签从左到右是收藏、历史、追番、稍后再看，默认停在收藏（默认置顶的 Tab 改成了收藏，见 `PersonalTabOrder.kt`）
- 收藏页搜「4K」：当前收藏夹剩 6 条，「播放全部」跟着变成 (6)；换到别的收藏夹，关键词清掉
- 历史页搜「07」：返回 2 条，标题、封面、进度条、UP 名都对；「清除搜索」回到完整历史，焦点一直在搜索按钮上
- **没验证的**：真手机扫码；历史搜索结果多于一页时的翻页；历史里的番剧条目；设置里「个人页置顶 Tab」选项的顺序

---

### 11.3 StateFlow 与 Compose

#### 11.3.1 必须用 collectAsState()

在 Composable 中读取 `StateFlow` 必须用 `collectAsState()`，**不能**用 `.value`。`.value` 只读取当前值，不会在数据更新时重组 UI。

```kotlin
// ✅ 正确：UI 随数据更新
val uiState by viewModel.uiState.collectAsState()

// ❌ 错误：UI 不响应更新
val uiState = viewModel.uiState.value
```

#### 11.3.2 `StateFlow.update` 的变换里不做 IO

**问题**：`updateUgcPages` 原先在 `StateFlow.update { }` 的变换里逐个视频串行请求分 P。

**原因**：`update` 是 CAS 循环——变换执行期间列表一旦被别的写入替换，整个变换会用新值从头再跑一遍，里面的网络请求也跟着重跑；变换里挂起得越久，越容易撞上。

**解决方案**：变换函数必须是纯计算。先取快照、在 `update` 外面做 IO，结果一次性合并回去（合并前核对状态没有换代）。给多个条目补数据时限制并发（最多 3 个，避免触发风控），已经查过的不再请求。

---

### 11.11 TV Material3 触屏适配

#### 11.11.1 tvClickable/tvSelectable 不处理触屏事件

**问题**：TV Material3 的 `tvClickable()` / `tvSelectable()` 仅处理 D-Pad Enter 键事件，不含 `pointerInput`，触屏点击完全无效。

**原因**：TV Material3 设计目标是 D-Pad 遥控器，触屏手势需要额外补充。

**解决方案**：`core/focus/TouchClickable.kt` 提供 `Modifier.touchClickable()` 扩展：

```kotlin
fun Modifier.touchClickable(
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
): Modifier = composed {
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnLongClick by rememberUpdatedState(onLongClick)
    val hasLongClick = onLongClick != null
    val focusRequester = remember { FocusRequester() }

    this
        .focusRequester(focusRequester)
        .pointerInput(hasLongClick) {
            detectTapGestures(
                onTap = {
                    runCatching { focusRequester.requestFocus() }
                    currentOnClick()
                },
                onLongPress = if (hasLongClick) { { ... } } else { null },
            )
        }
}
```

**关键要点**：

1. **不能用同一 modifier 链叠加多个 `pointerInput`**：`clickable` + `pointerInput(detectTapGestures)` 会导致内层消费 DOWN 事件，外层跳过。只能用单个 `pointerInput`
2. **`composed` + `rememberUpdatedState`**：确保回调始终为最新值
3. **触屏点击请求焦点**：通过 `FocusRequester.requestFocus()` 使焦点驱动逻辑（如 Tab 切换）在触屏模式下正常工作
4. **使用方式**：在 TV Material3 组件的 `onClick` 参数外，同时添加 `Modifier.touchClickable(onClick = ...)` 补充触屏支持

#### 11.11.2 Vector Drawable tint 不解析

**问题**：原版 BV 的 vector drawable XML 带有 `android:tint="?attr/colorControlNormal"`，在 Compose 中不解析为正确颜色，图标不可见。

**解决方案**：在 `Icon` 组件上显式指定 `tint = Color.White`：

```kotlin
Icon(
    painter = painterResource(id = iconRes),
    contentDescription = ...,
    tint = Color.White,  // 显式指定，不依赖 XML 中的 tint
)
```

#### 11.11.3 播放器设置菜单三级展开需手动更新焦点状态

**问题**：设置菜单（画质/弹幕/字幕）的二级菜单点击展开三级菜单时，三级菜单不可见或焦点不正确。

**原因**：二级菜单的 `onClick` 只展开了三级菜单的可见性，未通知父组件焦点状态变化。

**解决方案**：在二级菜单的 `onClick` 中增加 `onFocusStateChange(MenuFocusState.Items)`：

```kotlin
// PictureMenu.kt / DanmakuMenu.kt / ClosedCaptionMenu.kt
MenuItem(
    title = ...,
    onClick = {
        // 展开三级菜单
        onExpandChange(...)
        // 通知父组件焦点进入 Items 状态
        onFocusStateChange(MenuFocusState.Items)
    },
)
```

#### 11.11.4 视频铺满溢出

**问题**：播放器使用 `RESIZE_MODE_FILL` + `.fillMaxSize().aspectRatio()`，视频被拉伸溢出屏幕。

**原因**：原版 BV 用 `RESIZE_MODE_FILL` + `.fillMaxHeight().aspectRatio()` 约束尺寸。newBV 误改为 `.fillMaxSize().aspectRatio()` 导致尺寸约束失效。

**解决方案**：改用 `RESIZE_MODE_FIT` + `.fillMaxSize()`，让 `PlayerView` 自己处理 letterbox：

```kotlin
// BvVideoPlayer.kt
resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT

// VideoPlayerScreen.kt
BvVideoPlayer(
    modifier = Modifier.fillMaxSize(),  // 不再手动 aspectRatio
    videoPlayer = videoPlayer,
)
```

#### 11.11.5 播放器手势抢事件导致按钮"点不动"

**问题**：播放器底部快捷按钮（TV Material3 `Surface` + `touchClickable`）点击无反应，反而把控制器收起；偶尔生效、偶尔不生效。

**原因**：`playerGestures` 挂在播放器根节点上，它在 `awaitPointerEvent(Main)` 中对**每个**移动事件调用 `change.consume()`（即使位移还没超过拖拽阈值），并且继续跟踪已经被子组件消费的按下事件。子组件 `detectTapGestures` 的 `waitForUpOrCancellation` 只要发现 change 被消费就判定手势取消，按钮点击被吞掉，父节点的单击逻辑接手（切换控制器显隐）。真实手指点按时几乎一定有 1~2px 抖动，所以表现为"按钮点不动"。

**解决方案**：

1. `awaitFirstDown(requireUnconsumed = false)` 之后先 `onUserInteraction()`（保证按钮点击也能续期自动隐藏），再判断 `firstDown.isConsumed` → 直接 `return@awaitEachGesture`，把整个手势让给子组件
2. 累计位移超过 `viewConfiguration.touchSlop` 之前**不消费**移动事件，超过后才判定方向并消费
3. 拖拽阈值统一用 `viewConfiguration.touchSlop`，不要硬编码 10px（低于系统 slop，点按抖动就会被判成拖拽）

**回归测试**：`PlayerGestureInteractionTest#tapWithJitter_onChildButton_stillClicks` 和 `#controllerButtonRow_isClickable`（直接组合 `ControllerVideoInfoBottom`，带 2px 抖动点击播放/暂停按钮）。撤掉上述修复后前者必然失败。

#### 11.11.6 播放器手势的其他细节坑

- **亮度/音量同构**：两者都按「竖直位移 / (容器高度 × `VERTICAL_DRAG_RANGE_RATIO`)」换算成满量程比例，再各自加到 float 状态上（亮度写窗口属性、音量按比例四舍五入成系统整数格）。不要用固定像素或逐帧取整（`deltaY / 80` 每帧恒为 0，音量滑不动）
- **单击立即派发**：手写双击判定时若单击立即执行，双击暂停会先切一次控制器。单击应延迟 `viewConfiguration.doubleTapTimeoutMillis` 派发，双击时取消待派发的单击
- **亮度调节**：`window.attributes.screenBrightness` 作用于整个窗口，退出播放器**不做**还原（与官方 App 行为一致，实测不需要）；首次调节从系统亮度起跳，不要固定 0.5
- **长按倍速**：用协程 `delay(viewConfiguration.longPressTimeoutMillis)` 计时，抬手或开始拖动时结束；在 `finally` 里恢复倍速，避免播放器销毁时倍速残留
- **`pointerInput(Unit)` 闭包陈旧**：手势 modifier 用 `Modifier.composed` + `rememberUpdatedState` 包裹回调。否则 `pointerInput(Unit)` 只在首次组合时捕获回调，后续重组（如倍速变化）读到的都是旧值

---

### 11.14 主题与背景

#### 11.14.1 播放器留白变灰：嵌套 BVTheme 的 Surface 会重绘底色

**问题**：16:9 屏播放 4:3 视频，左右留白不是纯黑而是深灰（`#222222`）；`modifier.background(Color.Black)` 明明在，却不生效。

**原因**：`BVTheme` 内部用 `TvSurface` 铺底，其默认 `containerColor = colorScheme.surface`。深色主题下该值为 `BVColors.DarkSurface = #222222`。播放器为了在浅色应用下固定深色覆盖层文字，在 `VideoPlayerController`/`LivePlayerController` 内**嵌套**调用了一次 `BVTheme`，于是这层 `TvSurface` 在外层 `Box(background(Color.Black))` **之上**又铺了一层 `#222222`，4:3 画面两侧露出的就是它。原版 BV 是纯深色、全应用只在 Activity 根部调一次 `BVTheme`，播放器黑底直接盖在主题 Surface 之上，所以没有这个问题。

**解决方案（方案 B）**：给 `BVTheme` 增加 `surfaceColor: Color? = null` 参数（null = `colorScheme.surface`），播放器传 `Color.Black`：

```kotlin
BVTheme(themeMode = ThemeMode.Dark, density = ..., surfaceColor = Color.Black) { ... }
```

注意：`TvSurface` 的 `contentColor` 必须**显式**给 `colorScheme.onSurface`。`SurfaceDefaults.colors` 默认是 `contentColor = contentColorFor(containerColor)`；`ColorScheme.contentColorFor` 只对配色方案中已有的容器色配对，`Color.Black` 配不上会返回 `Unspecified`，composable 版 `contentColorFor` 再用 `takeOrElse { LocalContentColor.current }` 回退到**外层继承**的内容色（浅色 App 主题下是深色文字），叠在黑底上会看不见。原实现 `containerColor = colorScheme.surface` 恰好命中 `surface` 才自动得到 `onSurface`——**改 containerColor 会连带影响 contentColor 的自动配对**。

**备选**：① 在主题内层、content 之前再铺一层黑 Box（局部绕过）；② 让 `TvSurface` 恒透明、背景交给 `MainActivity` 的 `Surface`；③ 拆分"提供配色"与"绘制 Surface"两个 composable（最彻底）。当前只有 `MainActivity` + 两个播放器 Controller 三处调用 `BVTheme`，改动面很小。

---

### 11.17 图片：按显示尺寸向 CDN 请求

#### 11.17.1 封面与头像一律走 `BiliImage`

**问题**：接口返回的封面是原图，直接交给 `AsyncImage` 会把整张原图下载下来再缩小。实测同一张图原图 570 KB，首页卡片大小的封面只需要 15 KB。

**解决方案**：`BiliImage`（`app/ui/component/BiliImage.kt`）按显示区域的像素尺寸换成 CDN 缩放后的地址，规则在 `util/BiliImageUrls.kt`。

- 固定尺寸的元素直接给 `minWidth` / `minHeight`，首帧就能发出请求；尺寸未知时不发请求，避免先下一张原图。
- 实测尺寸比请求时大（首次布局、调过界面缩放）会换成更大的图。
- `ContentScale.Crop` 时默认让 CDN 居中裁剪（`crop`），画面相同而传输更少；等比显示时不裁剪。
- 高度由图片自己决定的（铺满宽度的头图）用 `intrinsicHeight = true`，只按宽度缩放，此时不看实测高度。
- 只处理 B 站图片 CDN 上的地址，其它地址原样加载。

**测试**：`BiliImageUrlsTest`。
