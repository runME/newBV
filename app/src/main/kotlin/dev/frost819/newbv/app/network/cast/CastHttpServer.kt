package dev.frost819.newbv.app.network.cast

import dev.frost819.newbv.core.log.Loggers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArraySet

/** 一条已经建立好的 NVA 长连接（手机端 `SETUP /projection` 之后）。 */
class CastSession(
    /** 这条连接的发送端；[CastHttpServer] 读到每一帧之前都会把版本号同步过去。 */
    internal val writer: NvaFrameWriter,
) {
    /** 对手机端命令的带正文应答。 */
    fun sendReply(json: String) = writer.sendReply(json)

    /** 对手机端命令的空应答。 */
    fun sendEmpty() = writer.sendEmpty()

    /** 电视端主动上报（`OnPlayState` / `OnProgress`）。 */
    fun sendCommand(
        action: String,
        json: String,
    ) = writer.sendCommand(action, json)
}

/**
 * 接收端的 HTTP 服务：设备描述、SCPD 与 NVA 长连接都在这一个端口上。
 *
 * 用裸 [ServerSocket] 而不是 Ktor：NVA 长连接在 HTTP 应答头之后直接切成私有帧协议，
 * 没有正文长度、也不会再回 HTTP，Web 服务器引擎接不了这种连接（参考实现用的 Swifter 也靠
 * 「写完应答头把 socket 交出来」的 raw protocol 才做到）。
 *
 * 路由（与云视听一致）：
 * - `GET /description.xml` — 设备描述（[CastXml.deviceDescription]）
 * - `GET /dlna/NirvanaControl.xml`、`GET /dlna/AVTransport.xml` — 两份 SCPD
 * - `POST /AVTransport/action` — 原样回显请求正文
 * - `/AVTransport/event` — 500（不实现事件订阅）
 * - `SETUP /projection`（带 `Session` 头）— 200 + `NVA`，之后这条连接只跑 NVA 帧
 *
 * 其它请求 404。普通请求回 `Connection: close`，答完就关。
 *
 * @param xml 对外的三份 XML
 * @param uuid 设备 UUID，进设备描述与 SETUP 应答头
 * @param friendlyName 显示名，进设备描述
 * @param port 监听端口，默认 [CAST_HTTP_PORT]；被占用时退到任意空闲端口（[boundPort] 可查）
 * @param onFrame 收到一条命令帧时的回调，在连接的读协程里同步执行；应答由回调自己发
 */
class CastHttpServer(
    private val xml: CastXml,
    private val uuid: String,
    private val friendlyName: String,
    private val port: Int = CAST_HTTP_PORT,
    private val onFrame: (CastSession, NvaFrame) -> Unit,
) {
    private val logger = Loggers.get("CastHttpServer")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connections = CopyOnWriteArraySet<Socket>()
    private val sessionsLock = Any()
    private val sessions = mutableSetOf<CastSession>()
    private val _sessionCount = MutableStateFlow(0)

    @Volatile
    private var serverSocket: ServerSocket? = null

    /** 服务是否在跑（[start] 成功起到 [stop] 为止）。 */
    val isRunning: Boolean
        get() = serverSocket != null

    /** 实际监听的端口；没在跑时为 null。 */
    val boundPort: Int?
        get() = serverSocket?.localPort

    /** 当前连着的 NVA 会话数：有手机连着时才值得把播放器状态往外报。 */
    val sessionCount: StateFlow<Int> = _sessionCount.asStateFlow()

    /**
     * 开始监听。重复调用安全；端口被占时退到任意空闲端口，连这也失败就只记日志。
     *
     * @return 是否成功监听
     */
    @Synchronized
    fun start(): Boolean {
        serverSocket?.let {
            logger.warn { "CastHttpServer already running on port ${it.localPort}" }
            return true
        }
        val socket = ServerSocket()
        val bound =
            try {
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(port), BACKLOG)
                true
            } catch (error: IOException) {
                logger.warn(error) { "Port $port busy, falling back to an ephemeral port" }
                try {
                    socket.bind(InetSocketAddress(0), BACKLOG)
                    true
                } catch (second: IOException) {
                    logger.error(second) { "CastHttpServer failed to start" }
                    socket.close()
                    false
                }
            }
        if (!bound) return false
        serverSocket = socket
        logger.info { "CastHttpServer listening on port ${socket.localPort}" }
        scope.launch { acceptLoop(socket) }
        return true
    }

    /** 停止监听并断开所有连接（包括 NVA 长连接）。重复调用安全。 */
    @Synchronized
    fun stop() {
        val socket = serverSocket ?: return
        serverSocket = null
        connections.forEach { it.closeQuietly() }
        connections.clear()
        synchronized(sessionsLock) {
            sessions.clear()
            _sessionCount.value = 0
        }
        runCatching { socket.close() }
        logger.info { "CastHttpServer stopped" }
    }

    /**
     * 给所有连着的手机发一条上报。
     *
     * 单条连接写失败只影响它自己：记一条 Debug 日志，连接在读循环发现断开后自行清理。
     *
     * @param action 动作名，如 `OnPlayState`
     * @param json 正文
     */
    fun broadcast(
        action: String,
        json: String,
    ) {
        val targets = synchronized(sessionsLock) { sessions.toList() }
        targets.forEach { session ->
            runCatching { session.sendCommand(action, json) }.onFailure { error ->
                logger.debug { "Failed to send $action to a cast session: $error" }
            }
        }
    }

    private suspend fun acceptLoop(server: ServerSocket) {
        while (currentCoroutineContext().isActive) {
            val socket =
                try {
                    server.accept()
                } catch (error: IOException) {
                    // server socket 被关掉时 accept 抛异常，这是正常退出
                    break
                }
            connections.add(socket)
            scope.launch {
                try {
                    handle(socket)
                } catch (error: Exception) {
                    logger.debug { "Cast connection ended: $error" }
                } finally {
                    connections.remove(socket)
                    socket.closeQuietly()
                }
            }
        }
    }

    private fun handle(socket: Socket) {
        val input = BufferedInputStream(socket.getInputStream())
        val output = socket.getOutputStream()
        val request = readRequest(input) ?: return
        logger.debug { "Cast request: ${request.method} ${request.path}" }
        if (request.method.equals(SETUP_METHOD, ignoreCase = true)) {
            // 连接从此交给 NVA 帧协议，返回时连接已经结束
            handleSetup(request, input, output)
            return
        }
        // 普通请求答完即关（应答里带了 Connection: close）
        respond(output, request)
    }

    private fun respond(
        output: OutputStream,
        request: CastRequest,
    ) {
        val path = request.path.substringBefore('?')
        val xmlBody: String? =
            when (path) {
                DEVICE_DESCRIPTION_PATH -> xml.deviceDescription(uuid, friendlyName)
                NIRVANA_CONTROL_PATH -> xml.nirvanaControl()
                AV_TRANSPORT_PATH -> xml.avTransportScpd()
                else -> null
            }
        when {
            xmlBody != null ->
                writeResponse(
                    output,
                    "200 OK",
                    XML_CONTENT_TYPE,
                    xmlBody.toByteArray(StandardCharsets.UTF_8),
                )

            path == AV_TRANSPORT_EVENT_PATH ->
                writeResponse(
                    output,
                    "500 Internal Server Error",
                    TEXT_CONTENT_TYPE,
                    null,
                )

            // 标准 DLNA 控制点会 POST SOAP 到这里；云视听的做法是原样回显
            path == AV_TRANSPORT_ACTION_PATH ->
                writeResponse(
                    output,
                    "200 OK",
                    XML_CONTENT_TYPE,
                    request.body.toByteArray(StandardCharsets.UTF_8),
                )

            else -> writeResponse(output, "404 Not Found", TEXT_CONTENT_TYPE, null)
        }
    }

    private fun handleSetup(
        request: CastRequest,
        input: InputStream,
        output: OutputStream,
    ) {
        val sessionHeader = request.headers[SESSION_HEADER]
        if (sessionHeader.isNullOrEmpty()) {
            logger.debug { "SETUP without a Session header" }
            writeResponse(output, "400 Bad Request", TEXT_CONTENT_TYPE, "No setup".toByteArray(StandardCharsets.UTF_8))
            return
        }
        val head =
            buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Session: ").append(sessionHeader).append("\r\n")
                append("NvaVersion: 1\r\n")
                append("Connection: Keep-Alive\r\n")
                append("UUID: ").append(uuid).append("\r\n")
                append("User-Agent: ").append(CAST_SETUP_USER_AGENT).append("\r\n")
                append("\r\n")
            }
        output.write(head.toByteArray(StandardCharsets.ISO_8859_1))
        // 应答正文固定是这三个字节，没有 Content-Length；之后连接上就只有 NVA 帧了
        output.write(SETUP_BODY)
        output.flush()

        val writer = NvaFrameWriter(output)
        val session = CastSession(writer)
        synchronized(sessionsLock) {
            sessions.add(session)
            _sessionCount.value = sessions.size
        }
        logger.info { "NVA session connected" }
        val reader = NvaFrameReader(input)
        try {
            while (true) {
                val frame = reader.readFrame()
                writer.sync(frame.version)
                if (frame.isPing) continue
                if (!frame.isCommand) continue
                try {
                    onFrame(session, frame)
                } catch (error: Exception) {
                    // 一条命令处理失败不能把整条连接带塌：记日志，等下一帧
                    logger.warn(error) { "Cast command ${frame.action} failed" }
                }
            }
        } catch (error: EOFException) {
            logger.debug { "NVA session closed by peer" }
        } catch (error: IOException) {
            logger.debug { "NVA session ended: $error" }
        } finally {
            synchronized(sessionsLock) {
                sessions.remove(session)
                _sessionCount.value = sessions.size
            }
            logger.info { "NVA session disconnected" }
        }
    }

    private fun readRequest(input: InputStream): CastRequest? {
        val requestLine = readLine(input) ?: return null
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null
        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: return null
            if (line.isEmpty()) break
            val index = line.indexOf(':')
            if (index <= 0) continue
            headers[line.substring(0, index).trim().lowercase()] = line.substring(index + 1).trim()
            if (headers.size > MAX_HEADERS) throw IOException("too many headers")
        }
        val length = headers[CONTENT_LENGTH_HEADER]?.toIntOrNull() ?: 0
        if (length < 0 || length > MAX_BODY_LENGTH) throw IOException("body length out of range: $length")
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val count = input.read(body, read, length - read)
            if (count < 0) throw EOFException("body truncated")
            read += count
        }
        return CastRequest(
            method = parts[0],
            path = parts[1],
            headers = headers,
            body = String(body, StandardCharsets.UTF_8),
        )
    }

    private fun readLine(input: InputStream): String? {
        val buffer = java.io.ByteArrayOutputStream()
        while (true) {
            val byte = input.read()
            if (byte <
                0
            ) {
                return if (buffer.size() == 0) null else String(buffer.toByteArray(), StandardCharsets.ISO_8859_1)
            }
            if (byte == '\n'.code) break
            if (byte == '\r'.code) continue
            buffer.write(byte)
            if (buffer.size() > MAX_LINE_LENGTH) throw IOException("header line too long")
        }
        return String(buffer.toByteArray(), StandardCharsets.ISO_8859_1)
    }

    private fun writeResponse(
        output: OutputStream,
        status: String,
        contentType: String,
        body: ByteArray?,
    ) {
        val head =
            buildString {
                append("HTTP/1.1 ").append(status).append("\r\n")
                append("SERVER: ").append(CAST_SERVER_NAME).append("\r\n")
                append("Content-Type: ").append(contentType).append("\r\n")
                if (body != null) append("Content-Length: ").append(body.size).append("\r\n")
                append("Connection: close\r\n")
                append("\r\n")
            }
        output.write(head.toByteArray(StandardCharsets.ISO_8859_1))
        if (body != null) output.write(body)
        output.flush()
    }

    private fun Socket.closeQuietly() {
        runCatching { close() }
    }

    private class CastRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String,
    )

    companion object {
        /** NVA 长连接的握手方法（HTTP 扩展方法，不是标准动词）。 */
        const val SETUP_METHOD = "SETUP"

        /** 握手必须带的头，值是手机端生成的会话标识，应答原样带回。 */
        const val SESSION_HEADER = "session"

        /** 握手应答的正文。 */
        private val SETUP_BODY = "NVA".toByteArray(StandardCharsets.US_ASCII)

        private const val DEVICE_DESCRIPTION_PATH = "/description.xml"
        private const val NIRVANA_CONTROL_PATH = "/dlna/NirvanaControl.xml"
        private const val AV_TRANSPORT_PATH = "/dlna/AVTransport.xml"
        private const val AV_TRANSPORT_ACTION_PATH = "/AVTransport/action"
        private const val AV_TRANSPORT_EVENT_PATH = "/AVTransport/event"
        private const val CONTENT_LENGTH_HEADER = "content-length"
        private const val XML_CONTENT_TYPE = "text/xml; charset=\"utf-8\""
        private const val TEXT_CONTENT_TYPE = "text/plain"
        private const val BACKLOG = 8
        private const val MAX_HEADERS = 100
        private const val MAX_LINE_LENGTH = 8 * 1024
        private const val MAX_BODY_LENGTH = 1024 * 1024
    }
}
