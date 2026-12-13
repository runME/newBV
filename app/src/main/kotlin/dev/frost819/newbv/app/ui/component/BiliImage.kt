package dev.frost819.newbv.app.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.frost819.newbv.app.util.BiliImageUrls

/**
 * B 站图片：按显示区域的像素尺寸向 CDN 请求缩放后的图片。
 *
 * 接口返回的封面是原图，直接交给 [AsyncImage] 会把整张原图下载下来再缩小。这里按显示区域
 * 换成 CDN 缩放后的地址（规则见 [BiliImageUrls]）：首页卡片大小的封面从几百 KB 降到十几 KB。
 *
 * 显示区域的尺寸先取 [minWidth] / [minHeight]，布局完成后以实测尺寸为准；实测比请求时大
 * （首次布局、用户调过界面缩放）就换成更大的图。尺寸未知时不发请求，避免先下一张原图。
 *
 * 只用于 B 站图片 CDN 上的图片，其它地址原样加载。
 *
 * @param url 图片地址
 * @param contentDescription 无障碍描述
 * @param modifier 作用于图片的修饰符，尺寸约束写在这里（如 `fillMaxSize()`）
 * @param minWidth 已知的显示宽度下限，固定尺寸的元素直接给出，首帧就能发出请求
 * @param minHeight 已知的显示高度下限
 * @param contentScale 缩放方式，语义与 [AsyncImage] 相同
 * @param alignment 对齐方式，语义与 [AsyncImage] 相同
 * @param crop 是否让 CDN 居中裁剪到显示区域的比例，默认在 `ContentScale.Crop` 时裁剪。
 *   界面本身就要裁剪时交给 CDN 做，画面相同而传输更少；等比显示时不裁剪
 * @param intrinsicHeight 高度由图片自己决定（如铺满宽度的头图），此时只按宽度缩放
 */
@Composable
fun BiliImage(
    url: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    minWidth: Dp = 0.dp,
    minHeight: Dp = 0.dp,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment = Alignment.Center,
    crop: Boolean = contentScale == ContentScale.Crop,
    intrinsicHeight: Boolean = false,
) {
    val density = LocalDensity.current
    var measured by remember(url) { mutableStateOf(IntSize.Zero) }
    val minWidthPx = with(density) { minWidth.roundToPx() }
    val minHeightPx = with(density) { minHeight.roundToPx() }
    val widthPx = maxOf(minWidthPx, measured.width)
    val heightPx = maxOf(minHeightPx, measured.height)
    val model =
        remember(url, widthPx, heightPx, crop, intrinsicHeight) {
            when {
                widthPx <= 0 -> null
                intrinsicHeight -> BiliImageUrls.fitWidth(url, widthPx)
                heightPx <= 0 -> null
                else -> BiliImageUrls.resized(url, widthPx, heightPx, crop)
            }
        }
    AsyncImage(
        model = model,
        contentDescription = contentDescription,
        modifier =
            modifier.onSizeChanged { size ->
                // 高度随图片自己决定时，实测高度取决于下回来的图，只看宽度
                val tooSmall =
                    size.width > widthPx || (!intrinsicHeight && size.height > heightPx)
                if (tooSmall) measured = size
            },
        contentScale = contentScale,
        alignment = alignment,
    )
}
