package dev.frost819.newbv.biliapi.http

import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorBlockServer
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorCategory
import dev.frost819.newbv.biliapi.http.entity.sponsor.SponsorSegmentsParser
import dev.frost819.newbv.biliapi.http.util.useSharedBiliClient
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.compression.ContentEncoding
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.core.readText
import io.ktor.utils.io.readRemaining
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.IOException

/** 社区节点返回了 200 / 404 之外的状态码。 */
class SponsorBlockHttpException(
    val statusCode: Int,
) : IOException("SponsorBlock server returned HTTP $statusCode")

/**
 * 空降助手社区节点的接口（`GET /api/skipSegments`），只有查询。
 *
 * 这不是 B 站的接口，所以是一个独立的客户端，和 [BiliHttpApi] 什么都不共用：
 * 不装冒充 B 站客户端的 UA 插件、不签名，也没有任何地方会往请求里放 Cookie 或 access_token。
 * 请求头按节点约定带上客户端名（`Origin`）和版本（`x-ext-version`、`User-Agent`），节点运营者靠它们认来源。
 *
 * 不自动重试：节点是别人架的，偶发失败就当这个视频没有分段，不为它多打两次请求。
 * 被限流（429）时同样不重试，由调用方按失败处理。
 */
object SponsorBlockHttpApi {
    private const val REQUEST_TIMEOUT_MS = 5_000L
    private const val CLIENT_NAME = "newBV"

    private val json = Json

    /**
     * 应用自己的版本号，随请求头报给节点。bili-api 是纯 JVM 模块，不知道应用的版本，由 app 启动时填。
     */
    @Volatile
    var clientVersion: String = "unknown"

    /** HttpClient 只创建一次，理由同 [BiliHttpApi]：建两个的话输家的连接池会一直留着。 */
    private val clientDelegate = lazy { createClient() }

    /** 测试可以换上 MockEngine 的客户端；不用时为 null。 */
    internal var clientForTest: HttpClient? = null

    private val client: HttpClient
        get() = clientForTest ?: clientDelegate.value

    private fun createClient(): HttpClient =
        HttpClient(OkHttp) {
            // 复用全进程共享的连接池和线程池，理由见 BiliOkHttpClient
            engine {
                useSharedBiliClient()
            }
            commonConfig()
        }

    /** 给测试用的客户端：请求头、超时这些配置和真的一样，只把网络引擎换成假的。 */
    internal fun createClientForTest(engine: HttpClientEngine): HttpClient =
        HttpClient(engine) {
            commonConfig()
        }

    private fun HttpClientConfig<*>.commonConfig() {
        install(ContentEncoding) {
            deflate(1.0F)
            gzip(0.9F)
        }
        install(HttpTimeout) {
            requestTimeoutMillis = REQUEST_TIMEOUT_MS
            socketTimeoutMillis = REQUEST_TIMEOUT_MS
        }
        defaultRequest {
            header(HttpHeaders.UserAgent, "$CLIENT_NAME/$clientVersion")
            header(HttpHeaders.Origin, CLIENT_NAME)
            header("x-ext-version", clientVersion)
        }
    }

    /**
     * 查询一个分 P 的社区分段。
     *
     * 只负责发请求和看状态码，解析在 [SponsorSegmentsParser]。
     *
     * @param server 问哪个节点
     * @param bvid 视频 BV 号
     * @param cid 分 P 号；分段按分 P 记，多 P 视频不能拿别的 P 的分段
     * @param categories 要哪些类别；为空时不发请求
     * @return 响应体原文；节点回答「没有」（404）时为 null
     * @throws SponsorBlockHttpException 节点返回了 200 / 404 之外的状态码（含限流 429）
     * @throws IOException 连接失败、超时等网络错误
     * @throws kotlinx.coroutines.CancellationException 协程被取消时原样抛出
     */
    suspend fun getSkipSegments(
        server: SponsorBlockServer,
        bvid: String,
        cid: Long,
        categories: Collection<SponsorCategory>,
    ): String? {
        require(categories.isNotEmpty()) { "categories must not be empty" }
        val response =
            client.get("${server.baseUrl}/skipSegments") {
                parameter("videoID", bvid)
                parameter("cid", cid)
                parameter(
                    "categories",
                    json.encodeToString(ListSerializer(String.serializer()), categories.map { it.code }),
                )
            }
        return when (response.status) {
            HttpStatusCode.OK -> readBody(response)
            HttpStatusCode.NotFound -> null
            else -> throw SponsorBlockHttpException(response.status.value)
        }
    }

    /**
     * 读响应体，最多读到 [SponsorSegmentsParser.MAX_BODY_LENGTH] 再多一个字符。
     *
     * 正常响应只有几百字节到几十 KB；超长的要么不正常、要么是恶意答复，不整段读进内存，
     * 截断之后解析那边一看超长就不看了。
     */
    private suspend fun readBody(response: HttpResponse): String {
        val packet = response.bodyAsChannel().readRemaining(SponsorSegmentsParser.MAX_BODY_LENGTH + 1L)
        return packet.readText()
    }
}
