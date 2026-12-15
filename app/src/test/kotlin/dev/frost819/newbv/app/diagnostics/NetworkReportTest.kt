package dev.frost819.newbv.app.diagnostics

import com.google.common.truth.Truth.assertThat
import com.sun.net.httpserver.HttpServer
import okhttp3.OkHttpClient
import okhttp3.Protocol
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.Proxy

/**
 * [NetworkReport] 与 [NetworkProber] 的单元测试。
 *
 * 探测用本机起的 HTTP 服务验证成功路径，用回环地址上必然拒绝连接的端口验证失败路径；
 * 不访问外网。
 */
class NetworkReportTest {
    private lateinit var server: HttpServer
    private var port: Int = 0

    /** 不走系统代理：开发机上的全局代理会把解析不了的域名也回成 502，干扰失败路径的断言。 */
    private val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()

    @BeforeEach
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/ok") { exchange ->
            exchange.sendResponseHeaders(200, 2)
            exchange.responseBody.use { it.write("ok".toByteArray()) }
        }
        server.createContext("/missing") { exchange ->
            exchange.sendResponseHeaders(404, -1)
            exchange.close()
        }
        server.start()
        port = server.address.port
    }

    @AfterEach
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun `probe records dns, status and protocol for a reachable host`() {
        val result =
            NetworkProber(
                timeoutMillis = 3_000,
            ).probe(client, ProbeTarget("local", "http://localhost:$port/missing"))

        assertThat(result.status).isEqualTo(404)
        assertThat(result.protocol).isEqualTo(Protocol.HTTP_1_1.name)
        assertThat(result.dnsMillis).isNotNull()
        assertThat(result.addresses).isNotEmpty()
        assertThat(result.tlsVersion).isNull()
        assertThat(result.error).isNull()
        assertThat(result.elapsedMillis).isAtLeast(0)
    }

    @Test
    fun `probe reports a connection failure instead of throwing`() {
        val result = NetworkProber(timeoutMillis = 1_000).probe(client, ProbeTarget("closed", "http://127.0.0.1:1/"))

        assertThat(result.status).isNull()
        assertThat(result.error).contains("http:")
        assertThat(result.dnsMillis).isNotNull()
    }

    @Test
    fun `probe reports an unresolvable host in the dns step and still tries the request`() {
        val result =
            NetworkProber(
                timeoutMillis = 3_000,
            ).probe(client, ProbeTarget("bad", "http://nonexistent.invalid/"))

        assertThat(result.dnsMillis).isNull()
        assertThat(result.addresses).isEmpty()
        assertThat(result.error).contains("dns:")
        assertThat(result.status).isNull()
    }

    @Test
    fun `format prints the link summary and one block per probe`() {
        val results =
            listOf(
                HttpProbeResult(
                    "ok",
                    "https://a.test/",
                    12,
                    listOf("1.2.3.4"),
                    200,
                    "h2",
                    "TLS_1_3",
                    "TLS_AES_128_GCM_SHA256",
                    345,
                    null,
                ),
                HttpProbeResult(
                    "bad",
                    "https://b.test/",
                    null,
                    emptyList(),
                    null,
                    null,
                    null,
                    null,
                    8_001,
                    "dns: UnknownHost | http: failed",
                ),
            )

        val report = NetworkReport.format("Active network: wifi\nDNS servers   : 192.168.1.1", results)

        assertThat(report).contains("======== Link ========")
        assertThat(report).contains("Active network: wifi")
        assertThat(report).contains("ok  https://a.test/")
        assertThat(report).contains("dns      : 12 ms -> 1.2.3.4")
        assertThat(report).contains("http     : 200 h2")
        assertThat(report).contains("tls      : TLS_1_3 / TLS_AES_128_GCM_SHA256")
        assertThat(report).contains("bad  https://b.test/")
        assertThat(report).contains("dns      : failed")
        assertThat(report).contains("http     : - -")
        assertThat(report).contains("error    : dns: UnknownHost | http: failed")
    }
}
