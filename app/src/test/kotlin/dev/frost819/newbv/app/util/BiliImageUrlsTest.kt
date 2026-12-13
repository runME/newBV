package dev.frost819.newbv.app.util

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/**
 * [BiliImageUrls] 的单元测试。
 *
 * 缩放参数的语义来自对 B 站图片 CDN 的实测（2026-12），这里验证地址的拼法与各种不该加参数的场合。
 */
class BiliImageUrlsTest {
    /** 接口给的是 http；经 [BiliImageUrls] 之后一律是 https */
    private val cover = "https://i1.hdslb.com/bfs/archive/abc.jpg"

    @Test
    fun `resized requests a webp cropped to the display ratio`() {
        assertThat(BiliImageUrls.resized(cover, width = 420, height = 236, crop = true))
            .isEqualTo("$cover@480w_270h_1c.webp")
    }

    @Test
    fun `resized without crop keeps the aspect ratio`() {
        assertThat(BiliImageUrls.resized(cover, width = 420, height = 236, crop = false))
            .isEqualTo("$cover@480w_270h.webp")
    }

    @Test
    fun `resized rounds width up to a bucket and scales height along`() {
        // 210 像素宽的竖版海报位：取 240 档，高度按 4:3 跟着放大
        assertThat(BiliImageUrls.resized(cover, width = 210, height = 280, crop = true))
            .isEqualTo("$cover@240w_320h_1c.webp")
        // 刚好落在档位上就不再往上取
        assertThat(BiliImageUrls.resized(cover, width = 480, height = 480, crop = true))
            .isEqualTo("$cover@480w_480h_1c.webp")
        assertThat(BiliImageUrls.resized(cover, width = 481, height = 270, crop = true))
            .isEqualTo("$cover@640w_359h_1c.webp")
    }

    @Test
    fun `resized leaves oversized targets alone`() {
        // 超出最大档位（比 4K 还宽的显示区域）：CDN 本来也不会放大，不加参数
        assertThat(BiliImageUrls.resized(cover, width = 5000, height = 3000, crop = true)).isEqualTo(cover)
    }

    @Test
    fun `fitWidth only limits the width`() {
        assertThat(BiliImageUrls.fitWidth(cover, width = 1920)).isEqualTo("$cover@1920w.webp")
        assertThat(BiliImageUrls.fitWidth(cover, width = 1921)).isEqualTo("$cover@2560w.webp")
        assertThat(BiliImageUrls.fitWidth(cover, width = 9000)).isEqualTo(cover)
        assertThat(BiliImageUrls.fitWidth(cover, width = 0)).isEqualTo(cover)
    }

    @Test
    fun `resized completes protocol-relative urls with https`() {
        assertThat(BiliImageUrls.resized("//i0.hdslb.com/bfs/face/abc.jpg", 96, 96, crop = true))
            .isEqualTo("https://i0.hdslb.com/bfs/face/abc.jpg@160w_160h_1c.webp")
    }

    @Test
    fun `resized upgrades http image cdn urls to https`() {
        // 正式包只对 B 站域名放行明文；图片 CDN 都支持 HTTPS，这里统一升级，不依赖白名单
        assertThat(BiliImageUrls.resized("http://i0.hdslb.com/bfs/archive/abc.jpg", 5000, 3000, crop = true))
            .isEqualTo("https://i0.hdslb.com/bfs/archive/abc.jpg")
        assertThat(BiliImageUrls.fitWidth("http://archive.bilibili.com/bfs/archive/abc.png", 0))
            .isEqualTo("https://archive.bilibili.com/bfs/archive/abc.png")
    }

    @Test
    fun `resized inserts the transform before the query`() {
        val withQuery = "https://archive.bilibili.com/bfs/archive/abc.png?v=1"
        assertThat(BiliImageUrls.resized(withQuery, 420, 236, crop = true))
            .isEqualTo("https://archive.bilibili.com/bfs/archive/abc.png@480w_270h_1c.webp?v=1")
        assertThat(BiliImageUrls.fitWidth(withQuery, 420))
            .isEqualTo("https://archive.bilibili.com/bfs/archive/abc.png@480w.webp?v=1")
    }

    @Test
    fun `resized accepts image cdn hosts only by suffix`() {
        assertThat(BiliImageUrls.resized("http://i2.hdslb.com/a.jpg", 420, 236, crop = true))
            .isEqualTo("https://i2.hdslb.com/a.jpg@480w_270h_1c.webp")
        assertThat(BiliImageUrls.resized("http://hdslb.com/a.jpg", 420, 236, crop = true))
            .isEqualTo("https://hdslb.com/a.jpg@480w_270h_1c.webp")
        // 相似的域名不算：不能把缩放参数加到别的站上
        assertThat(BiliImageUrls.resized("http://notbilivideo.com/a.jpg", 420, 236, crop = true))
            .isEqualTo("http://notbilivideo.com/a.jpg")
        assertThat(BiliImageUrls.resized("http://hdslb.com.evil.io/a.jpg", 420, 236, crop = true))
            .isEqualTo("http://hdslb.com.evil.io/a.jpg")
        // 后缀前面必须是一个完整的域名段：只是以这几个字结尾的域名不算
        assertThat(BiliImageUrls.resized("http://nothdslb.com/a.jpg", 420, 236, crop = true))
            .isEqualTo("http://nothdslb.com/a.jpg")
        assertThat(BiliImageUrls.resized("http://archive.notbilibili.com/a.jpg", 420, 236, crop = true))
            .isEqualTo("http://archive.notbilibili.com/a.jpg")
        // 主机名不分大小写
        assertThat(BiliImageUrls.resized("http://I2.HDSLB.COM/a.jpg", 420, 236, crop = true))
            .isEqualTo("https://I2.HDSLB.COM/a.jpg@480w_270h_1c.webp")
    }

    @Test
    fun `resized returns non-cdn urls untouched`() {
        assertThat(BiliImageUrls.resized("https://example.com/a.jpg", 420, 236, crop = true))
            .isEqualTo("https://example.com/a.jpg")
        assertThat(BiliImageUrls.resized("", 420, 236, crop = true)).isEmpty()
        assertThat(BiliImageUrls.resized("   ", 420, 236, crop = true)).isEqualTo("   ")
        assertThat(BiliImageUrls.resized("android.resource://dev.frost819.newbv/2131230800", 420, 236, crop = true))
            .isEqualTo("android.resource://dev.frost819.newbv/2131230800")
        assertThat(BiliImageUrls.resized("a.jpg", 420, 236, crop = true)).isEqualTo("a.jpg")
    }

    @Test
    fun `resized does not stack a second transform`() {
        // 已经带处理参数的地址（接口有时直接给出）不再追加
        val processed = "$cover@320w_180h_1c.webp"
        assertThat(BiliImageUrls.resized(processed, 420, 236, crop = true)).isEqualTo(processed)
        assertThat(BiliImageUrls.fitWidth(processed, 420)).isEqualTo(processed)
        // 查询参数里的 @ 不算处理参数
        assertThat(BiliImageUrls.resized("$cover?x=a@b", 420, 236, crop = true))
            .isEqualTo("$cover@480w_270h_1c.webp?x=a@b")
    }

    @Test
    fun `resized ignores non-positive sizes`() {
        assertThat(BiliImageUrls.resized(cover, width = 0, height = 236, crop = true)).isEqualTo(cover)
        assertThat(BiliImageUrls.resized(cover, width = 420, height = -1, crop = true)).isEqualTo(cover)
    }
}
