package dev.frost819.newbv.biliapi.http

import com.google.common.truth.Truth.assertThat
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream

/**
 * [BiliHttpApi.downloadAsStream] 的流式行为。
 *
 * 弹幕蒙版动辄几十 MB，靠边读边解析省内存。Ktor 普通的 `get()` 在返回前会把整个响应体读进内存，
 * 这里钉住「第一段到了就能读，不必等整个文件下完」，以及「消费者提前离场时连接会被释放」。
 *
 * 读流不能用 `readNBytes` / `readBytes`：Ktor 3.1.3 的 `toInputStream()` 在长度为 0 时照样阻塞等数据
 * （违反 `InputStream` 契约），而 `readNBytes` 每读完一块都会调一次 `read(buf, n, 0)`，
 * 生产者一暂停就卡死；`withTimeout` 也打断不了阻塞读。蒙版解析走的 okio 不会传 0，不受影响。
 */
class BiliHttpApiDownloadTest {
    private val firstChunk = ByteArray(64 * 1024) { 1 }
    private val rest = ByteArray(1024) { 2 }

    @AfterEach
    fun tearDown() {
        BiliHttpApi.clientForTest = null
    }

    @Test
    @Timeout(60)
    fun `downloadAsStream delivers bytes before the whole body has arrived`() {
        // Given: 服务端先发一段，剩下的等我们放行才发
        val bodyReleased = CompletableDeferred<Unit>()
        val fixture = installClient(bodyReleased)

        try {
            runBlocking {
                // When: 整段缓冲的话会卡在等 body 读完，这里直接超时
                val tail =
                    withTimeout(5_000) {
                        withContext(Dispatchers.IO) {
                            BiliHttpApi.downloadAsStream(MASK_URL) { stream ->
                                // Then: 第一段已经可读
                                assertThat(stream.readExactly(firstChunk.size)).isEqualTo(firstChunk)

                                bodyReleased.complete(Unit)
                                stream.readToEnd()
                            }
                        }
                    }
                assertThat(tail).isEqualTo(rest)
            }
        } finally {
            fixture.cleanup()
        }
    }

    @Test
    @Timeout(60)
    fun `downloadAsStream returns even if the consumer stops reading before the body ends`() {
        // Given: 服务端只发了第一段，剩下的永远不发
        val neverReleased = CompletableDeferred<Unit>()
        val fixture = installClient(neverReleased)

        try {
            runBlocking {
                // When: 消费者读完第一段就走，不关流也不读完
                val head =
                    withTimeout(5_000) {
                        withContext(Dispatchers.IO) {
                            BiliHttpApi.downloadAsStream(MASK_URL) { stream -> stream.readExactly(firstChunk.size) }
                        }
                    }

                // Then: 调用随消费者一起返回，不会被没读完的响应体拖住
                assertThat(head).isEqualTo(firstChunk)
            }
        } finally {
            fixture.cleanup()
        }
    }

    /**
     * 装上 MockEngine 客户端：响应体先给 [firstChunk]，等 [bodyReleased] 放行后再给 [rest]。
     *
     * 写完首段要显式 flush：`writer(...)` 的 `autoFlush` 参数在 Ktor 3.1.3 里被忽略，
     * 不 flush 的话数据留在写缓冲里，读端根本看不到「第一段已经到了」。
     */
    private fun installClient(bodyReleased: CompletableDeferred<Unit>): Fixture {
        val producerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val bodyChannel =
            producerScope
                .writer {
                    channel.writeFully(firstChunk)
                    channel.flush()
                    bodyReleased.await()
                    channel.writeFully(rest)
                    channel.flushAndClose()
                }.channel
        val engine =
            MockEngine {
                respond(
                    content = bodyChannel,
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/octet-stream"),
                )
            }
        val client = HttpClient(engine)
        BiliHttpApi.clientForTest = client
        return Fixture(producerScope, client)
    }

    private class Fixture(
        private val producerScope: CoroutineScope,
        private val client: HttpClient,
    ) {
        fun cleanup() {
            producerScope.cancel()
            client.close()
        }
    }

    /** 读完恰好 [count] 字节；流提前结束则抛 [EOFException]。长度始终大于 0，绕开 `read(b, off, 0)` 的阻塞。 */
    private fun InputStream.readExactly(count: Int): ByteArray {
        val out = ByteArray(count)
        var got = 0
        while (got < count) {
            val n = read(out, got, count - got)
            if (n < 0) throw EOFException("stream ended after $got of $count bytes")
            got += n
        }
        return out
    }

    /** 一直读到流结束。 */
    private fun InputStream.readToEnd(): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = read(buffer, 0, buffer.size)
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private companion object {
        const val MASK_URL = "https://example.com/mask.xml"
    }
}
