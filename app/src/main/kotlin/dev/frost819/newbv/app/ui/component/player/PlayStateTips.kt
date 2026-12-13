package dev.frost819.newbv.app.ui.component.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import dev.frost819.newbv.app.ui.component.RetryButton
import dev.frost819.newbv.app.ui.component.dialog.InitialFocusRequest
import dev.frost819.newbv.core.theme.BVTheme

/**
 * 播放状态提示覆盖层。
 *
 * 根据播放状态显示不同的提示：
 * - **暂停**：右下角显示暂停图标（仅当非播放、非缓冲、非错误时）
 * - **缓冲中**：屏幕中央显示加载指示器 + "缓冲中..."
 * - **错误**：屏幕中央显示错误信息
 *
 * 三种状态互斥，优先级：error > buffering > paused。
 *
 * @param modifier 修饰符
 * @param isPlaying 是否正在播放
 * @param isBuffering 是否正在缓冲
 * @param errorMessage 错误信息；非 null 即错误态（优先于缓冲与暂停提示）
 * @param onRetry 错误态下「重试」按钮的回调；null 时不显示按钮。传入后错误一出现焦点就落在按钮上，
 *   遥控器直接按确认即可重试
 * @param bufferingText 缓冲提示的文案；null 用默认的「缓冲中...」，直播自动重连时换成「正在重连」
 */
@Composable
fun PlayStateTips(
    modifier: Modifier = Modifier,
    isPlaying: Boolean,
    isBuffering: Boolean,
    errorMessage: String? = null,
    onRetry: (() -> Unit)? = null,
    bufferingText: String? = null,
) {
    Box(modifier = modifier.fillMaxSize()) {
        if (!isPlaying && !isBuffering && errorMessage == null) {
            PauseIcon(
                modifier =
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(24.dp),
            )
        }
        if (isBuffering && errorMessage == null) {
            BufferingTip(
                modifier = Modifier.align(Alignment.Center),
                text = bufferingText ?: BUFFERING_TEXT,
            )
        }
        if (errorMessage != null) {
            PlayErrorTip(
                modifier = Modifier.align(Alignment.Center),
                errorMessage = errorMessage,
                onRetry = onRetry,
            )
        }
    }
}

/**
 * 暂停图标。
 *
 * 右下角显示的半透明暂停图标，提示用户当前处于暂停状态。
 */
@Composable
fun PauseIcon(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        colors =
            SurfaceDefaults.colors(
                containerColor = Color.Black.copy(0.5f),
            ),
        shape = MaterialTheme.shapes.medium,
    ) {
        Icon(
            modifier =
                Modifier
                    .padding(12.dp, 4.dp)
                    .size(50.dp),
            imageVector = Icons.Rounded.Pause,
            contentDescription = null,
            tint = Color.White,
        )
    }
}

/** 缓冲提示的默认文案。 */
private const val BUFFERING_TEXT = "缓冲中..."

/**
 * 缓冲提示。
 *
 * 屏幕中央显示的半透明加载框，包含圆形进度指示器和提示文本。
 *
 * @param modifier 修饰符
 * @param text 提示文本，默认"缓冲中..."
 */
@Composable
fun BufferingTip(
    modifier: Modifier = Modifier,
    text: String = BUFFERING_TEXT,
) {
    Surface(
        modifier = modifier,
        colors =
            SurfaceDefaults.colors(
                containerColor = Color.Black.copy(0.5f),
            ),
        shape = MaterialTheme.shapes.medium,
    ) {
        Row(
            modifier = Modifier.padding(16.dp, 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(
                modifier =
                    Modifier
                        .size(36.dp)
                        .padding(8.dp),
                color = Color.White,
                strokeWidth = 2.dp,
            )
            Text(
                text = text,
                fontSize = 24.sp,
            )
        }
    }
}

/**
 * 播放错误提示。
 *
 * 屏幕中央显示半透明错误框：标题 + 具体错误信息，以及可选的「重试」按钮。
 *
 * 播放出错的原因多数是暂时的（网络抖动、线路异常、风控），以前只能退出播放器再进一次。
 * 按钮出现时取得焦点：没有它，遥控器用户面对的只是一个没有出口的提示框。
 *
 * @param errorMessage 错误信息
 * @param onRetry 「重试」按钮的回调；null 时不显示按钮
 */
@Composable
fun PlayErrorTip(
    modifier: Modifier = Modifier,
    errorMessage: String,
    onRetry: (() -> Unit)? = null,
) {
    val retryFocusRequester = remember { FocusRequester() }
    // 只在按钮第一次完成布局时请求焦点：之后用户把焦点移到别处（如返回按钮）不会被抢回来
    val initialFocus = remember { InitialFocusRequest(retryFocusRequester) }
    Surface(
        modifier = modifier,
        colors =
            SurfaceDefaults.colors(
                containerColor = Color.Black.copy(0.5f),
            ),
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(
            modifier = Modifier.padding(16.dp, 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "播放错误",
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(text = "错误信息：$errorMessage")
            if (onRetry != null) {
                Spacer(modifier = Modifier.height(16.dp))
                RetryButton(
                    onClick = onRetry,
                    modifier = Modifier.onGloballyPositioned(initialFocus),
                    focusRequester = retryFocusRequester,
                )
            }
        }
    }
}

// region Previews

@Preview(showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun PlayStateTipsPausedPreview() {
    BVTheme {
        PlayStateTips(
            isPlaying = false,
            isBuffering = false,
        )
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun PlayStateTipsBufferingPreview() {
    BVTheme {
        PlayStateTips(
            isPlaying = false,
            isBuffering = true,
        )
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun PlayStateTipsErrorPreview() {
    BVTheme {
        PlayStateTips(
            isPlaying = false,
            isBuffering = false,
            errorMessage = "网络连接失败 (404)",
            onRetry = {},
        )
    }
}

// endregion
