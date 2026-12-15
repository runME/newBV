package dev.frost819.newbv.app.network

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files

/**
 * [HttpServer] 的单元测试。
 *
 * 使用真实的 Ktor CIO 引擎启动服务器，通过 HTTP 请求验证路由、白名单、文件下载等功能。
 * 不依赖 Android Context（通过函数参数注入依赖）。
 *
 * 服务端要求每个请求带访问码：[httpGet] 默认像扫码进来的浏览器那样带本次启动的访问码
 * （入口页会先 302 并种下 Cookie，再带着 Cookie 跟过去）；不带访问码的行为见「访问控制」一组用例。
 */
class HttpServerTest {
    private lateinit var tempDir: File
    private lateinit var server: HttpServer
    private lateinit var logFiles: MutableList<File>

    @BeforeEach
    fun setUp() {
        tempDir = Files.createTempDirectory("httpserver_test").toFile()
        logFiles = mutableListOf()

        // 创建测试日志文件
        logFiles.add(createLog("logs_manual_2026-01-01_10:00:00.log", "manual log content"))
        logFiles.add(createLog("logs_crash_2026-01-02_11:30:00.log", "crash log content"))

        server = newServer()
        server.start()

        // 等待服务器就绪
        Thread.sleep(200)
    }

    @AfterEach
    fun tearDown() {
        server.stop()
        tempDir.deleteRecursively()
    }

    private fun newServer(
        assetProvider: (String) -> ByteArray? = { path ->
            if (path == "logs_ui/index.html") {
                "<html>test</html>".toByteArray()
            } else {
                null
            }
        },
        manualLogCreator: () -> File? = {
            val file = File(tempDir, "logs_manual_2026-01-03_12:00:00.log")
            file.writeText("generated manual log")
            logFiles.add(file)
            file
        },
        accessTokenProvider: () -> String = ::newAccessToken,
        diagnosticsBundleStore: DiagnosticsBundleStore? = null,
    ): HttpServer {
        // 带默认值的构造参数让既有用例只需传自己关心的那一项
        return HttpServer(
            assetProvider = assetProvider,
            logFileProvider = { logFiles.toList() },
            manualLogCreator = manualLogCreator,
            accessTokenProvider = accessTokenProvider,
            diagnosticsBundleStore = diagnosticsBundleStore,
        )
    }

    /** 换一台服务器顶上当前这台（既有用例的写法：停掉旧的，换实现再启动）。 */
    private fun replaceServer(replacement: HttpServer) {
        server.stop()
        server = replacement
        server.start()
        Thread.sleep(200)
    }

    // ── 基础功能 ──────────────────────────────────────────────────────

    @Test
    fun `server starts and port is resolved`() {
        assertThat(server.isRunning()).isTrue()
        assertThat(server.getPort()).isNotNull()
        assertThat(server.getPort()!!).isGreaterThan(0)
    }

    @Test
    fun `stop sets isRunning to false`() {
        server.stop()
        assertThat(server.isRunning()).isFalse()
        assertThat(server.getPort()).isNull()
    }

    @Test
    fun `start is idempotent and keeps the running server and its token`() {
        val port = server.getPort()
        val token = server.getAccessToken()

        server.start()

        assertThat(server.getPort()).isEqualTo(port)
        assertThat(server.getAccessToken()).isEqualTo(token)
    }

    @Test
    fun `restarting issues a new access token and retires the old one`() {
        val first = server.getAccessToken()
        assertThat(first).isNotNull()

        server.stop()
        assertThat(server.getAccessToken()).isNull()
        server.start()
        val second = server.getAccessToken()

        assertThat(second).isNotNull()
        assertThat(second).isNotEqualTo(first)
        assertThat(exchange("GET", "/api/logs/list", token = first).status).isEqualTo(401)
        assertThat(exchange("GET", "/api/logs/list", token = second).status).isEqualTo(200)
    }

    @Test
    fun `access tokens are 16 lowercase hex characters and unique per call`() {
        val first = newAccessToken()
        val second = newAccessToken()

        assertThat(first).matches("[0-9a-f]{16}")
        assertThat(second).matches("[0-9a-f]{16}")
        assertThat(first).isNotEqualTo(second)
    }

    @Test
    fun `authorized url carries the token as a query parameter`() {
        val token = server.getAccessToken()

        assertThat(server.getAuthorizedUrl("192.168.1.100:12345")).isEqualTo("http://192.168.1.100:12345/?token=$token")
        assertThat(server.getAuthorizedUrl("192.168.1.100:12345", "/api/logs/a.log"))
            .isEqualTo("http://192.168.1.100:12345/api/logs/a.log?token=$token")

        server.stop()
        assertThat(server.getAuthorizedUrl("192.168.1.100:12345")).isNull()
    }

    // ── 首页路由 ──────────────────────────────────────────────────────

    @Test
    fun `GET root returns index html`() {
        val (status, body) = httpGet("/")
        assertThat(status).isEqualTo(200)
        assertThat(body).contains("test")
    }

    @Test
    fun `GET root returns 404 when asset not found`() {
        replaceServer(newServer(assetProvider = { null }, manualLogCreator = { null }))

        val (status, _) = httpGet("/")
        assertThat(status).isEqualTo(404)
    }

    // ── 静态资源路由 ──────────────────────────────────────────────────

    @Test
    fun `GET logs_ui serves static asset`() {
        replaceServer(
            newServer(
                assetProvider = { path ->
                    if (path == "logs_ui/index.html") {
                        "<html></html>".toByteArray()
                    } else if (path == "logs_ui/test.css") {
                        "body { }".toByteArray()
                    } else {
                        null
                    }
                },
                manualLogCreator = { null },
            ),
        )

        val (status, body) = httpGet("/logs_ui/test.css")
        assertThat(status).isEqualTo(200)
        assertThat(body).contains("body")
    }

    @Test
    fun `GET logs_ui with path traversal returns 403`() {
        val (status, _) = httpGet("/logs_ui/../../etc/passwd")
        assertThat(status).isEqualTo(403)
    }

    @Test
    fun `GET logs_ui with non-existent asset returns 404`() {
        val (status, _) = httpGet("/logs_ui/nonexistent.js")
        assertThat(status).isEqualTo(404)
    }

    // ── API: /api/logs/list ───────────────────────────────────────────

    @Test
    fun `GET api logs list returns all log files as JSON`() {
        val (status, body) = httpGet("/api/logs/list")
        assertThat(status).isEqualTo(200)

        val items = json.decodeFromString<List<HttpServer.LogItem>>(body)
        assertThat(items).hasSize(2)

        val types = items.map { it.type }.toSet()
        assertThat(types).containsExactly("manual", "crash")
    }

    @Test
    fun `GET api logs list returns sorted by lastModified desc`() {
        val (status, body) = httpGet("/api/logs/list")
        assertThat(status).isEqualTo(200)

        val items = json.decodeFromString<List<HttpServer.LogItem>>(body)
        assertThat(items).hasSize(2)
        assertThat(items[0].lastModified).isAtLeast(items[1].lastModified)
    }

    @Test
    fun `GET api logs list returns empty array when no logs`() {
        replaceServer(
            HttpServer(
                assetProvider = { null },
                logFileProvider = { emptyList() },
                manualLogCreator = { null },
            ),
        )

        val (status, body) = httpGet("/api/logs/list")
        assertThat(status).isEqualTo(200)

        val items = json.decodeFromString<List<HttpServer.LogItem>>(body)
        assertThat(items).isEmpty()
    }

    // ── API: /api/logs/{filename} ─────────────────────────────────────

    @Test
    fun `GET api logs filename downloads existing log file`() {
        val (status, body) = httpGet("/api/logs/logs_manual_2026-01-01_10:00:00.log")
        assertThat(status).isEqualTo(200)
        assertThat(body).contains("manual log content")
    }

    @Test
    fun `GET api logs filename returns 404 for non-existent file`() {
        val (status, _) = httpGet("/api/logs/logs_manual_9999-01-01_00:00:00.log")
        assertThat(status).isEqualTo(404)
    }

    @Test
    fun `GET api logs filename returns 403 for non-whitelisted prefix`() {
        val (status, _) = httpGet("/api/logs/secret_file.log")
        assertThat(status).isEqualTo(403)
    }

    @Test
    fun `GET api logs filename returns 403 for non-log suffix`() {
        val (status, _) = httpGet("/api/logs/logs_manual_test.txt")
        assertThat(status).isEqualTo(403)
    }

    @Test
    fun `GET api logs filename returns 403 for path traversal`() {
        // java.net.URL 会标准化完整 `..` 路径段，所以用包含 `..` 的文件名测试
        val (status, _) = httpGet("/api/logs/logs_manual_..test.log")
        assertThat(status).isEqualTo(403)
    }

    // ── API: /api/logs/create-manual-and-download ─────────────────────

    @Test
    fun `POST create-manual-and-download creates and returns file`() {
        val reply = exchange("POST", "/api/logs/create-manual-and-download", token = server.getAccessToken())
        assertThat(reply.status).isEqualTo(200)
        assertThat(reply.body).contains("generated manual log")
    }

    @Test
    fun `POST create-manual-and-download returns 500 when creator fails`() {
        replaceServer(newServer(assetProvider = { null }, manualLogCreator = { null }))

        val reply = exchange("POST", "/api/logs/create-manual-and-download", token = server.getAccessToken())
        assertThat(reply.status).isEqualTo(500)
    }

    @Test
    fun `GET create-manual-and-download is rejected with 405 and creates nothing`() {
        // 浏览器预加载、爬虫探测只能发出 GET：有副作用的操作不能挂在 GET 上
        val (status, _) = httpGet("/api/logs/create-manual-and-download")
        assertThat(status).isEqualTo(405)
        assertThat(logFiles).hasSize(2)
    }

    // ── 访问控制 ──────────────────────────────────────────────────────

    @Test
    fun `requests without the access token are rejected`() {
        assertThat(exchange("GET", "/", token = null).status).isEqualTo(401)
        assertThat(exchange("GET", "/logs_ui/server.js", token = null).status).isEqualTo(401)
        assertThat(exchange("GET", "/api/logs/list", token = null).status).isEqualTo(401)
        assertThat(exchange("GET", "/api/logs/logs_manual_2026-01-01_10:00:00.log", token = null).status).isEqualTo(401)
    }

    @Test
    fun `requests with a wrong access token or cookie are rejected`() {
        val fixed = newServer(accessTokenProvider = { "0123456789abcdef" })
        replaceServer(fixed)

        assertThat(exchange("GET", "/api/logs/list", token = "ffffffffffffffff").status).isEqualTo(401)
        val stale = mapOf("Cookie" to "$SESSION_COOKIE_NAME=ffffffffffffffff")
        assertThat(exchange("GET", "/api/logs/list", token = null, headers = stale).status).isEqualTo(401)
    }

    @Test
    fun `POST without the access token is rejected and creates nothing`() {
        assertThat(exchange("POST", "/api/logs/create-manual-and-download", token = null).status).isEqualTo(401)
        assertThat(logFiles).hasSize(2)
    }

    @Test
    fun `the page without a token offers a form to enter the access code`() {
        val reply = exchange("GET", "/", token = null)

        assertThat(reply.status).isEqualTo(401)
        assertThat(reply.body).contains("name=\"token\"")
        assertThat(reply.body).contains("<form")
    }

    @Test
    fun `entry with the token sets an HttpOnly SameSite cookie and redirects to the page`() {
        val token = server.getAccessToken()
        val reply = exchange("GET", "/", token = token)

        assertThat(reply.status).isEqualTo(302)
        assertThat(reply.header("Location")).isEqualTo("/")
        val cookie = reply.header("Set-Cookie")
        assertThat(cookie).contains("$SESSION_COOKIE_NAME=$token")
        assertThat(cookie).contains("HttpOnly")
        assertThat(cookie).contains("SameSite=Strict")
    }

    @Test
    fun `the session cookie alone is enough for the page, assets and the api`() {
        val withCookie = mapOf("Cookie" to "$SESSION_COOKIE_NAME=${server.getAccessToken()}")

        assertThat(exchange("GET", "/", token = null, headers = withCookie).status).isEqualTo(200)
        // 默认夹具里没有这个资源：404 说明请求已通过鉴权（没通过会是 401）
        assertThat(exchange("GET", "/logs_ui/server.js", token = null, headers = withCookie).status).isEqualTo(404)
        assertThat(exchange("GET", "/api/logs/list", token = null, headers = withCookie).body)
            .contains("logs_manual_2026-01-01_10:00:00.log")
    }

    @Test
    fun `bearer header is accepted for scripted clients`() {
        val reply =
            exchange(
                "GET",
                "/api/logs/list",
                token = null,
                headers = mapOf("Authorization" to "Bearer ${server.getAccessToken()}"),
            )

        assertThat(reply.status).isEqualTo(200)
    }

    // ── API: /api/diagnostics ─────────────────────────────────────────

    /** 诊断包夹具：create() 落一个假 zip，list() 列出目录里所有包。 */
    private class FakeBundleStore(
        private val dir: File,
        private val failCreate: Boolean = false,
    ) : DiagnosticsBundleStore {
        var createCalls = 0

        override fun create(): File? {
            createCalls++
            if (failCreate) return null
            val name = DiagnosticsBundleStore.fileNameFor(java.util.Date())
            return File(dir, name).apply { writeText("PK fake zip $createCalls") }
        }

        override fun list(): List<File> =
            dir.listFiles { file -> DiagnosticsBundleStore.isBundleFileName(file.name) }?.toList().orEmpty()
    }

    @Test
    fun `POST diagnostics export creates the bundle and returns it as an attachment`() {
        val store = FakeBundleStore(tempDir)
        replaceServer(newServer(diagnosticsBundleStore = store))

        val reply = exchange("POST", "/api/diagnostics/export", token = server.getAccessToken())

        assertThat(reply.status).isEqualTo(200)
        assertThat(reply.body).contains("PK fake zip 1")
        assertThat(reply.header("Content-Disposition")).contains("attachment")
        assertThat(reply.header("Content-Disposition")).contains(".zip")
        assertThat(store.createCalls).isEqualTo(1)
    }

    @Test
    fun `POST diagnostics export returns 500 when creation fails`() {
        replaceServer(newServer(diagnosticsBundleStore = FakeBundleStore(tempDir, failCreate = true)))

        val reply = exchange("POST", "/api/diagnostics/export", token = server.getAccessToken())

        assertThat(reply.status).isEqualTo(500)
        assertThat(reply.body).contains("diagnostics")
    }

    @Test
    fun `POST diagnostics export returns 501 when no store is configured`() {
        val reply = exchange("POST", "/api/diagnostics/export", token = server.getAccessToken())

        assertThat(reply.status).isEqualTo(501)
    }

    @Test
    fun `GET diagnostics export is rejected with 405 and creates nothing`() {
        val store = FakeBundleStore(tempDir)
        replaceServer(newServer(diagnosticsBundleStore = store))

        val (status, _) = httpGet("/api/diagnostics/export")

        assertThat(status).isEqualTo(405)
        assertThat(store.createCalls).isEqualTo(0)
    }

    @Test
    fun `POST diagnostics export without the access token is rejected and creates nothing`() {
        val store = FakeBundleStore(tempDir)
        replaceServer(newServer(diagnosticsBundleStore = store))

        assertThat(exchange("POST", "/api/diagnostics/export", token = null).status).isEqualTo(401)
        assertThat(store.createCalls).isEqualTo(0)
    }

    @Test
    fun `GET diagnostics filename downloads an existing bundle`() {
        val store = FakeBundleStore(tempDir)
        val bundle = store.create() ?: throw IllegalStateException("bundle not created")
        replaceServer(newServer(diagnosticsBundleStore = store))

        val (status, body) = httpGet("/api/diagnostics/${bundle.name}")

        assertThat(status).isEqualTo(200)
        assertThat(body).isEqualTo("PK fake zip 1")
    }

    @Test
    fun `GET diagnostics filename returns 404 for a bundle that does not exist`() {
        replaceServer(newServer(diagnosticsBundleStore = FakeBundleStore(tempDir)))

        val (status, _) = httpGet("/api/diagnostics/newbv_diagnostics_20260101-010203.zip")

        assertThat(status).isEqualTo(404)
    }

    @Test
    fun `GET diagnostics filename returns 403 for names outside the bundle pattern`() {
        replaceServer(newServer(diagnosticsBundleStore = FakeBundleStore(tempDir)))

        assertThat(httpGet("/api/diagnostics/logs_manual_2026-01-01_10:00:00.log").first).isEqualTo(403)
        assertThat(httpGet("/api/diagnostics/..%2Flogs_manual_2026-01-01_10:00:00.log").first).isIn(listOf(403, 404))
        assertThat(httpGet("/api/diagnostics/newbv_diagnostics_20260101-010203.zip.part").first).isEqualTo(403)
    }

    @Test
    fun `GET diagnostics filename without the access token is rejected`() {
        val store = FakeBundleStore(tempDir)
        val bundle = store.create() ?: throw IllegalStateException("bundle not created")
        replaceServer(newServer(diagnosticsBundleStore = store))

        assertThat(exchange("GET", "/api/diagnostics/${bundle.name}", token = null).status).isEqualTo(401)
    }

    // ── 辅助方法 ──────────────────────────────────────────────────────

    private val json = Json { ignoreUnknownKeys = true }

    /** 一次 HTTP 往返的结果。[headerFields] 的键保留服务端的大小写。 */
    private data class Reply(
        val status: Int,
        val body: String,
        val headerFields: Map<String, List<String>>,
    ) {
        fun header(name: String): String? =
            headerFields.entries
                .firstOrNull { it.key.equals(name, ignoreCase = true) }
                ?.value
                ?.firstOrNull()
    }

    private fun createLog(
        name: String,
        content: String,
    ): File {
        val file = File(tempDir, name)
        file.writeText(content)
        // 确保每个文件的 lastModified 不同
        file.setLastModified(System.currentTimeMillis() + logFiles.size * 1000)
        return file
    }

    /**
     * 发送带访问码的 GET 请求，返回状态码和响应体。
     *
     * 入口页带访问码进来时服务端先 302 并种 Cookie，这里像浏览器一样带着 Cookie 跟到目标地址。
     */
    private fun httpGet(path: String): Pair<Int, String> {
        val entry = exchange("GET", path, token = server.getAccessToken())
        if (entry.status != 302) return entry.status to entry.body

        val cookie = entry.header("Set-Cookie")?.substringBefore(';')
        val location = entry.header("Location") ?: return entry.status to entry.body
        val follow =
            exchange(
                "GET",
                location,
                token = null,
                headers = if (cookie != null) mapOf("Cookie" to cookie) else emptyMap(),
            )
        return follow.status to follow.body
    }

    /**
     * 发送一次请求，不跟随重定向。
     *
     * @param token 访问码：以查询参数附带；传 null 且 [headers] 里没有 Cookie / Authorization 时就是匿名请求
     * @param headers 额外请求头（Cookie、Authorization）
     */
    private fun exchange(
        method: String,
        path: String,
        token: String?,
        headers: Map<String, String> = emptyMap(),
    ): Reply {
        val port = server.getPort() ?: return Reply(-1, "server not running", emptyMap())
        val url =
            if (token != null) {
                val separator = if ('?' in path) "&" else "?"
                "http://localhost:$port$path${separator}$ACCESS_TOKEN_QUERY_PARAM=$token"
            } else {
                "http://localhost:$port$path"
            }
        val conn = URL(url).openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = method
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            headers.forEach { (name, value) -> conn.setRequestProperty(name, value) }
            if (method == "POST") {
                conn.doOutput = true
                conn.outputStream.use { it.write(ByteArray(0)) }
            }
            val status = conn.responseCode
            val body =
                if (status in 200..299) {
                    conn.inputStream.bufferedReader().use { it.readText() }
                } else {
                    conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                }
            // 状态行挂在 null 键下，去掉它
            val fields = mutableMapOf<String, List<String>>()
            for ((name, values) in conn.headerFields) {
                if (name != null) fields[name] = values.toList()
            }
            Reply(status, body, fields)
        } catch (e: Exception) {
            Reply(-1, e.message ?: "error", emptyMap())
        } finally {
            conn.disconnect()
        }
    }
}
