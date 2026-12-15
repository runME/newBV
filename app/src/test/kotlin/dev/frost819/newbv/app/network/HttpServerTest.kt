package dev.frost819.newbv.app.network

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.data.BlockedUser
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

    // ── 手机辅助输入 ──────────────────────────────────────────────────

    /** 手机输入在电视那一侧的替身：记下收到的调用，不碰任何真实的仓库。 */
    private class FakeRemoteInput : RemoteInputApi {
        var accepting = true
        val searches = mutableListOf<String>()
        val blocked = mutableListOf<BlockedUser>()
        val removed = mutableListOf<Long>()

        override suspend fun submitSearch(keyword: String): Boolean {
            if (!accepting) return false
            searches += keyword
            return true
        }

        override fun acceptsSearch(): Boolean = accepting

        override fun blockedUsers(): List<BlockedUser> = blocked.toList()

        override suspend fun block(
            mid: Long,
            name: String,
        ) {
            blocked += BlockedUser(mid = mid, name = name)
        }

        override suspend fun unblock(mid: Long) {
            removed += mid
            blocked.removeAll { it.mid == mid }
        }
    }

    /** 把当前这台换成配了 [remote] 的服务器；传 null 就是没配手机输入的普通服务器。 */
    private fun useRemoteInput(remote: RemoteInputApi?) {
        replaceServer(
            HttpServer(
                assetProvider = { null },
                logFileProvider = { logFiles.toList() },
                manualLogCreator = { null },
                remoteInput = remote,
            ),
        )
    }

    /** 像手机页面那样带访问码发一个 JSON。 */
    private fun postJson(
        path: String,
        body: String,
        token: String? = server.getAccessToken(),
    ): Reply {
        val port = server.getPort() ?: return Reply(-1, "server not running", emptyMap())
        val url =
            if (token != null) {
                "http://localhost:$port$path?$ACCESS_TOKEN_QUERY_PARAM=$token"
            } else {
                "http://localhost:$port$path"
            }
        val conn = URL(url).openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = "POST"
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val status = conn.responseCode
            val text =
                if (status in 200..299) {
                    conn.inputStream.bufferedReader().use { it.readText() }
                } else {
                    conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                }
            Reply(status, text, emptyMap())
        } catch (e: Exception) {
            Reply(-1, e.message ?: "error", emptyMap())
        } finally {
            conn.disconnect()
        }
    }

    @Test
    fun `the phone input page is served without leaking the access code`() {
        useRemoteInput(FakeRemoteInput())

        val (status, body) = httpGet("/input")

        assertThat(status).isEqualTo(200)
        assertThat(body).contains("手机辅助输入")
        assertThat(body).contains("/api/input/search")
        assertThat(body).contains("/api/block/add")
        // 名字一律用 textContent 写进页面，不拼 HTML
        assertThat(body).doesNotContain("innerHTML")
        assertThat(body).doesNotContain(server.getAccessToken() ?: "no-token")
    }

    @Test
    fun `entering the input page with the token sets the cookie and drops the token from the address`() {
        useRemoteInput(FakeRemoteInput())

        val reply = exchange("GET", "/input", token = server.getAccessToken())

        assertThat(reply.status).isEqualTo(302)
        assertThat(reply.header("Location")).isEqualTo("/input")
        assertThat(reply.header("Set-Cookie")).contains("$SESSION_COOKIE_NAME=${server.getAccessToken()}")
    }

    @Test
    fun `the input page without a token offers the access code form and posts back to itself`() {
        useRemoteInput(FakeRemoteInput())

        val reply = exchange("GET", "/input", token = null)

        assertThat(reply.status).isEqualTo(401)
        assertThat(reply.body).contains("name=\"token\"")
        assertThat(reply.body).contains("action=\"/input\"")
        // 日志页的表单没被带过来
        assertThat(reply.body).doesNotContain("action=\"/\"")
    }

    @Test
    fun `remote input routes do not exist when it is not configured`() {
        assertThat(httpGet("/input").first).isEqualTo(404)
        assertThat(httpGet("/api/block/list").first).isEqualTo(404)
        assertThat(postJson("/api/input/search", """{"text":"词"}""").status).isEqualTo(404)
    }

    private fun statusBody(): String = httpGet("/api/input/status").second

    @Test
    fun `search status says whether the tv is accepting`() {
        val remote = FakeRemoteInput()
        useRemoteInput(remote)

        assertThat(statusBody()).isEqualTo("""{"acceptsSearch":true}""")

        remote.accepting = false

        assertThat(statusBody()).isEqualTo("""{"acceptsSearch":false}""")
    }

    @Test
    fun `a keyword reaches the tv trimmed`() {
        val remote = FakeRemoteInput()
        useRemoteInput(remote)

        val reply = postJson("/api/input/search", """{"text":"  海尔兄弟  "}""")

        assertThat(reply.status).isEqualTo(200)
        assertThat(reply.body).isEqualTo("""{"ok":true}""")
        assertThat(remote.searches).containsExactly("海尔兄弟")
    }

    @Test
    fun `blank and oversized keywords are rejected`() {
        val remote = FakeRemoteInput()
        useRemoteInput(remote)

        assertThat(postJson("/api/input/search", """{"text":"   "}""").status).isEqualTo(400)
        assertThat(postJson("/api/input/search", """{"text":"${"长".repeat(101)}"}""").status).isEqualTo(400)
        assertThat(remote.searches).isEmpty()
    }

    @Test
    fun `a keyword nobody is waiting for is refused with a reason`() {
        val remote = FakeRemoteInput()
        useRemoteInput(remote)
        remote.accepting = false

        val reply = postJson("/api/input/search", """{"text":"词"}""")

        assertThat(reply.status).isEqualTo(409)
        assertThat(reply.body).contains("重新扫一次二维码")
        assertThat(remote.searches).isEmpty()
    }

    @Test
    fun `requests that are not the expected json are rejected`() {
        val remote = FakeRemoteInput()
        useRemoteInput(remote)

        assertThat(postJson("/api/input/search", "not json").status).isEqualTo(400)
        assertThat(postJson("/api/input/search", """{"text":null}""").status).isEqualTo(400)
        assertThat(postJson("/api/block/add", """["42"]""").status).isEqualTo(400)
        assertThat(postJson("/api/input/search", """{"text":"${"长".repeat(5000)}"}""").status).isEqualTo(400)
        assertThat(remote.searches).isEmpty()
        assertThat(remote.blocked).isEmpty()
    }

    @Test
    fun `GET on the write routes is 405 and changes nothing`() {
        val remote = FakeRemoteInput()
        useRemoteInput(remote)

        assertThat(httpGet("/api/input/search").first).isEqualTo(405)
        assertThat(httpGet("/api/block/add").first).isEqualTo(405)
        assertThat(httpGet("/api/block/remove").first).isEqualTo(405)
        assertThat(remote.searches).isEmpty()
        assertThat(remote.blocked).isEmpty()
    }

    @Test
    fun `the block list can be read, added to and removed from`() {
        useRemoteInput(FakeRemoteInput())

        assertThat(httpGet("/api/block/list").second).isEqualTo("""{"users":[]}""")

        assertThat(postJson("/api/block/add", """{"mid":42,"name":"UP 甲"}""").status).isEqualTo(200)
        assertThat(httpGet("/api/block/list").second).isEqualTo("""{"users":[{"mid":42,"name":"UP 甲"}]}""")

        assertThat(postJson("/api/block/remove", """{"mid":42}""").status).isEqualTo(200)
        assertThat(httpGet("/api/block/list").second).isEqualTo("""{"users":[]}""")
    }

    @Test
    fun `block requests need a positive uid`() {
        val remote = FakeRemoteInput()
        useRemoteInput(remote)

        assertThat(postJson("/api/block/add", """{"mid":0,"name":"x"}""").status).isEqualTo(400)
        assertThat(postJson("/api/block/add", """{"name":"x"}""").status).isEqualTo(400)
        assertThat(postJson("/api/block/add", """{"mid":-1}""").status).isEqualTo(400)
        assertThat(postJson("/api/block/remove", """{"mid":0}""").status).isEqualTo(400)
        assertThat(remote.blocked).isEmpty()
        assertThat(remote.removed).isEmpty()
    }

    @Test
    fun `remote input still needs the access code`() {
        val remote = FakeRemoteInput()
        useRemoteInput(remote)

        assertThat(postJson("/api/input/search", """{"text":"词"}""", token = null).status).isEqualTo(401)
        assertThat(postJson("/api/block/add", """{"mid":42}""", token = null).status).isEqualTo(401)
        assertThat(postJson("/api/block/remove", """{"mid":42}""", token = null).status).isEqualTo(401)
        assertThat(exchange("GET", "/api/block/list", token = null).status).isEqualTo(401)
        assertThat(exchange("GET", "/api/input/status", token = null).status).isEqualTo(401)
        assertThat(remote.searches).isEmpty()
        assertThat(remote.blocked).isEmpty()
    }
}
