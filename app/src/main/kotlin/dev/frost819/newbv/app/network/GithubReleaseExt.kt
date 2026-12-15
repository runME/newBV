package dev.frost819.newbv.app.network

import android.content.Context
import dev.frost819.newbv.app.network.entity.GithubRelease
import java.io.File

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

/** 差量包文件名：`newBV_<旧 versionCode>_to_<新 versionCode>.bsdiff`，由 release.yml 用 bsdiff 生成。 */
private val DELTA_ASSET_NAME = Regex("""^newBV_(\d+)_to_(\d+)\.bsdiff$""")

/**
 * 从当前安装的版本升级到这个 Release 可以用的 bsdiff 差量包。
 *
 * 只认文件名里两个 versionCode 都对得上的那一个：旧 versionCode 等于 [installedVersionCode]，
 * 新 versionCode 等于 [releaseApkVersionCode]（差量包必须和正式 APK 是同一次构建产出的）。
 * 名字里不带 "release"，所以 [releaseApk] 不会把它当成 APK。
 *
 * @param installedVersionCode 当前安装版本的 versionCode
 * @return 匹配的差量包附件；Release 没有为这个旧版本提供差量时为 null
 */
internal fun GithubRelease.releaseDelta(installedVersionCode: Int): GithubRelease.Asset? {
    val targetVersionCode = releaseApkVersionCode() ?: return null
    return assets.firstOrNull { asset ->
        val match = DELTA_ASSET_NAME.matchEntire(asset.name) ?: return@firstOrNull false
        match.groupValues[1].toInt() == installedVersionCode && match.groupValues[2].toInt() == targetVersionCode
    }
}

/**
 * 当前安装的 APK 文件（`applicationInfo.sourceDir`），差量更新要用它当旧包。
 *
 * @return 文件存在且可读时返回；拿不到（理论上不会）为 null，调用方直接走整包
 */
internal fun Context.installedApkFile(): File? =
    runCatching {
        val sourceDir = packageManager.getPackageInfo(packageName, 0).applicationInfo?.sourceDir
        sourceDir?.let(::File)?.takeIf { it.isFile && it.canRead() }
    }.getOrNull()
