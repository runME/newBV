package dev.frost819.newbv.app.network

import dev.frost819.newbv.BuildConfig
import dev.frost819.newbv.app.network.entity.GithubRelease
import dev.frost819.newbv.biliapi.http.util.useSharedBiliClient
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.core.util.onFailureExceptCancellation
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.BrowserUserAgent
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.compression.ContentEncoding
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.onDownload
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.url
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.URLProtocol
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.jvm.javaio.copyTo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.security.MessageDigest

/**
 * 更新包下载源前缀，按顺序尝试；空字符串表示 GitHub 直连（放最后，仅海外网络/代理下可用）。
 *
 * 镜像站可用性经常变动：实测 `ghfast.top` 曾长时间无响应（连接后不返回数据），
 * 单源失败会让所有国内用户卡在 0B 后下载失败，因此保留多个源顺序回退。
 */
internal val DOWNLOAD_SOURCES =
    listOf(
        "https://gh-proxy.com/",
        "https://ghproxy.net/",
        "https://ghfast.top/",
        "",
    )

/** 构造候选下载地址：镜像前缀依次拼接，最后追加 GitHub 直连地址。 */
internal fun buildDownloadUrls(downloadUrl: String): List<String> =
    DOWNLOAD_SOURCES.map { source -> if (source.isEmpty()) downloadUrl else source + downloadUrl }

/** 下载源标识（仅用于日志）：镜像取域名，直连显示「GitHub 直连」。 */
internal fun downloadSourceLabel(url: String): String {
    val host = url.substringAfter("://").substringBefore('/')
    return if (host == "github.com") "GitHub 直连" else host
}

/** 粗略校验文件是 APK：APK 是 ZIP，必然以 `PK\x03\x04` 开头，用于过滤镜像站的错误页。 */
internal fun File.isApkLike(): Boolean =
    runCatching {
        inputStream().use { input ->
            val header = ByteArray(4)
            input.read(header) == 4 &&
                header[0] == 0x50.toByte() &&
                header[1] == 0x4B.toByte() &&
                header[2] == 0x03.toByte() &&
                header[3] == 0x04.toByte()
        }
    }.getOrDefault(false)

/**
 * Release 附件的可信校验信息。
 *
 * 下载走的是第三方镜像站，镜像能返回任意内容（错误页、被替换的 APK）；
 * 而长度与摘要来自 GitHub API 本身（直连 `api.github.com`），镜像改不了它们。
 *
 * @property expectedSize 附件字节数，取自 API 的 `size`；0 表示未知。
 * @property expectedSha256 附件的 SHA-256（小写十六进制）；附件没有 `digest` 字段时为 null。
 */
internal data class ApkIntegrity(
    val expectedSize: Long,
    val expectedSha256: String?,
)

/**
 * 从 GitHub 的 `digest` 字段取 SHA-256 十六进制值。
 *
 * @return 形如 `sha256:<64 位十六进制>` 时返回小写十六进制；缺失、算法不是 sha256 或格式不对时为 null
 */
internal fun parseSha256Digest(digest: String?): String? {
    val algorithm = digest?.substringBefore(':', "") ?: return null
    if (!algorithm.equals("sha256", ignoreCase = true)) return null
    val hex = digest.substringAfter(':', "")
    val isSha256Hex = hex.length == 64 && hex.all { it in SHA256_HEX_DIGITS }
    return if (isSha256Hex) hex.lowercase() else null
}

private const val SHA256_HEX_DIGITS = "0123456789abcdefABCDEF"

/** 取附件的可信校验信息，见 [ApkIntegrity]。 */
internal fun GithubRelease.Asset.apkIntegrity(): ApkIntegrity =
    ApkIntegrity(
        expectedSize = size.toLong(),
        expectedSha256 = parseSha256Digest(digest),
    )

/**
 * 校验已下载的更新包与 Release 附件信息是否一致。
 *
 * @param integrity 取自 GitHub API 的长度与摘要
 * @return 不一致的原因；通过时为 null
 */
internal fun File.verifyApkIntegrity(integrity: ApkIntegrity): String? =
    verifyIntegrity(this, integrity, requireApkLike = true)

/**
 * 校验已下载文件与 GitHub API 给的长度 / 摘要是否一致；[requireApkLike] 时还要求内容是 APK。
 *
 * @param integrity 取自 GitHub API 的长度与摘要
 * @return 不一致的原因；通过时为 null
 */
internal fun verifyIntegrity(
    file: File,
    integrity: ApkIntegrity,
    requireApkLike: Boolean,
): String? {
    if (requireApkLike && !file.isApkLike()) return "内容不是 APK"
    if (integrity.expectedSize > 0 && file.length() != integrity.expectedSize) {
        return "长度不符：实际 ${file.length()} 字节，应为 ${integrity.expectedSize} 字节"
    }
    val expected = integrity.expectedSha256 ?: return null
    val actual = file.sha256Hex()
    return if (actual == expected) null else "SHA-256 不符：实际 $actual"
}

private fun File.sha256Hex(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { byte ->
        HEX_DIGITS[(byte.toInt() shr 4) and 0xF].toString() + HEX_DIGITS[byte.toInt() and 0xF]
    }
}

private const val HEX_DIGITS = "0123456789abcdef"

/**
 * GitHub Releases API 封装。
 *
 * 用于检查更新和下载 APK。仓库地址：`Frost819/newBV`。
 *
 * 直连 GitHub 在国内基本不可用，下载按 [DOWNLOAD_SOURCES] 顺序回退到多个镜像，
 * 全部失败后才尝试直连（issue #342：单一镜像失效会导致所有用户卡在 0B）。
 */
object GithubApi {
    private const val OWNER = "Frost819"
    private const val REPO = "newBV"

    /** 单次下载尝试的连接超时：镜像站不可用时尽快切下一个源。 */
    private const val CONNECT_TIMEOUT_MS = 10_000L

    /** 单次读超时：镜像站「连上但不给数据」时（卡 0B）能主动放弃。 */
    private const val SOCKET_TIMEOUT_MS = 20_000L

    /** 单个源的下载总时长上限，避免极慢节点一直占着不放。 */
    private const val REQUEST_TIMEOUT_MS = 10 * 60 * 1000L

    private val logger = Loggers.get("GithubApi")

    private val json =
        Json {
            coerceInputValues = true
            ignoreUnknownKeys = true
            prettyPrint = true
        }

    private val client: HttpClient =
        HttpClient(OkHttp) {
            engine {
                useSharedBiliClient()
            }
            BrowserUserAgent()
            // 没有安装 HttpTimeout 时，downloadFrom 里的 per-request timeout 不会生效
            install(HttpTimeout) {
                connectTimeoutMillis = CONNECT_TIMEOUT_MS
                socketTimeoutMillis = SOCKET_TIMEOUT_MS
                requestTimeoutMillis = REQUEST_TIMEOUT_MS
            }
            install(ContentNegotiation) {
                json(json)
            }
            install(ContentEncoding) {
                deflate(1.0f)
                gzip(0.9f)
            }
            defaultRequest {
                url {
                    protocol = URLProtocol.HTTPS
                    host = "api.github.com"
                }
            }
        }

    /** 获取最新 Release（非预发布）。 */
    suspend fun getLatestBuild(): GithubRelease {
        val response = client.get("repos/$OWNER/$REPO/releases/latest").bodyAsText()
        checkErrorMessage(response)
        return json.decodeFromString(response)
    }

    /** 获取所有 Releases。 */
    suspend fun getReleases(
        pageSize: Int = 30,
        page: Int = 1,
    ): List<GithubRelease> {
        val response =
            client
                .get("repos/$OWNER/$REPO/releases") {
                    parameter("per_page", pageSize)
                    parameter("page", page)
                }.bodyAsText()
        checkErrorMessage(response)
        return json.decodeFromString(response)
    }

    /**
     * 下载 Release 中的 APK 附件。
     *
     * 按 [buildDownloadUrls] 的顺序依次尝试镜像，单个源失败（超时、HTTP 错误、
     * 内容不是 APK、下载不完整、与 GitHub API 给的长度或 SHA-256 不符）时自动切换下一个源。
     * 换源对用户不可见：界面上只有连续进度，切换过程只写入日志，便于事后排查镜像可用性。
     *
     * @param release Release 信息。
     * @param file 目标文件路径。
     * @param onProgress 下载进度回调（已下载字节, 总字节)。
     * @param installedApk 当前安装的 APK（`applicationInfo.sourceDir`）：给得到且 Release 里有对应 `.bsdiff` 时
     * 先走差量下载（见 [downloadUpdateByDelta]），差量路径上任何一步失败都回退到整包
     * @throws IllegalStateException 所有下载源都失败，或没有可用的 APK 附件
     */
    suspend fun downloadUpdate(
        release: GithubRelease,
        file: File,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> },
        installedApk: File? = null,
    ) {
        // 与版本检查取同一个附件，保证下载的就是检查时比较过的那个包
        val asset =
            release.releaseApk()
                ?: throw IllegalStateException("Didn't find download url")
        val integrity = asset.apkIntegrity()

        if (installedApk != null) {
            val byDelta =
                runCatching {
                    downloadUpdateByDelta(release, installedApk, file, integrity, onProgress)
                }.onFailureExceptCancellation { error ->
                    logger.warn(error) { "差量更新失败，回退整包下载" }
                }.isSuccess
            if (byDelta) return
        }

        downloadAssetWithFallback(asset, file, integrity, requireApkLike = true, onProgress = onProgress)
    }

    /**
     * 差量更新：下载 Release 里对应的 `.bsdiff`，套在当前安装的 APK 上得到新 APK。
     *
     * 成功的条件很严：差量包按 GitHub 给的长度 / SHA-256 校验通过；套出来的新 APK 再按正式 APK 附件的
     * 长度 / SHA-256 校验（见 [verifyApkIntegrity]）。任何一步不满足都抛异常，由 [downloadUpdate] 回退整包。
     * 旧 APK 读的是 `applicationInfo.sourceDir`，系统保证应用对自身 APK 可读，不需要额外权限。
     *
     * @param installedApk 当前安装的 APK
     * @param file 目标文件，合成的新包写在这里
     * @param integrity 正式 APK 附件的长度与摘要
     * @param onProgress 差量包的下载进度
     * @throws IllegalStateException Release 没有给当前版本提供差量包
     */
    private suspend fun downloadUpdateByDelta(
        release: GithubRelease,
        installedApk: File,
        file: File,
        integrity: ApkIntegrity,
        onProgress: (downloaded: Long, total: Long) -> Unit,
    ) {
        val installedVersionCode = BuildConfig.VERSION_CODE
        val delta =
            release.releaseDelta(installedVersionCode)
                ?: throw IllegalStateException("Release 没有从 $installedVersionCode 出发的差量包")
        check(installedApk.isFile && installedApk.canRead()) { "当前安装的 APK 不可读：$installedApk" }

        val deltaFile = File(file.parentFile, file.name + ".bsdiff")
        try {
            downloadAssetWithFallback(
                delta,
                deltaFile,
                delta.apkIntegrity(),
                requireApkLike = false,
                onProgress = onProgress,
            )
            // 合成是 CPU 活：8 MB 的包逐字节加法，放到 Default 线程
            val patched =
                withContext(Dispatchers.Default) {
                    Bspatch.apply(installedApk.readBytes(), deltaFile.readBytes())
                }
            file.writeBytes(patched)
            file.verifyApkIntegrity(integrity)?.let { reason ->
                error("差量合成的新包校验未通过：$reason")
            }
            logger.info { "差量更新成功：差量 ${deltaFile.length()} 字节 → 新包 ${file.length()} 字节" }
        } finally {
            deltaFile.delete()
        }
    }

    /**
     * 按 [buildDownloadUrls] 的顺序依次尝试镜像下载一个附件并校验。
     *
     * @param requireApkLike 是否要求内容是 APK（差量包不是，只核长度与摘要）
     * @throws IllegalStateException 所有下载源都失败
     */
    private suspend fun downloadAssetWithFallback(
        asset: GithubRelease.Asset,
        file: File,
        integrity: ApkIntegrity,
        requireApkLike: Boolean,
        onProgress: (downloaded: Long, total: Long) -> Unit,
    ) {
        var lastError: Throwable? = null
        for (url in buildDownloadUrls(asset.browserDownloadUrl)) {
            logger.info { "下载更新：${downloadSourceLabel(url)} $url" }
            try {
                downloadFrom(url, file, onProgress)
                // 镜像站能返回任意内容：长度和摘要都只信 GitHub API 给的
                verifyIntegrity(file, integrity, requireApkLike)?.let { reason ->
                    error("更新包校验未通过：$reason")
                }
                val digestNote = if (integrity.expectedSha256 != null) "SHA-256 一致" else "无摘要，只核对了长度"
                logger.info { "更新包校验通过：${file.length()} 字节，$digestNote" }
                return
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                logger.warn(error) { "下载更新失败，切换下载源：$url" }
                lastError = error
            }
        }
        throw IllegalStateException("所有下载源均下载失败，请稍后重试", lastError)
    }

    /** 从单个地址下载到 [file]；HTTP 错误或长度不符时抛出异常交由上层换源。内容校验见 [verifyApkIntegrity]。 */
    private suspend fun downloadFrom(
        url: String,
        file: File,
        onProgress: (downloaded: Long, total: Long) -> Unit,
    ) {
        client
            .prepareRequest {
                url(url)
                timeout {
                    connectTimeoutMillis = CONNECT_TIMEOUT_MS
                    socketTimeoutMillis = SOCKET_TIMEOUT_MS
                    requestTimeoutMillis = REQUEST_TIMEOUT_MS
                }
                onDownload { downloaded, total ->
                    onProgress(downloaded, total ?: 0)
                }
            }.execute { response ->
                if (!response.status.isSuccess()) {
                    error("HTTP ${response.status.value}")
                }
                val expected = response.contentLength() ?: 0
                val written =
                    file.outputStream().use { output ->
                        response.bodyAsChannel().copyTo(output)
                    }
                if (expected > 0 && written != expected) {
                    error("下载不完整：$written/$expected")
                }
            }
    }

    private fun checkErrorMessage(data: String) {
        val responseElement = json.parseToJsonElement(data)
        if (responseElement !is JsonObject) return
        val responseObject = responseElement.jsonObject
        if (responseObject["message"] != null) {
            error(responseObject["message"]!!.jsonPrimitive.content)
        }
    }
}
