package dev.frost819.newbv.app.network

import dev.frost819.newbv.core.log.CrashHandler
import dev.frost819.newbv.core.log.Loggers
import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headers
import io.ktor.http.withCharset
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.path
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondFile
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

/** 令牌在查询参数里的名字：电视端二维码扫出来的地址形如 `http://<设备IP>:<端口>/?token=<访问码>`。 */
internal const val ACCESS_TOKEN_QUERY_PARAM = "token"

/** 首次带访问码进入后种下的 Cookie 名；之后页面里的请求（拉列表、下载）靠它通过鉴权。 */
internal const val SESSION_COOKIE_NAME = "newbv_log_session"

/**
 * 生成 64 位随机访问码（16 位十六进制）：局域网内的猜测不可行，手输也不至于太长。
 */
internal fun newAccessToken(): String {
    val bytes = ByteArray(8)
    SecureRandom().nextBytes(bytes)
    return bytes.joinToString("") { byte ->
        ((byte.toInt() shr 4) and 0xF).toString(16) + (byte.toInt() and 0xF).toString(16)
    }
}

/**
 * 本地 HTTP 日志服务器。
 *
 * 使用 Ktor CIO 引擎在随机端口启动，提供日志管理 Web UI 和 REST API。
 * 手机扫描电视端「日志查看」页的二维码（`http://<设备IP>:<端口>/?token=<访问码>`）进入；
 * 也可以在浏览器打开 `http://<设备IP>:<端口>/` 后输入电视上显示的访问码。
 *
 * 路由：
 * - `GET /` — 日志管理首页（index.html）
 * - `GET /logs_ui/{path...}` — 静态资源（CSS/JS/字体）
 * - `GET /api/logs/list` — 手动日志和崩溃日志文件列表 JSON
 * - `GET /api/logs/{filename}` — 下载指定日志文件
 * - `POST /api/logs/create-manual-and-download` — 创建手动日志并下载
 * - `POST /api/diagnostics/export` — 生成诊断包并下载（须配置 [diagnosticsBundleStore]）
 * - `GET /api/diagnostics/{filename}` — 下载已生成的诊断包（电视端生成、手机扫码下载）
 *
 * ## 访问控制
 *
 * 日志里有账号标识、看过的视频和搜索词，而服务只能监听所有网卡（手机要从局域网访问，
 * 电视的有线、Wi-Fi 地址还会变），局域网里的任何人都在可达范围内。因此：
 *
 * - 每次启动生成随机访问码，**每个请求**都要带对它：查询参数 `token`、`Authorization: Bearer`，
 *   或首次带访问码进入时种下的 Cookie（`HttpOnly; SameSite=Strict`，别的网站借不到）
 * - 创建手动日志是有副作用的操作，只接受 `POST`：浏览器预加载、扫码工具探测发出的 `GET`
 *   既过不了鉴权，也不会触发它
 * - 服务只在「日志查看」页打开期间运行，离开页面即停止（见 [stop]）
 *
 * @param assetProvider 资源读取函数，传入 assets 路径返回字节流，不存在返回 null。
 * @param logFileProvider 日志文件列表函数，返回所有可管理的日志文件。
 * @param manualLogCreator 手动日志创建函数，返回生成的文件，失败返回 null。
 * @param accessTokenProvider 访问码生成函数，每次 [start] 调用一次；测试时可替换成固定值。
 * @param diagnosticsBundleStore 诊断包来源；为 null 时诊断包路由回 501（测试 / 不带诊断功能时）。
 */
class HttpServer(
    private val assetProvider: (String) -> ByteArray?,
    private val logFileProvider: () -> List<File>,
    private val manualLogCreator: () -> File?,
    private val accessTokenProvider: () -> String = ::newAccessToken,
    private val diagnosticsBundleStore: DiagnosticsBundleStore? = null,
) {
    private val logger = Loggers.get("HttpServer")

    @Volatile
    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null

    @Volatile
    private var resolvedPort: Int? = null

    @Volatile
    private var accessToken: String? = null

    /**
     * 启动 HTTP 服务器。
     *
     * 在随机端口（port = 0）上启动 CIO 引擎，非阻塞模式，并生成新的访问码。
     * 重复调用安全（已运行时直接返回）。与 [stop] 互斥：进入日志页立刻退出时，
     * 后台的启动不会在 [stop] 之后才落地，留下一个没有界面却常驻的服务。
     * 启动失败只记日志，[isRunning] 保持 false。
     */
    @Synchronized
    fun start() {
        if (server != null) {
            logger.warn { "HttpServer already running" }
            return
        }

        val token = accessTokenProvider()
        val created =
            try {
                embeddedServer(CIO, port = 0) {
                    installAccessTokenAuth(token)
                    configureRoutes()
                }.also { it.start(wait = false) }
            } catch (error: Exception) {
                logger.error(error) { "HttpServer failed to start" }
                return
            }
        server = created

        // resolvedConnectors() 是 suspend 函数，用 runBlocking 同步获取端口
        val port =
            runCatching {
                runBlocking {
                    created.engine
                        .resolvedConnectors()
                        .firstOrNull()
                        ?.port
                }
            }.onFailure { error ->
                logger.error(error) { "HttpServer failed to resolve port, stopping" }
                created.stop(gracePeriodMillis = 1000, timeoutMillis = 2000)
            }.getOrNull()

        if (port == null) {
            server = null
            return
        }
        resolvedPort = port
        accessToken = token
        logger.info { "HttpServer started on port $port" }
    }

    /**
     * 停止 HTTP 服务器，访问码随之作废。
     */
    @Synchronized
    fun stop() {
        server?.stop(gracePeriodMillis = 1000, timeoutMillis = 2000)
        server = null
        resolvedPort = null
        accessToken = null
        logger.info { "HttpServer stopped" }
    }

    /** 服务器是否正在运行。 */
    fun isRunning(): Boolean = server != null

    /**
     * 获取实际监听端口。
     *
     * @return 端口号，未运行时返回 null。
     */
    fun getPort(): Int? = resolvedPort

    /**
     * 本次启动的访问码（见类说明的「访问控制」），未运行时为 null。
     */
    fun getAccessToken(): String? = accessToken

    /**
     * 带访问码的入口地址，供二维码与界面文案使用。
     *
     * @param host 设备在局域网里的地址（`ip:port`）
     * @param path 入口路径，默认首页
     * @return 形如 `http://192.168.1.100:12345/?token=<访问码>`；未运行时为 null
     */
    fun getAuthorizedUrl(
        host: String,
        path: String = "/",
    ): String? {
        val token = accessToken ?: return null
        val separator = if ('?' in path) "&" else "?"
        return "http://$host$path${separator}$ACCESS_TOKEN_QUERY_PARAM=$token"
    }

    // ── 访问控制 ──────────────────────────────────────────────────────

    /** 请求的鉴权结果。 */
    private enum class AuthResult {
        /** Cookie 里的会话有效。 */
        Allowed,

        /** 查询参数或请求头带了正确的访问码：放行并种 Cookie。 */
        AllowedByToken,

        /** 没带或带错了访问码。 */
        Denied,
    }

    private fun Application.installAccessTokenAuth(token: String) {
        intercept(ApplicationCallPipeline.Plugins) {
            when (call.authenticate(token)) {
                AuthResult.Allowed -> Unit
                AuthResult.AllowedByToken -> {
                    call.response.header(HttpHeaders.SetCookie, sessionCookie(token))
                    // 访问码只该出现在电视端的二维码里：种完 Cookie 就把它从地址栏里拿掉
                    if (call.request.path() == "/") {
                        call.respondRedirect(call.request.path())
                        finish()
                    }
                }

                AuthResult.Denied -> {
                    call.respondUnauthorized()
                    finish()
                }
            }
        }
    }

    private fun ApplicationCall.authenticate(token: String): AuthResult {
        val presented =
            request.queryParameters[ACCESS_TOKEN_QUERY_PARAM]
                ?: request.headers[HttpHeaders.Authorization]?.removePrefix(BEARER_PREFIX)
        if (presented != null && tokenMatches(presented, token)) {
            return AuthResult.AllowedByToken
        }
        val cookie = request.cookies[SESSION_COOKIE_NAME]
        return if (cookie != null && tokenMatches(cookie, token)) AuthResult.Allowed else AuthResult.Denied
    }

    private suspend fun ApplicationCall.respondUnauthorized() {
        if (request.path() == "/") {
            // 首页给出输入访问码的入口：手输地址的用户不至于只看到一行 401
            respondText(
                text = UNAUTHORIZED_PAGE,
                contentType = ContentType.Text.Html.withCharset(Charsets.UTF_8),
                status = HttpStatusCode.Unauthorized,
            )
        } else {
            respondText("unauthorized", status = HttpStatusCode.Unauthorized)
        }
    }

    // ── 路由配置 ──────────────────────────────────────────────────────

    private fun Application.configureRoutes() {
        routing {
            homeRoute()
            staticAssetsRoute()
            logsApiRoute()
            diagnosticsApiRoute()
        }
    }

    /** `GET /` — 返回日志管理首页。 */
    private fun Route.homeRoute() {
        get("/") {
            val bytes = assetProvider("logs_ui/index.html")
            if (bytes != null) {
                call.respondBytes(bytes, contentType = ContentType.Text.Html.withCharset(Charsets.UTF_8))
            } else {
                call.respondText("logs_ui/index.html not found", status = HttpStatusCode.NotFound)
            }
        }
    }

    /** `GET /logs_ui/{path...}` — 静态资源服务（含路径穿越防护）。 */
    private fun Route.staticAssetsRoute() {
        get("/logs_ui/{path...}") {
            val segments = call.parameters.getAll("path").orEmpty()
            val relPath = segments.joinToString("/").ifBlank { "index.html" }

            if (relPath.contains("..") || relPath.contains("\\")) {
                return@get call.respondText("forbidden", status = HttpStatusCode.Forbidden)
            }

            val bytes = assetProvider("logs_ui/$relPath")
            if (bytes != null) {
                call.respondBytes(bytes, contentType = contentTypeFor(relPath))
            } else {
                call.respondText("not found", status = HttpStatusCode.NotFound)
            }
        }
    }

    /** 日志 API 路由。 */
    private fun Route.logsApiRoute() {
        // 列出所有日志文件
        get("/api/logs/list") {
            val files = logFileProvider()
            val items =
                files
                    .map { it.toLogItem() }
                    .sortedByDescending { it.lastModified }

            call.respondText(
                text = json.encodeToString(items),
                contentType = ContentType.Application.Json,
            )
        }

        // 下载指定日志文件（白名单校验）
        get("/api/logs/{filename}") {
            val filename =
                call.parameters["filename"]
                    ?: return@get call.respondText("filename is null", status = HttpStatusCode.NotFound)

            if (isPathTraversal(filename)) {
                return@get call.respondText("forbidden", status = HttpStatusCode.Forbidden)
            }

            if (!isAllowedLogFilename(filename)) {
                return@get call.respondText("forbidden", status = HttpStatusCode.Forbidden)
            }

            val file =
                logFileProvider().find { it.name == filename }
                    ?: return@get call.respondText("file not found", status = HttpStatusCode.NotFound)

            call.respondAttachment(file)
        }

        // 创建手动日志并下载。有副作用，只接受 POST（见类说明的「访问控制」）
        post("/api/logs/create-manual-and-download") {
            val file = manualLogCreator()
            if (file == null || !file.exists()) {
                return@post call.respondText(
                    "create manual log failed",
                    status = HttpStatusCode.InternalServerError,
                )
            }

            call.respondAttachment(file)
        }

        // 旧版网页用的 GET 入口：明确回 405，别让它落进下面的 {filename} 路由、被当成文件名拦成 403
        get("/api/logs/create-manual-and-download") {
            call.response.header(HttpHeaders.Allow, HttpMethod.Post.value)
            call.respondText("method not allowed, use POST", status = HttpStatusCode.MethodNotAllowed)
        }
    }

    /** 诊断包 API：网页端一键生成并下载；电视端生成后由手机按文件名下载。 */
    private fun Route.diagnosticsApiRoute() {
        // 生成诊断包并下载。要跑 logcat / getprop / 网络探测，有副作用且耗时，只接受 POST
        post("/api/diagnostics/export") {
            val store =
                diagnosticsBundleStore
                    ?: return@post call.respondText(
                        "diagnostics not available",
                        status = HttpStatusCode.NotImplemented,
                    )
            val file = withContext(Dispatchers.IO) { store.create() }
            if (file == null || !file.exists()) {
                return@post call.respondText(
                    "create diagnostics bundle failed",
                    status = HttpStatusCode.InternalServerError,
                )
            }

            logger.info { "Diagnostics bundle ${file.name} downloaded via web" }
            call.respondAttachment(file)
        }

        get("/api/diagnostics/export") {
            call.response.header(HttpHeaders.Allow, HttpMethod.Post.value)
            call.respondText("method not allowed, use POST", status = HttpStatusCode.MethodNotAllowed)
        }

        // 下载已生成的诊断包：文件名白名单，只放行本应用生成的包
        get("/api/diagnostics/{filename}") {
            val filename =
                call.parameters["filename"]
                    ?: return@get call.respondText("filename is null", status = HttpStatusCode.NotFound)

            if (!DiagnosticsBundleStore.isBundleFileName(filename)) {
                return@get call.respondText("forbidden", status = HttpStatusCode.Forbidden)
            }

            val store = diagnosticsBundleStore
            val file =
                store
                    ?.list()
                    ?.find { it.name == filename && it.isFile }
                    ?: return@get call.respondText("file not found", status = HttpStatusCode.NotFound)

            call.respondAttachment(file)
        }
    }

    /** 以附件形式返回文件，浏览器直接下载并保留原文件名。 */
    private suspend fun ApplicationCall.respondAttachment(file: File) {
        response.header(
            HttpHeaders.ContentDisposition,
            ContentDisposition.Attachment
                .withParameter(
                    ContentDisposition.Parameters.FileName,
                    file.name,
                ).toString(),
        )
        respondFile(file)
    }

    // ── 辅助方法 ──────────────────────────────────────────────────────

    /**
     * 日志文件列表项。
     *
     * @param name 文件名
     * @param size 文件大小（字节）
     * @param lastModified 最后修改时间戳（毫秒）
     * @param type 日志类型：`manual` / `crash`
     */
    @Serializable
    data class LogItem(
        val name: String,
        val size: Long,
        val lastModified: Long,
        val type: String,
    )

    private fun File.toLogItem(): LogItem {
        val type =
            when {
                name.startsWith(CrashHandler.MANUAL_LOG_PREFIX) -> "manual"
                name.startsWith(CrashHandler.CRASH_LOG_PREFIX) -> "crash"
                else -> "unknown"
            }
        return LogItem(name = name, size = length(), lastModified = lastModified(), type = type)
    }

    /** 检查文件名是否包含路径穿越攻击模式。 */
    private fun isPathTraversal(filename: String): Boolean =
        filename.contains("..") || filename.contains("/") || filename.contains("\\")

    /** 检查文件名是否符合日志白名单（前缀 + 后缀）。 */
    private fun isAllowedLogFilename(filename: String): Boolean {
        val allowedPrefix =
            filename.startsWith(CrashHandler.MANUAL_LOG_PREFIX) ||
                filename.startsWith(CrashHandler.CRASH_LOG_PREFIX)
        val allowedSuffix = filename.endsWith(".log")
        return allowedPrefix && allowedSuffix
    }

    private fun contentTypeFor(path: String): ContentType =
        when (path.substringAfterLast('.', "").lowercase()) {
            "html" -> ContentType.Text.Html.withCharset(Charsets.UTF_8)
            "css" -> ContentType.Text.CSS.withCharset(Charsets.UTF_8)
            "js" -> ContentType.Application.JavaScript.withCharset(Charsets.UTF_8)
            "png" -> ContentType.Image.PNG
            "jpg", "jpeg" -> ContentType.Image.JPEG
            "svg" -> ContentType.Image.SVG
            "ico" -> ContentType.Image.XIcon
            "woff2" -> ContentType.Application.OctetStream
            else -> ContentType.Application.OctetStream
        }

    private companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private const val BEARER_PREFIX = "Bearer "

        /** 未带访问码打开首页时返回的页面：一个输入访问码的表单，提交后以查询参数带回首页。 */
        private val UNAUTHORIZED_PAGE =
            """<!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
                |<meta name="viewport" content="width=device-width, initial-scale=1"><title>new BV 日志管理</title></head>
                |<body style="font-family:sans-serif;padding:24px;max-width:480px;margin:auto">
                |<h2>需要访问码</h2>
                |<p>日志里有账号与观看记录，只对拿到访问码的人开放。访问码显示在电视端的「日志查看」页，也可以直接扫描电视上的二维码。</p>
                |<form method="get" action="/">
                |<input name="token" placeholder="访问码" autocomplete="off" autocapitalize="off" spellcheck="false"
                | style="font-size:18px;padding:8px;margin-right:8px">
                |<button type="submit" style="font-size:18px;padding:8px 16px">进入</button>
                |</form></body></html>
            """.trimMargin()

        /** 比较访问码用恒定时间的实现，不给逐字节试探留时间差。 */
        private fun tokenMatches(
            presented: String,
            expected: String,
        ): Boolean = MessageDigest.isEqual(presented.toByteArray(), expected.toByteArray())

        private fun sessionCookie(token: String): String =
            "$SESSION_COOKIE_NAME=$token; Path=/; HttpOnly; SameSite=Strict"
    }
}
