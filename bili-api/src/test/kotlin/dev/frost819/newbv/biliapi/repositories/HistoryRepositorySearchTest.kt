package dev.frost819.newbv.biliapi.repositories

import bilibili.app.interfaces.v1.HistoryGrpcKt
import bilibili.app.interfaces.v1.SearchReply
import bilibili.app.interfaces.v1.SearchReq
import bilibili.app.interfaces.v1.cardUGC
import bilibili.app.interfaces.v1.cursorItem
import bilibili.app.interfaces.v1.searchReply
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.biliapi.entity.ApiType
import dev.frost819.newbv.biliapi.entity.user.HistoryItemType
import dev.frost819.newbv.biliapi.http.BiliHttpApi
import dev.frost819.newbv.biliapi.http.entity.AuthFailureException
import dev.frost819.newbv.biliapi.http.entity.BiliResponse
import dev.frost819.newbv.biliapi.http.entity.RiskControlException
import io.grpc.BindableService
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * [HistoryRepository.searchHistories] 的单元测试。
 *
 * Web 路径用 MockK 模拟 [BiliHttpApi]；App 路径起一个进程内的假 gRPC 服务
 * （`History/Search`），核对发出去的请求和回来的条目。不依赖真实网络。
 */
class HistoryRepositorySearchTest {
    private lateinit var repository: HistoryRepository
    private lateinit var authRepository: AuthRepository
    private lateinit var channelRepository: ChannelRepository

    private val json = Json { ignoreUnknownKeys = true }

    @BeforeEach
    fun setUp() {
        mockkObject(BiliHttpApi)
        authRepository = AuthRepository()
        authRepository.sessionData = "test-sessdata"
        channelRepository = ChannelRepository()
        repository = HistoryRepository(authRepository, channelRepository)
    }

    @AfterEach
    fun tearDown() {
        unmockkObject(BiliHttpApi)
    }

    private fun dataOf(list: String): JsonElement = json.parseToJsonElement("""{"list":[$list]}""")

    private val archive =
        """{"kid":"5","title":"搜索到的视频","cover":"//i0.hdslb.com/c.jpg","author_name":"UP","author_mid":42,""" +
            """"duration":300,"progress":120,"history":{"oid":170001,"business":"archive","bvid":"BV1","cid":9}}"""

    @Test
    fun `Web maps the entries and keeps the page going while the server returns rows`() =
        runTest {
            coEvery { BiliHttpApi.searchHistories(any(), any(), any()) } returns
                BiliResponse(code = 0, message = "0", data = dataOf(archive))

            val page = repository.searchHistories("关键词", pageNumber = 2, preferApiType = ApiType.Web)

            coVerify { BiliHttpApi.searchHistories("关键词", 2, 20) }
            assertThat(page.hasMore).isTrue()
            val item = page.items.single()
            assertThat(item.oid).isEqualTo(170001L)
            assertThat(item.title).isEqualTo("搜索到的视频")
            assertThat(item.bvid).isEqualTo("BV1")
            assertThat(item.cid).isEqualTo(9L)
            assertThat(item.author).isEqualTo("UP")
            assertThat(item.mid).isEqualTo(42L)
            assertThat(item.cover).isEqualTo("https://i0.hdslb.com/c.jpg")
            assertThat(item.duration).isEqualTo(300)
            assertThat(item.progress).isEqualTo(120)
            assertThat(item.type).isEqualTo(HistoryItemType.Archive)
        }

    @Test
    fun `Web ends paging on a null list and on an empty one`() =
        runTest {
            for (data in listOf(null, json.parseToJsonElement("""{"list":null}"""), dataOf(""))) {
                coEvery { BiliHttpApi.searchHistories(any(), any(), any()) } returns
                    BiliResponse(code = 0, message = "0", data = data)

                val page = repository.searchHistories("没有的", pageNumber = 1, preferApiType = ApiType.Web)

                assertThat(page.items).isEmpty()
                assertThat(page.hasMore).isFalse()
            }
        }

    @Test
    fun `Web keeps paging past a page that only has entries the app cannot show`() =
        runTest {
            val live =
                """{"kid":9,"title":"直播间","history":{"oid":9,"business":"live","bvid":"","cid":0}}"""
            coEvery { BiliHttpApi.searchHistories(any(), any(), any()) } returns
                BiliResponse(code = 0, message = "0", data = dataOf(live))

            val page = repository.searchHistories("直播", pageNumber = 1, preferApiType = ApiType.Web)

            assertThat(page.items).isEmpty()
            assertThat(page.hasMore).isTrue()
        }

    @Test
    fun `Web still raises the business codes when there is no data`() =
        runTest {
            val cases =
                listOf(
                    -101 to AuthFailureException::class,
                    -352 to RiskControlException::class,
                    -400 to IllegalStateException::class,
                )

            cases.forEach { (code, errorType) ->
                coEvery { BiliHttpApi.searchHistories(any(), any(), any()) } returns
                    BiliResponse(code = code, message = "x", data = null)

                // 没登录、被风控要当成失败抛出去，不能显示成「没有匹配的记录」
                val error =
                    runCatching { repository.searchHistories("关键词", pageNumber = 1, preferApiType = ApiType.Web) }
                        .exceptionOrNull()

                assertThat(error).isInstanceOf(errorType.java)
            }
        }

    @Test
    fun `App asks the history service with the keyword and the page`() =
        withFakeHistoryServer(
            reply =
                searchReply {
                    items +=
                        cursorItem {
                            oid = 170001L
                            kid = 5L
                            title = "搜索到的视频"
                            cardUgc =
                                cardUGC {
                                    bvid = "BV1"
                                    cid = 9L
                                    name = "UP"
                                    mid = 42L
                                }
                        }
                    hasMore = false
                },
        ) { channelRepository, server ->
            val repository = HistoryRepository(authRepository, channelRepository)

            val page = repository.searchHistories("关键词", pageNumber = 3, preferApiType = ApiType.App)

            val request = server.requests.single()
            assertThat(request.keyword).isEqualTo("关键词")
            assertThat(request.pn).isEqualTo(3L)
            assertThat(request.business).isEqualTo("archive")
            assertThat(page.hasMore).isFalse()
            assertThat(page.items.single().title).isEqualTo("搜索到的视频")
            assertThat(page.items.single().bvid).isEqualTo("BV1")
        }

    @Test
    fun `App takes hasMore from the reply`() =
        withFakeHistoryServer(
            reply = searchReply { hasMore = true },
        ) { channelRepository, _ ->
            val page = HistoryRepository(authRepository, channelRepository).searchHistories("x", 1, ApiType.App)

            assertThat(page.items).isEmpty()
            assertThat(page.hasMore).isTrue()
        }

    /** 进程内的 History 假服务：记录收到的搜索请求，固定给出一个应答。 */
    private class FakeHistoryServer(
        private val reply: SearchReply,
    ) : HistoryGrpcKt.HistoryCoroutineImplBase() {
        val requests = CopyOnWriteArrayList<SearchReq>()

        override suspend fun search(request: SearchReq): SearchReply {
            requests += request
            return reply
        }
    }

    /** 起一个进程内的 gRPC 假服务，并把 [channelRepository] 的 gRPC channel 指向它。 */
    private fun withFakeHistoryServer(
        reply: SearchReply,
        block: suspend (ChannelRepository, FakeHistoryServer) -> Unit,
    ): TestResult =
        runTest {
            val serverName = "history-search-${System.nanoTime()}"
            val service: BindableService = FakeHistoryServer(reply)
            val server =
                InProcessServerBuilder
                    .forName(serverName)
                    .directExecutor()
                    .addService(service)
                    .build()
                    .start()
            val channel = InProcessChannelBuilder.forName(serverName).directExecutor().build()
            try {
                val channelRepository = mockk<ChannelRepository>()
                every { channelRepository.requireDefaultChannel() } returns channel
                block(channelRepository, service as FakeHistoryServer)
            } finally {
                channel.shutdownNow()
                server.shutdownNow()
            }
        }
}
