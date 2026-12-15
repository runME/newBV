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

    // ===== 差量包附件 =====

    @Test
    fun `picks the bsdiff that starts from the installed version and targets the release`() {
        val release =
            release(
                "newBV_230_to_232.bsdiff",
                "newBV_231_to_232.bsdiff",
                "newBV_231_to_233.bsdiff",
                "newBV_232_1.2.2.r232.dd6a8f5e_release.apk",
            )

        assertThat(release.releaseDelta(231)?.name).isEqualTo("newBV_231_to_232.bsdiff")
        assertThat(release.releaseDelta(230)?.name).isEqualTo("newBV_230_to_232.bsdiff")
    }

    @Test
    fun `returns null when no delta matches the installed version`() {
        val release = release("newBV_231_to_232.bsdiff", "newBV_232_1.2.2.r232.dd6a8f5e_release.apk")

        assertThat(release.releaseDelta(229)).isNull()
    }

    @Test
    fun `a delta targeting another release is ignored`() {
        // 旧版本号对得上，新版本号不是这个 Release 的 APK：Release 一定是被改过或拼错了
        val release = release("newBV_231_to_233.bsdiff", "newBV_232_1.2.2.r232.dd6a8f5e_release.apk")

        assertThat(release.releaseDelta(231)).isNull()
    }

    @Test
    fun `delta assets are never mistaken for the release apk`() {
        val release = release("newBV_231_to_232.bsdiff")

        assertThat(release.releaseApk()).isNull()
        assertThat(release.releaseApkVersionCode()).isNull()
    }

    @Test
    fun `oddly named deltas are ignored`() {
        val release =
            release(
                "newBV_x_to_232.bsdiff",
                "newBV_231_to_232.bsdiff.zip",
                "newBV_231_to_232_release.bsdiff",
                "newBV_232_1.2.2.r232.dd6a8f5e_release.apk",
            )

        assertThat(release.releaseDelta(231)).isNull()
    }
}
