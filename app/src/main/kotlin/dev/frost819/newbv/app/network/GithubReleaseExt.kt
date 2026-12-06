package dev.frost819.newbv.app.network

import dev.frost819.newbv.app.network.entity.GithubRelease

/**
 * Release 中用于安装更新的正式版 APK 附件。
 *
 * 文件名形如 `newBV_232_1.2.2.r232.dd6a8f5e_release.apk`（见 app/build.gradle.kts 的输出文件名约定）。
 * 版本检查与下载都取这一个附件，避免两处条件不一致时「检查的是 A、下载的是 B」。
 *
 * @return 没有正式版 APK 时为 null
 */
internal fun GithubRelease.releaseApk(): GithubRelease.Asset? =
    assets.firstOrNull { it.name.startsWith("newBV") && it.name.contains("release") }

/**
 * Release 对应的 versionCode（取自 [releaseApk] 文件名的第二段，如 `newBV_232_…` → 232）。
 *
 * @return 没有正式版 APK，或文件名不符合约定时为 null
 */
internal fun GithubRelease.releaseApkVersionCode(): Int? =
    releaseApk()
        ?.name
        ?.split("_")
        ?.getOrNull(1)
        ?.toIntOrNull()
