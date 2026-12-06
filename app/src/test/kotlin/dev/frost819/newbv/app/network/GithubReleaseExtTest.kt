package dev.frost819.newbv.app.network

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.network.entity.GithubRelease
import org.junit.jupiter.api.Test

/**
 * [releaseApk] / [releaseApkVersionCode] 的单元测试。
 *
 * 验证从 Release 附件里挑出正式版 APK，并从文件名解析 versionCode。
 */
class GithubReleaseExtTest {
    private fun asset(name: String) =
        GithubRelease.Asset(
            browserDownloadUrl = "https://example.com/$name",
            contentType = "application/vnd.android.package-archive",
            downloadCount = 0,
            id = name.hashCode(),
            name = name,
            size = 0,
            state = "uploaded",
            url = "https://example.com/$name",
        )

    private fun release(vararg assetNames: String) =
        GithubRelease(
            assets = assetNames.map(::asset),
            assetsUrl = "",
            body = "",
            createdAt = "",
            draft = false,
            htmlUrl = "",
            id = 1,
            name = "newBV 1.2.2",
            prerelease = false,
            publishedAt = "",
            tagName = "v1.2.2",
            tarballUrl = "",
            targetCommitish = "",
            uploadUrl = "",
            url = "",
            zipballUrl = "",
        )

    @Test
    fun `picks the release apk among other assets`() {
        val release =
            release(
                "newBV_232_1.2.2.r232.dd6a8f5e_alpha.apk",
                "newBV_232_1.2.2.r232.dd6a8f5e_debug.apk",
                "sha256sums.txt",
                "newBV_232_1.2.2.r232.dd6a8f5e_release.apk",
            )

        assertThat(release.releaseApk()?.name).isEqualTo("newBV_232_1.2.2.r232.dd6a8f5e_release.apk")
    }

    @Test
    fun `returns null when there is no release apk`() {
        assertThat(release("newBV_232_1.2.2.r232.dd6a8f5e_alpha.apk").releaseApk()).isNull()
        assertThat(release().releaseApk()).isNull()
    }

    @Test
    fun `parses versionCode from the apk file name`() {
        assertThat(release("newBV_232_1.2.2.r232.dd6a8f5e_release.apk").releaseApkVersionCode())
            .isEqualTo(232)
    }

    @Test
    fun `versionCode is null when the file name is unexpected`() {
        assertThat(release("newBV_release.apk").releaseApkVersionCode()).isNull()
        assertThat(release("newBV_beta_release.apk").releaseApkVersionCode()).isNull()
    }
}
