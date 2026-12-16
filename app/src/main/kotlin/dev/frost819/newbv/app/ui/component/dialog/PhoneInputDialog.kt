package dev.frost819.newbv.app.ui.component.dialog

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import dev.frost819.newbv.app.viewmodel.common.RemoteInputViewModel
import dev.frost819.newbv.core.focus.focusInvertedColors
import dev.frost819.newbv.core.focus.touchClickable
import io.github.g0dkar.qrcode.QRCode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * 「手机输入」入口按钮。放在搜索框旁边，比一行文字的按钮省高度：软键盘是照着 1080p 竖着排满的，
 * 这一列多出任何一行都会把键盘最底下那排顶出屏幕。
 *
 * @param onClick 点击后的回调
 */
@Composable
fun PhoneInputButton(onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.touchClickable(onClick = onClick),
        shape = ClickableSurfaceDefaults.shape(shape = RoundedCornerShape(50)),
        colors =
            focusInvertedColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ),
    ) {
        Icon(
            imageVector = Icons.Rounded.Phone,
            contentDescription = "手机输入",
            modifier = Modifier.padding(12.dp).size(24.dp),
        )
    }
}

/**
 * 手机辅助输入的二维码弹窗。
 *
 * 打开就算用户要用它：从这里起启动局域网服务（[RemoteInputViewModel.service] 的 `activate`），
 * 弹窗开着期间服务保持运行。关掉弹窗之后服务还留不留，由调用方的页面用 `retain` / `release` 决定：
 * 搜索输入页和搜索结果页留着（人在结果页时手机能接着发），别的页面一关弹窗就停。
 *
 * 用 [Dialog] 而不是叠层，方向键不会漏到下面的页面（§11.2.1）；初始焦点在关闭按钮上，
 * 且只在首次布局后请求一次（§11.2.6）。电视上可用高度 720dp，照常排；手机横屏只有 411dp，
 * 会裁掉下半截，所以可用高度不足 460dp 时改用紧凑排法（二维码 130dp、内边距 16dp、说明只留一句）。
 *
 * @param viewModel 取服务的把手
 * @param onDismiss 关闭弹窗
 * @param description 说明文字；不传时按「电视直接开始搜索」来说。调用方对发来的词另有用处时（页内搜索）
 *   要说清楚电视拿它做什么，不然手机那头的人以为会跳到搜索结果页
 */
@Composable
fun PhoneInputDialog(
    viewModel: RemoteInputViewModel,
    onDismiss: () -> Unit,
    description: String? = null,
) {
    val service = viewModel.service
    val url by service.url.collectAsState()
    val closeButtonFocus = remember { FocusRequester() }

    DisposableEffect(service) {
        val owner = Any()
        service.retain(owner, search = false)
        service.activate()
        onDispose { service.release(owner) }
    }

    // 生成二维码要几毫秒到几十毫秒，地址变了才重做；服务还没起来时没有地址，先显示「正在启动」
    val qrImage by produceState<ImageBitmap?>(initialValue = null, url) {
        value = url?.let { generateQrCode(it) }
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
            // 电视高 720dp，什么都放得下；手机横屏只有 411dp 高，照电视的尺寸排会裁掉下半截——
            // 地址、说明和关闭按钮都看不见。可用高度不到 460dp 时缩小二维码和间距、说明只留一句；再矮就靠滚动
            val compact = maxHeight < 460.dp

            Surface(
                modifier =
                    Modifier
                        .width(440.dp)
                        .onGloballyPositioned(InitialFocusRequest(closeButtonFocus)),
                shape = MaterialTheme.shapes.large,
                colors =
                    SurfaceDefaults.colors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ),
            ) {
                // 放不下时整列可以滚：初始焦点在关闭按钮上，它不在屏内时会自己滚过去
                Column(
                    modifier =
                        Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(if (compact) 16.dp else 24.dp),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "手机辅助输入",
                        style =
                            if (compact) {
                                MaterialTheme.typography.titleMedium
                            } else {
                                MaterialTheme.typography.titleLarge
                            },
                    )

                    Box(
                        modifier = Modifier.size(if (compact) 130.dp else 200.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        val image = qrImage
                        if (image != null) {
                            Image(
                                bitmap = image,
                                contentDescription = "手机输入页的二维码",
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Text(
                                text = "正在启动……",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Text(
                        text = url ?: "正在获取地址……",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )

                    Text(
                        // 矮屏放不下完整说明，只留怎么用
                        text =
                            description ?: if (compact) {
                                "手机连上同一个 Wi-Fi 扫码打开网页，输入搜索词点「发送」；离开搜索页后二维码失效。"
                            } else {
                                "手机连上和电视同一个 Wi-Fi，扫码打开网页：在手机上输入搜索词点「发送」，电视直接开始搜索；" +
                                    "网页里还能管理屏蔽名单。离开搜索页后，这个二维码就不能用了。"
                            },
                        style = MaterialTheme.typography.bodyMedium,
                    )

                    Surface(
                        onClick = onDismiss,
                        modifier =
                            Modifier
                                .align(Alignment.End)
                                .focusRequester(closeButtonFocus)
                                .touchClickable(onClick = onDismiss),
                        shape = ClickableSurfaceDefaults.shape(shape = RoundedCornerShape(8.dp)),
                        colors =
                            focusInvertedColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.onSurface,
                            ),
                    ) {
                        Text(
                            text = "关闭",
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                        )
                    }
                }
            }
        }
    }
}

/** 生成二维码图片；内容太长或者编码失败时返回 null。 */
private fun generateQrCode(content: String): ImageBitmap? =
    runCatching {
        val output = ByteArrayOutputStream()
        QRCode(content).render().writeImage(output)
        val input = ByteArrayInputStream(output.toByteArray())
        BitmapFactory.decodeStream(input).asImageBitmap()
    }.getOrNull()
