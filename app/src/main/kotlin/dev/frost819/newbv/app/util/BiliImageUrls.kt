package dev.frost819.newbv.app.util

import kotlin.math.roundToInt

/**
 * B 站图片 CDN 的按需缩放地址。
 *
 * B 站图片 CDN 支持在地址后追加处理参数（2026-12 实测）：
 * - `@480w_270h_1c.webp`：缩放并居中裁剪到 480×270；
 * - `@480w_270h.webp`：等比缩放到 480×270 以内，不裁剪；
 * - `@480w.webp`：只限宽度，高度随原图比例；
 * - 目标尺寸超过原图时不放大。
 *
 * 接口返回的封面是原图：一张 1076×608 的封面 570KB，而首页卡片只有约 420×236 像素，
 * 同一张图按卡片尺寸请求 WebP 只有 15KB。所有封面、头像都应经这里换成按显示尺寸请求的地址。
 *
 * 只有 B 站图片 CDN（`hdslb.com` / `bilibili.com`）认识这些参数，其它来源的地址原样返回。
 * 尺寸按档位向上取整，同一类卡片在所有设备上拿到相同的地址，CDN 与本地磁盘缓存才容易命中。
 */
object BiliImageUrls {
    /** 宽度档位（像素）。卡片 480，大图 960，全屏 1920；超出最大档位时不加参数。 */
    private val WIDTH_BUCKETS = intArrayOf(160, 240, 320, 480, 640, 800, 960, 1280, 1920, 2560, 3840)

    /** 支持处理参数的图片 CDN 域名后缀。 */
    private val IMAGE_HOST_SUFFIXES = listOf("hdslb.com", "bilibili.com")

    /**
     * 按显示区域请求缩放后的图片。
     *
     * @param url 原始图片地址；可以是以 `//` 开头的协议相对地址，也可以是 http 地址
     * @param width 显示区域宽度（像素）
     * @param height 显示区域高度（像素）
     * @param crop 是否居中裁剪到显示区域的比例。界面用 `ContentScale.Crop` 显示时传 `true`：
     *   CDN 裁剪与界面裁剪的结果相同，还能省掉多下载的部分；等比显示（Fit / FillBounds）时传 `false`
     * @return 缩放后的地址；不是 B 站图片 CDN 的地址、已带处理参数或尺寸不合法时返回原地址
     *   （协议相对地址与 http 都补成 HTTPS）
     */
    fun resized(
        url: String,
        width: Int,
        height: Int,
        crop: Boolean,
    ): String {
        val base = normalize(url) ?: return url
        if (width <= 0 || height <= 0) return base
        val split = splitQuery(base)
        if (split.hasTransform) return base
        val bucket = WIDTH_BUCKETS.firstOrNull { it >= width } ?: return base
        // 高度按显示区域的比例跟着放大到档位，裁剪后的画面与界面裁剪一致
        val bucketHeight = (bucket * height.toDouble() / width).roundToInt().coerceAtLeast(1)
        return "${split.path}@${bucket}w_${bucketHeight}h${if (crop) "_1c" else ""}.webp${split.query}"
    }

    /**
     * 按宽度请求缩放后的图片，高度随原图比例。用于高度由图片自己决定的场合（如铺满宽度的头图）。
     *
     * @param url 原始图片地址；可以是以 `//` 开头的协议相对地址，也可以是 http 地址
     * @param width 显示宽度（像素）
     * @return 限宽后的地址；不是 B 站图片 CDN 的地址、已带处理参数或宽度不合法时返回原地址
     *   （协议相对地址与 http 都补成 HTTPS）
     */
    fun fitWidth(
        url: String,
        width: Int,
    ): String {
        val base = normalize(url) ?: return url
        if (width <= 0) return base
        val split = splitQuery(base)
        if (split.hasTransform) return base
        val bucket = WIDTH_BUCKETS.firstOrNull { it >= width } ?: return base
        return "${split.path}@${bucket}w.webp${split.query}"
    }

    /** 处理参数要插在查询参数之前。 */
    private data class UrlParts(
        val path: String,
        val query: String,
        val hasTransform: Boolean,
    )

    /**
     * 把地址拆成路径与查询参数，并判断路径上是否已带处理参数（`@`）。
     *
     * @param httpsUrl [normalize] 之后的地址
     */
    private fun splitQuery(httpsUrl: String): UrlParts {
        val queryStart = httpsUrl.indexOf('?')
        val path = if (queryStart == -1) httpsUrl else httpsUrl.substring(0, queryStart)
        val query = if (queryStart == -1) "" else httpsUrl.substring(queryStart)
        return UrlParts(path = path, query = query, hasTransform = path.contains('@'))
    }

    /**
     * 规范化 B 站图片 CDN 的地址：协议相对地址补全协议，http 升级为 https，取出主机名做域名判断。
     *
     * B 站图片 CDN 都支持 HTTPS，接口给的 `http://i0.hdslb.com/...` 一律升级：正式包只对 B 站域名
     * 放行明文，能走 HTTPS 的就不走明文；白名单只是给没经过这里的地址兜底。
     *
     * @param url 原始地址
     * @return HTTPS 绝对地址；不是 B 站图片 CDN 的地址时为 null
     */
    private fun normalize(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        val absolute = if (trimmed.startsWith("//")) "https:$trimmed" else trimmed
        val schemeEnd = absolute.indexOf("://")
        if (schemeEnd == -1) return null
        val scheme = absolute.substring(0, schemeEnd).lowercase()
        if (scheme != "http" && scheme != "https") return null
        val rest = absolute.substring(schemeEnd + 3)
        val authority = rest.substringBefore('/')
        val host = authority.substringBefore(':').lowercase()
        val isImageHost = IMAGE_HOST_SUFFIXES.any { host == it || host.endsWith(".$it") }
        if (!isImageHost) return null
        return "https://$rest"
    }
}
