package dev.frost819.newbv.app.network

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.network.entity.GithubRelease
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.security.MessageDigest

/**
 * [buildDownloadUrls] / [downloadSourceLabel] / [isApkLike] 的单元测试。
 *
 * 覆盖更新包多源回退的地址拼接顺序，镜像站返回错误页时对内容的拦截，
 * 以及下载完成后按 GitHub API 给的长度与 SHA-256 做的完整性校验。
 */
class GithubApiDownloadSourceTest {
    private val assetUrl =
        "https://github.com/Frost819/newBV/releases/download/v1.2.2/newBV_232_release.apk"

    @Test
    fun `buildDownloadUrls keeps mirror order and appends direct url last`() {
        val urls = buildDownloadUrls(assetUrl)

        assertThat(urls).hasSize(DOWNLOAD_SOURCES.size)
        assertThat(urls.first()).isEqualTo(DOWNLOAD_SOURCES.first() + assetUrl)
        assertThat(urls.last()).isEqualTo(assetUrl)
        assertThat(urls.all { it.startsWith("https://") }).isTrue()
    }

    @Test
    fun `downloadSourceLabel uses mirror host and direct label`() {
        assertThat(downloadSourceLabel("https://gh-proxy.com/$assetUrl")).isEqualTo("gh-proxy.com")
        assertThat(downloadSourceLabel(assetUrl)).isEqualTo("GitHub 直连")
    }

    @Test
    fun `isApkLike accepts zip header`(
        @TempDir dir: Path,
    ) {
        val apk = dir.resolve("update.apk").toFile()
        apk.writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00))

        assertThat(apk.isApkLike()).isTrue()
    }

    @Test
    fun `isApkLike rejects html error page`(
        @TempDir dir: Path,
    ) {
        val html = dir.resolve("error.html").toFile()
        html.writeText("<!DOCTYPE html><html><body>mirror blocked</body></html>")

        assertThat(html.isApkLike()).isFalse()
    }

    @Test
    fun `isApkLike rejects truncated file`(
        @TempDir dir: Path,
    ) {
        val truncated = dir.resolve("truncated.apk").toFile()
        truncated.writeBytes(byteArrayOf(0x50, 0x4B))

        assertThat(truncated.isApkLike()).isFalse()
    }

    // ── 更新包完整性校验：长度与 SHA-256 只信 GitHub API 给的，不信镜像站 ──

    @Test
    fun `parseSha256Digest accepts a sha256 digest and lowercases the hex`() {
        assertThat(parseSha256Digest("sha256:80703E2C902CCB886A3F972259D538F92B8C239EEC94CB152789912D17573054"))
            .isEqualTo("80703e2c902ccb886a3f972259d538f92b8c239eec94cb152789912d17573054")
    }

    @Test
    fun `parseSha256Digest rejects missing, foreign or malformed digests`() {
        // 2025-06 之前上传的附件没有 digest 字段
        assertThat(parseSha256Digest(null)).isNull()
        assertThat(parseSha256Digest("sha512:abc")).isNull()
        assertThat(parseSha256Digest("sha256:not-hex")).isNull()
        assertThat(parseSha256Digest("sha256:" + "a".repeat(63))).isNull()
    }

    @Test
    fun `apkIntegrity takes size and digest from the release asset`() {
        val asset =
            GithubRelease.Asset(
                browserDownloadUrl = "https://example.com/a.apk",
                contentType = "application/vnd.android.package-archive",
                downloadCount = 1,
                digest = "sha256:" + "b".repeat(64),
                id = 1,
                name = "a.apk",
                size = 7525428,
                state = "uploaded",
                url = "https://example.com/a.apk",
            )

        assertThat(asset.apkIntegrity()).isEqualTo(ApkIntegrity(7525428L, "b".repeat(64)))
    }

    @Test
    fun `verifyApkIntegrity passes when size and sha256 match the release asset`(
        @TempDir dir: Path,
    ) {
        val bytes = APK_BYTES + ByteArray(1000) { 7 }
        val apk = dir.resolve("update.apk").toFile()
        apk.writeBytes(bytes)

        assertThat(apk.verifyApkIntegrity(ApkIntegrity(bytes.size.toLong(), sha256Hex(bytes)))).isNull()
    }

    @Test
    fun `verifyApkIntegrity reports a size mismatch`(
        @TempDir dir: Path,
    ) {
        // 镜像站截断了文件：Content-Length 由镜像说了算，所以长度只认 API 的 size
        val apk = dir.resolve("update.apk").toFile()
        apk.writeBytes(APK_BYTES + ByteArray(1000) { 7 })

        val reason = apk.verifyApkIntegrity(ApkIntegrity(expectedSize = 7525428L, expectedSha256 = null))

        assertThat(reason).contains("长度不符")
        assertThat(reason).contains("1004")
        assertThat(reason).contains("7525428")
    }

    @Test
    fun `verifyApkIntegrity reports a digest mismatch for a same-size replacement`(
        @TempDir dir: Path,
    ) {
        // 镜像站把包换成了同样大小的另一个 APK：长度看不出来，只有摘要能拦住
        val original = APK_BYTES + ByteArray(1000) { 7 }
        val replaced = APK_BYTES + ByteArray(1000) { 8 }
        val apk = dir.resolve("update.apk").toFile()
        apk.writeBytes(replaced)

        val reason = apk.verifyApkIntegrity(ApkIntegrity(original.size.toLong(), sha256Hex(original)))

        assertThat(reason).contains("SHA-256 不符")
        assertThat(reason).contains(sha256Hex(replaced))
    }

    @Test
    fun `verifyApkIntegrity only checks the size when the asset has no digest`(
        @TempDir dir: Path,
    ) {
        val apk = dir.resolve("update.apk").toFile()
        apk.writeBytes(APK_BYTES + ByteArray(1000) { 7 })

        assertThat(apk.verifyApkIntegrity(ApkIntegrity(expectedSize = 1004L, expectedSha256 = null))).isNull()
    }

    @Test
    fun `verifyApkIntegrity rejects non-apk content before hashing`(
        @TempDir dir: Path,
    ) {
        val html = dir.resolve("error.html").toFile()
        val bytes = "<html>mirror blocked</html>".toByteArray()
        html.writeBytes(bytes)

        assertThat(html.verifyApkIntegrity(ApkIntegrity(bytes.size.toLong(), sha256Hex(bytes)))).isEqualTo("内容不是 APK")
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private companion object {
        /** APK（ZIP）魔数。 */
        private val APK_BYTES = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
    }
}
