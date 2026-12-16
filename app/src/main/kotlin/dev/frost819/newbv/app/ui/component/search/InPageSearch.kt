package dev.frost819.newbv.app.ui.component.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import dev.frost819.newbv.app.ui.component.dialog.InitialFocusRequest
import dev.frost819.newbv.app.ui.component.dialog.PhoneInputButton
import dev.frost819.newbv.app.ui.component.dialog.PhoneInputDialog
import dev.frost819.newbv.app.viewmodel.common.RemoteInputViewModel
import dev.frost819.newbv.core.focus.focusInvertedColors
import dev.frost819.newbv.core.focus.touchClickable

/**
 * 页内搜索的入口：历史、收藏、空间页按关键词筛自己这一页的列表。
 *
 * 选中后打开 [InPageSearchDialog]。关键词生效时按钮上带着它（「搜索「教程」」）并用主色，
 * 一眼看得出列表不是全部；想回到全部，进弹窗按「清除搜索」。
 *
 * @param keyword 已经生效的关键词；为空表示没在筛选
 * @param onClick 选中后的回调
 * @param modifier 焦点恢复等修饰，由调用方加在上面
 */
@Composable
fun InPageSearchButton(
    keyword: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val filtering = keyword.isNotEmpty()
    Surface(
        onClick = onClick,
        modifier = modifier.touchClickable(onClick = onClick),
        shape = ClickableSurfaceDefaults.shape(shape = RoundedCornerShape(50)),
        colors =
            focusInvertedColors(
                containerColor =
                    if (filtering) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                contentColor =
                    if (filtering) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
            ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = if (filtering) "搜索「$keyword」" else "搜索",
                // 词再长也不能把按钮撑到占满一行：截断，完整的词在弹窗里看得到
                modifier = Modifier.widthIn(max = 280.dp),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 页内搜索的输入弹窗：软键盘打字（只有字母数字），或者用手机输入。
 *
 * 按「搜索」把词交给页面（[onApply]），空白等于取消筛选；按返回或「关闭」什么都不改。
 * 软键盘只有 A–Z、0–9，中文要靠手机：弹窗开着期间手机发来的词直接用上（`RemoteInputService.retainFilter`），
 * 不跳到搜索结果页。
 *
 * 用 [Dialog] 而不是叠层，方向键不会漏到下面的页面（§11.2.1）；初始焦点在键盘的 A 上，
 * 且只在首次布局后请求一次（§11.2.6）。电视上可用高度 720dp，整块放得下；手机横屏更矮，
 * 所以整列可以滚。
 *
 * @param title 弹窗标题，说明是在哪一页里搜，如「搜索历史记录」
 * @param appliedKeyword 已经生效的关键词，打开时填进输入框；为空表示没在筛选
 * @param onApply 按了「搜索」或手机发来了词；参数是去掉首尾空白的词，空白表示取消筛选
 * @param onDismiss 关闭弹窗，什么都不改
 * @param viewModel 取手机输入服务的把手
 */
@Composable
fun InPageSearchDialog(
    title: String,
    appliedKeyword: String,
    onApply: (String) -> Unit,
    onDismiss: () -> Unit,
    viewModel: RemoteInputViewModel = hiltViewModel(),
) {
    val service = viewModel.service
    var draft by rememberSaveable { mutableStateOf(appliedKeyword) }
    var showPhoneInput by rememberSaveable { mutableStateOf(false) }
    val firstKeyFocus = remember { FocusRequester() }

    // 弹窗开着时手机发来的词才有人接。服务本身等用户打开二维码时才启动
    DisposableEffect(service) {
        val owner = Any()
        service.retainFilter(owner)
        onDispose { service.releaseFilter(owner) }
    }
    LaunchedEffect(service) {
        service.filterKeywords.collect { onApply(it) }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BoxWithConstraints(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 48.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier =
                    Modifier
                        .width(360.dp)
                        .onGloballyPositioned(InitialFocusRequest(firstKeyFocus)),
                shape = MaterialTheme.shapes.large,
                colors =
                    SurfaceDefaults.colors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ),
            ) {
                Column(
                    modifier =
                        Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                    )

                    // 输入框只用来显示：不做成可聚焦的文本框，方向键按上去时不会弹出系统输入法
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            modifier = Modifier.weight(1f),
                            shape = MaterialTheme.shapes.large,
                            colors =
                                SurfaceDefaults.colors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                    contentColor = MaterialTheme.colorScheme.onSurface,
                                ),
                        ) {
                            Text(
                                text = draft.ifEmpty { "输入关键词，或用手机输入" },
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                                style = MaterialTheme.typography.bodyLarge,
                                // 没有内容时是占位文字，颜色淡一些；有内容时跟着 Surface 下传的内容色走
                                color =
                                    if (draft.isEmpty()) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        LocalContentColor.current
                                    },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        PhoneInputButton(onClick = { showPhoneInput = true })
                    }

                    SoftKeyboard(
                        firstButtonFocusRequester = firstKeyFocus,
                        onClick = { draft = draft + it },
                        onClear = { draft = "" },
                        onDelete = { draft = dropLastCodePoint(draft) },
                        onSearch = { onApply(draft.trim()) },
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    ) {
                        if (appliedKeyword.isNotEmpty()) {
                            InPageSearchDialogButton(
                                text = "清除搜索",
                                onClick = { onApply("") },
                            )
                        }
                        InPageSearchDialogButton(
                            text = "关闭",
                            onClick = onDismiss,
                        )
                    }
                }
            }
        }
    }

    if (showPhoneInput) {
        PhoneInputDialog(
            viewModel = viewModel,
            onDismiss = { showPhoneInput = false },
            description =
                "手机连上和电视同一个 Wi-Fi，扫码打开网页：在手机上输入关键词点「发送」，电视在当前页面里按它筛选。" +
                    "关掉电视上的搜索窗口后，这个二维码就不能用了。",
        )
    }
}

@Composable
private fun InPageSearchDialogButton(
    text: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.touchClickable(onClick = onClick),
        shape = ClickableSurfaceDefaults.shape(shape = RoundedCornerShape(8.dp)),
        colors =
            focusInvertedColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ),
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
        )
    }
}

/**
 * 去掉最后一个字符。
 *
 * 手机发来的词里可能有 emoji，一个字符占两个 char：只删一个会剩下半个代理项，发出去的是坏数据。
 *
 * @param text 原文
 * @return 少了最后一个字符的文本；[text] 为空时原样返回
 */
internal fun dropLastCodePoint(text: String): String {
    if (text.isEmpty()) return text
    val last = text.length - 1
    val surrogatePair = last > 0 && text[last].isLowSurrogate() && text[last - 1].isHighSurrogate()
    return text.substring(0, if (surrogatePair) last - 1 else last)
}
