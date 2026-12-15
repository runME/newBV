package dev.frost819.newbv.biliapi.http

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorBlockServer
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorCategory
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * [SponsorBlockHttpApi] 的单元测试。
 *
 * 用 Ktor 的 MockEngine 截下请求：看它问的是哪个地址、带了哪些请求头、**没带哪些**，再看各种状态码的落点。
 * 不访问真实网络。
 */
class SponsorBlockHttpApiTest {
    private val requests = mutableListOf<HttpRequestData>()

    /** 节点这一次回答的状态码，每个用例开头都是 200。 */
    private var status = HttpStatusCode.OK

    @BeforeEach
    fun setUp() {
        status = HttpStatusCode.OK
        // 走真实的那套客户端配置（默认请求头在那里），只把引擎换成假的
        SponsorBlockHttpApi.clientForTest =
            SponsorBlockHttpApi.createClientForTest(
                MockEngine { answer(it, status) },
            )
        SponsorBlockHttpApi.clientVersion = "1.2.3-test"
    }

    @AfterEach
    fun tearDown() {
        SponsorBlockHttpApi.clientForTest = null
        SponsorBlockHttpApi.clientVersion = "unknown"
    }

    /** 节点的应答：状态码 [status]、正文 [BODY]；顺手把请求记下来。 */
    private fun MockRequestHandleScope.answer(
        request: HttpRequestData,
        status: HttpStatusCode,
    ): HttpResponseData {
        requests += request
        return respond(
            content = BODY,
            status = status,
            headers = headersOf(HttpHeaders.ContentType, "application/json"),
        )
    }

    private fun get(
        server: SponsorBlockServer = SponsorBlockServer.Primary,
        categories: Collection<SponsorCategory> = setOf(SponsorCategory.Sponsor, SponsorCategory.Intro),
    ): String? =
        runBlocking {
            SponsorBlockHttpApi.getSkipSegments(
                server = server,
                bvid = "BV1oK411q7mp",
                cid = 934994900L,
                categories = categories,
            )
        }

    @Test
    fun `asks the node for the video part and categories`() {
        get()

        val request = requests.single()
        assertThat(request.method).isEqualTo(HttpMethod.Get)
        assertThat(request.url.protocol.name).isEqualTo("https")
        assertThat(request.url.host).isEqualTo("bsb.prts.cc")
        assertThat(request.url.encodedPath).isEqualTo("/api/skipSegments")
        assertThat(request.url.parameters["videoID"]).isEqualTo("BV1oK411q7mp")
        assertThat(request.url.parameters["cid"]).isEqualTo("934994900")
        assertThat(request.url.parameters["categories"]).isEqualTo("""["sponsor","intro"]""")
    }

    @Test
    fun `the backup node has its own address`() {
        get(server = SponsorBlockServer.Backup)

        assertThat(requests.single().url.host).isEqualTo("bsb.mugendaimewtype.com")
        assertThat(requests.single().url.encodedPath).isEqualTo("/api/skipSegments")
    }

    @Test
    fun `identifies itself to the node`() {
        get()

        val headers = requests.single().headers

        assertThat(headers[HttpHeaders.UserAgent]).isEqualTo("newBV/1.2.3-test")
        assertThat(headers[HttpHeaders.Origin]).isEqualTo("newBV")
        assertThat(headers["x-ext-version"]).isEqualTo("1.2.3-test")
    }

    @Test
    fun `never sends bilibili credentials or the bilibili client user agent`() {
        get(server = SponsorBlockServer.Primary)
        get(server = SponsorBlockServer.Backup)

        requests.forEach { request ->
            val headerNames = request.headers.names()
            assertThat(headerNames).doesNotContain(HttpHeaders.Cookie)
            assertThat(headerNames).doesNotContain(HttpHeaders.Authorization)
            assertThat(request.headers[HttpHeaders.UserAgent]).doesNotContain("BiliDroid")
            assertThat(request.headers[HttpHeaders.UserAgent]).doesNotContain("Chrome")
        }
    }

    @Test
    fun `nothing is sent when no category is wanted`() {
        assertThrows<IllegalArgumentException> { get(categories = emptySet()) }

        assertThat(requests).isEmpty()
    }

    @Test
    fun `200 hands back the body text`() {
        assertThat(get()).isEqualTo(BODY)
    }

    @Test
    fun `404 means the node has nothing and is not an error`() {
        status = HttpStatusCode.NotFound

        assertThat(get()).isNull()
    }

    @Test
    fun `other status codes are reported as errors with the code`() {
        val statuses =
            listOf(HttpStatusCode.TooManyRequests, HttpStatusCode.InternalServerError, HttpStatusCode.Forbidden)

        statuses.forEach { code ->
            status = code
            requests.clear()

            val error = assertThrows<SponsorBlockHttpException> { get() }

            assertThat(error.statusCode).isEqualTo(code.value)
            assertThat(error.message).contains(code.value.toString())
            assertThat(requests).hasSize(1)
        }
    }

    private companion object {
        const val BODY =
            """[{"UUID":"a","actionType":"skip","category":"sponsor",""" +
                """"cid":"934994900","segment":[1,2],"votes":1}]"""
    }
}
