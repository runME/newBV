package dev.frost819.newbv.app.network.cast

import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.DataInputStream
import java.net.Socket
import java.nio.charset.StandardCharsets

/**
 * 接收端 HTTP 服务的单元测试：在回环地址上起真实的服务，用裸 socket 走一遍协议。
 *
 * NVA 长连接的帧在这里也一起验：手机端发命令 → 服务端应答；服务端上报 → 手机端收到。
 */
class CastHttpServerTest {
    private val bus = CastCommandBus()
    private val xml =
        CastXml { name ->
            when (name) {
                CastXml.DEVICE_DESCRIPTION_FILE ->
                    "<root><UDN>uuid:{{UUID}}</UDN><friendlyName>{{NAME}}</friendlyName></root>"
                        .toByteArray()
                CastXml.NIRVANA_CONTROL_FILE -> "<nirvana/>".toByteArray()
                else -> "<avtransport/>".toByteArray()
            }
        }
    private val server =
        CastHttpServer(xml = xml, uuid = "UUID1", friendlyName = "TV", port = 0) { session, frame ->
            CastFrameHandler(bus).handle(session, frame)
        }
    private val client = mutableListOf<Socket>()

    @BeforeEach
    fun startServer() {
        assertThat(server.start()).isTrue()
    }

    @AfterEach
    fun stopServer() {
        client.forEach { runCatching { it.close() } }
        server.stop()
    }

    private fun connect(): Socket =
        Socket("127.0.0.1", server.boundPort ?: error("port")).also {
            it.soTimeout = 5_000
            client.add(it)
        }

    private fun request(
        method: String,
        path: String,
        headers: Map<String, String> = emptyMap(),
        body: String = "",
    ): Socket {
        val socket = connect()
        val text =
            buildString {
                append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
                append("Host: 127.0.0.1\r\n")
                if (body.isNotEmpty()) {
                    append(
                        "Content-Length: ",
                    ).append(body.toByteArray(StandardCharsets.UTF_8).size).append("\r\n")
                }
                headers.forEach { (name, value) -> append(name).append(": ").append(value).append("\r\n") }
                append("\r\n")
            }
        socket.getOutputStream().write(text.toByteArray(StandardCharsets.ISO_8859_1))
        if (body.isNotEmpty()) socket.getOutputStream().write(body.toByteArray(StandardCharsets.UTF_8))
        socket.getOutputStream().flush()
        return socket
    }

    /** 读状态行 + 头，直到空行（按字节读，`DataInputStream.readLine` 已废弃）。 */
    private fun readHead(input: DataInputStream): List<String> {
        val lines = mutableListOf<String>()
        while (true) {
            val line = readCrLfLine(input) ?: break
            if (line.isEmpty()) break
            lines.add(line)
        }
        return lines
    }

    private fun readCrLfLine(input: DataInputStream): String? {
        val buffer = java.io.ByteArrayOutputStream()
        while (true) {
            val byte = input.read()
            if (byte <
                0
            ) {
                return if (buffer.size() == 0) null else String(buffer.toByteArray(), StandardCharsets.ISO_8859_1)
            }
            if (byte == '\n'.code) return String(buffer.toByteArray(), StandardCharsets.ISO_8859_1)
            if (byte == '\r'.code) continue
            buffer.write(byte)
        }
    }

    @Test
    fun `serves the device description and the scpd files`() {
        for (path in listOf("/description.xml", "/dlna/NirvanaControl.xml", "/dlna/AVTransport.xml")) {
            val socket = request("GET", path)
            val input = DataInputStream(socket.getInputStream())
            val head = readHead(input)

            assertThat(head.first()).isEqualTo("HTTP/1.1 200 OK")
            val length = head.first { it.startsWith("Content-Length:") }.substringAfter(": ").toInt()
            val body = ByteArray(length)
            input.readFully(body)
            when (path) {
                "/description.xml" -> {
                    assertThat(
                        String(body, StandardCharsets.UTF_8),
                    ).isEqualTo("<root><UDN>uuid:UUID1</UDN><friendlyName>TV</friendlyName></root>")
                }
                "/dlna/NirvanaControl.xml" -> assertThat(String(body)).isEqualTo("<nirvana/>")
                else -> assertThat(String(body)).isEqualTo("<avtransport/>")
            }
            assertThat(head.any { it.equals("Connection: close", ignoreCase = true) }).isTrue()
        }
    }

    @Test
    fun `unknown paths are 404 and the event endpoint is 500`() {
        val missing = readHead(DataInputStream(request("GET", "/nope.xml").getInputStream()))
        assertThat(missing.first()).isEqualTo("HTTP/1.1 404 Not Found")

        val event = readHead(DataInputStream(request("SUBSCRIBE", "/AVTransport/event").getInputStream()))
        assertThat(event.first()).isEqualTo("HTTP/1.1 500 Internal Server Error")
    }

    @Test
    fun `av transport actions echo the request body`() {
        val soap = "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><body/></s:Envelope>"
        val socket = request("POST", "/AVTransport/action", headers = mapOf("SOAPAction" to "x"), body = soap)
        val input = DataInputStream(socket.getInputStream())
        val head = readHead(input)

        assertThat(head.first()).isEqualTo("HTTP/1.1 200 OK")
        val length = head.first { it.startsWith("Content-Length:") }.substringAfter(": ").toInt()
        val body = ByteArray(length)
        input.readFully(body)
        assertThat(String(body, StandardCharsets.UTF_8)).isEqualTo(soap)
    }

    @Test
    fun `setup without a session header is rejected`() {
        val head = readHead(DataInputStream(request("SETUP", "/projection").getInputStream()))

        assertThat(head.first()).isEqualTo("HTTP/1.1 400 Bad Request")
    }

    @Test
    fun `nva session answers commands and receives broadcasts`() =
        runBlocking {
            val socket = request("SETUP", "/projection", headers = mapOf("Session" to "phone-1", "NvaVersion" to "1"))
            val input = DataInputStream(socket.getInputStream())
            val head = readHead(input)
            assertThat(head.first()).isEqualTo("HTTP/1.1 200 OK")
            assertThat(head).contains("Session: phone-1")
            assertThat(head).contains("NvaVersion: 1")
            assertThat(head).contains("UUID: UUID1")
            assertThat(head).contains("User-Agent: $CAST_SETUP_USER_AGENT")
            val magic = ByteArray(3)
            input.readFully(magic)
            assertThat(String(magic, StandardCharsets.US_ASCII)).isEqualTo("NVA")
            awaitSessionCount(1)

            // 手机端：Pause（只有 action 与空正文），版本号 41 —— 应答是空帧，版本号跟着 41 走。
            // 先订阅总线再发：没有订阅者时指令直接丢弃
            bus.commands.test {
                socket.writeFrame(phoneCommand("Pause", "{}", version = 41))
                val reply = input.readFrame()
                assertThat(reply.type).isEqualTo(0xC0)
                assertThat(reply.paramCount).isEqualTo(0)
                assertThat(reply.version).isEqualTo(42)
                assertThat(awaitItem()).isEqualTo(CastCommand.Pause)
            }

            // GetVolume 应回一个带正文的应答
            socket.writeFrame(phoneCommand("GetVolume", "{}", version = 50))
            val volume = input.readFrame()
            assertThat(volume.type).isEqualTo(0xC0)
            assertThat(volume.paramBody).isEqualTo("""{"volume":30}""")
            assertThat(volume.version).isEqualTo(51)

            // 心跳：不应答，下一条命令照常
            socket.writeFrame(ping(version = 60))
            socket.writeFrame(phoneCommand("Seek", """{"seekTs":90}""", version = 60))
            val seekReply = input.readFrame()
            assertThat(seekReply.type).isEqualTo(0xC0)
            assertThat(seekReply.paramCount).isEqualTo(0)
            assertThat(seekReply.version).isEqualTo(61)

            // 电视端主动上报
            server.broadcast("OnPlayState", """{"playState":4}""")
            val report = input.readFrame()
            assertThat(report.type).isEqualTo(0xE0)
            assertThat(report.paramCount).isEqualTo(3)
            assertThat(report.action).isEqualTo("OnPlayState")
            assertThat(report.paramBody).isEqualTo("""{"playState":4}""")

            socket.close()
            awaitSessionCount(0)
        }

    @Test
    fun `a malformed frame closes the session and other sessions keep working`() =
        runBlocking {
            val bad = request("SETUP", "/projection", headers = mapOf("Session" to "bad"))
            val good = request("SETUP", "/projection", headers = mapOf("Session" to "good"))
            val goodInput = DataInputStream(good.getInputStream())
            readHead(goodInput)
            goodInput.readFully(ByteArray(3))
            awaitSessionCount(2)

            // 声明正文长度为负数：坏帧，服务端应断开这条连接
            bad.getOutputStream().write(
                byteArrayOf(0xE0.toByte(), 3, 0, 0, 0, 1, 1, 7) + "dnammoC".toByteArray() + byteArrayOf(4) +
                    "Play".toByteArray() +
                    byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()),
            )
            bad.getOutputStream().flush()

            awaitSessionCount(1)
            good.writeFrame(phoneCommand("Resume", "{}", version = 1))
            assertThat(goodInput.readFrame().type).isEqualTo(0xC0)
        }

    @Test
    fun `stop disconnects every client`() {
        val socket = request("SETUP", "/projection", headers = mapOf("Session" to "s"))
        val input = DataInputStream(socket.getInputStream())
        readHead(input)
        input.readFully(ByteArray(3))

        server.stop()

        assertThat(server.isRunning).isFalse()
        assertThat(runCatching { input.read() }.getOrDefault(-1)).isEqualTo(-1)
    }

    private suspend fun awaitSessionCount(expected: Int) {
        withTimeout(5_000L) {
            while (server.sessionCount.value != expected) delay(20L)
        }
    }

    /** 手机端的命令帧：整数大端，command 倒序。 */
    private fun Socket.writeFrame(bytes: ByteArray) {
        getOutputStream().write(bytes)
        getOutputStream().flush()
    }

    private fun phoneCommand(
        action: String,
        body: String,
        version: Int,
    ): ByteArray {
        val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
        val out = java.io.ByteArrayOutputStream()
        val data = java.io.DataOutputStream(out)
        data.writeByte(0xE0)
        data.writeByte(3)
        data.writeInt(version)
        data.writeByte(0x01)
        data.writeByte(7)
        data.write("dnammoC".toByteArray(StandardCharsets.US_ASCII))
        data.writeByte(action.length)
        data.write(action.toByteArray(StandardCharsets.US_ASCII))
        data.writeInt(bodyBytes.size)
        data.write(bodyBytes)
        data.flush()
        return out.toByteArray()
    }

    private fun ping(version: Int): ByteArray =
        byteArrayOf(
            0xE4.toByte(),
            0,
            (version ushr 24).toByte(),
            (version ushr 16).toByte(),
            (version ushr 8).toByte(),
            version.toByte(),
        )

    private data class TvFrame(
        val type: Int,
        val paramCount: Int,
        val version: Int,
        val action: String,
        val body: String,
    ) {
        val paramBody: String get() = body
    }

    /** 读电视端发来的一帧（应答或上报）。 */
    private fun DataInputStream.readFrame(): TvFrame {
        val type = readUnsignedByte()
        val paramCount = readUnsignedByte()
        val version = readInt()
        var action = ""
        var body = ""
        if (type == 0xE0) {
            skip(1 + 1 + 7) // 0x01、长度、倒序的 "Command"
            val actionLength = readUnsignedByte()
            action = String(ByteArray(actionLength).also { readFully(it) }, StandardCharsets.US_ASCII)
        }
        if (paramCount == 3 || (type == 0xC0 && paramCount == 1)) {
            val length = readInt()
            body = String(ByteArray(length).also { readFully(it) }, StandardCharsets.UTF_8)
        }
        return TvFrame(type, paramCount, version, action, body)
    }
}
