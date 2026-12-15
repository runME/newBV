package dev.frost819.newbv.app.ui.screen.settings

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ListItem
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.frost819.newbv.app.viewmodel.settings.LogViewerUiState
import dev.frost819.newbv.app.viewmodel.settings.LogViewerViewModel
import dev.frost819.newbv.core.focus.touchClickable
import io.github.g0dkar.qrcode.QRCode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * 日志查看页。
 *
 * 左右分栏布局：左侧为日志文件列表、「手动保存日志」与「导出诊断包」两项，右侧为二维码。
 *
 * 二维码内容根据焦点动态切换：
 * - 焦点在「手动保存日志」按钮上：二维码编码服务器首页 URL
 * - 焦点在「导出诊断包」上：二维码编码最近一次生成的诊断包的下载 URL（按确认键生成）
 * - 焦点在某个日志文件上：二维码编码该文件的下载 URL
 *
 * @param onBack 返回上一页。
 * @param viewModel 日志查看 ViewModel。
 */
@Composable
fun LogViewerScreen(
    onBack: () -> Unit,
    viewModel: LogViewerViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    var qrTarget by remember { mutableStateOf<QrTarget>(QrTarget.Home) }
    var qrImage by remember { mutableStateOf<ImageBitmap?>(null) }

    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    LaunchedEffect(qrTarget, uiState.serverAddress, uiState.diagnosticsBundle) {
        if (uiState.serverAddress.isEmpty()) {
            qrImage = null
            return@LaunchedEffect
        }
        val url =
            when (val target = qrTarget) {
                QrTarget.Home -> viewModel.getServerUrl()
                QrTarget.Diagnostics ->
                    uiState.diagnosticsBundle?.let { viewModel.getDiagnosticsUrl(it) }
                        ?: viewModel.getServerUrl()
                is QrTarget.LogFile -> viewModel.getFileUrl(target.file)
            }
        qrImage = generateQrCode(url)
    }

    Scaffold(
        topBar = {
            Box(
                modifier =
                    Modifier.padding(
                        start = 48.dp,
                        top = 24.dp,
                        bottom = 8.dp,
                        end = 48.dp,
                    ),
            ) {
                Text(
                    text = "日志管理",
                    fontSize = 24.sp,
                )
            }
        },
    ) { innerPadding ->
        Row(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
        ) {
            Box(
                modifier = Modifier.weight(1f),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 36.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    item {
                        ListItem(
                            modifier =
                                Modifier
                                    .focusRequester(focusRequester)
                                    .onFocusChanged {
                                        if (it.hasFocus) qrTarget = QrTarget.Home
                                    }.touchClickable(onClick = { viewModel.createManualLog() }),
                            selected = false,
                            onClick = { viewModel.createManualLog() },
                            headlineContent = {
                                Text(text = "手动保存日志")
                            },
                        )
                    }

                    item {
                        ListItem(
                            modifier =
                                Modifier
                                    .onFocusChanged {
                                        if (it.hasFocus) qrTarget = QrTarget.Diagnostics
                                    }.touchClickable(onClick = { viewModel.exportDiagnostics() }),
                            selected = false,
                            onClick = { viewModel.exportDiagnostics() },
                            headlineContent = {
                                Text(text = "导出诊断包")
                            },
                            supportingContent = {
                                Text(text = diagnosticsStatusText(uiState))
                            },
                        )
                    }

                    items(items = uiState.logFiles, key = { it.name }) { file ->
                        ListItem(
                            modifier =
                                Modifier.onFocusChanged {
                                    if (it.hasFocus) qrTarget = QrTarget.LogFile(file)
                                },
                            selected = false,
                            onClick = {},
                            headlineContent = {
                                Text(text = file.name)
                            },
                            supportingContent = {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(text = viewModel.getLogTypeDisplayName(file))
                                    Text(text = "${file.length() / 1024} KB")
                                }
                            },
                        )
                    }

                    if (uiState.logFiles.isEmpty()) {
                        item {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .height(200.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(text = "无日志")
                            }
                        }
                    }
                }
            }

            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        modifier = Modifier.padding(16.dp),
                        // 访问码随服务启动才生成：没就绪时别展示半句「输入访问码 」
                        text =
                            if (uiState.isServerReady) {
                                when (qrTarget) {
                                    QrTarget.Diagnostics ->
                                        uiState.diagnosticsBundle?.let { bundle ->
                                            "诊断包已生成（${bundle.length() / 1024} KB），扫码下载；按确认键重新生成\n浏览器打开 ${uiState.serverAddress} 也可在网页上导出"
                                        } ?: "按确认键生成诊断包（设备、编解码、网络、日志），生成后扫码下载"
                                    else ->
                                        "浏览器打开 ${uiState.serverAddress}，输入访问码 ${uiState.accessToken}\n或扫码直接进入日志管理"
                                }
                            } else {
                                "正在启动日志服务..."
                            },
                        fontSize = 20.sp,
                        textAlign = TextAlign.Center,
                    )
                    Box(
                        modifier =
                            Modifier
                                .size(240.dp)
                                .clip(MaterialTheme.shapes.large)
                                .background(Color.White),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (qrImage != null) {
                            Image(
                                modifier = Modifier.size(200.dp),
                                bitmap = qrImage!!,
                                contentDescription = null,
                            )
                        } else {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (qrTarget is QrTarget.Home) Text(text = "正在获取端口……")
                                CircularProgressIndicator()
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 右侧二维码当前编码的目标，随焦点切换。 */
private sealed interface QrTarget {
    /** 「手动保存日志」：服务器首页。 */
    data object Home : QrTarget

    /** 「导出诊断包」：最近一次生成的诊断包。 */
    data object Diagnostics : QrTarget

    /** 某个日志文件。 */
    data class LogFile(
        val file: File,
    ) : QrTarget
}

/** 「导出诊断包」一行的说明文字。 */
private fun diagnosticsStatusText(state: LogViewerUiState): String =
    when {
        state.diagnosticsExporting -> "正在生成（设备、编解码、网络、日志）…"
        state.diagnosticsError -> "生成失败，按确认键重试"
        state.diagnosticsBundle != null -> "已生成，按确认键重新生成；焦点在此项时右侧二维码可下载"
        else -> "设备信息、编解码、网络诊断与日志打成 zip，不含登录凭证"
    }

/**
 * 生成二维码图片。
 *
 * @param content 二维码内容 URL。
 * @return 生成的 [ImageBitmap]，失败返回 null。
 */
private fun generateQrCode(content: String): ImageBitmap? =
    runCatching {
        val output = ByteArrayOutputStream()
        QRCode(content).render().writeImage(output)
        val input = ByteArrayInputStream(output.toByteArray())
        BitmapFactory.decodeStream(input).asImageBitmap()
    }.getOrNull()
