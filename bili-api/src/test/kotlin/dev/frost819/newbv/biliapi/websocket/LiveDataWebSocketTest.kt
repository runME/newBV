package dev.frost819.newbv.biliapi.websocket

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.biliapi.http.BiliLiveHttpApi
import dev.frost819.newbv.biliapi.http.entity.BiliResponse
import dev.frost819.newbv.biliapi.http.entity.live.DanmuInfoData
import dev.frost819.newbv.biliapi.http.entity.live.HostListItem
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.WebSocket
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException

/**
 * [LiveDataWebSocket.connectLiveEvent] 的单元测试。
 *
 * WebSocket 客户端换成假的 [OkHttpClient]，只验证「取弹幕信息 → 建连接」这一段的节奏：
 * 弹幕信息只是一次 HTTP 请求，网络抖一下就会失败一次，失败后必须按退避重试，
 * 否则弹幕流开着却永远连不上，整场直播没有弹幕。
 */
class LiveDataWebSocketTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var webSocket: WebSocket
    private lateinit var client: OkHttpClient

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        mockkObject(BiliLiveHttpApi)
        webSocket = mockk(relaxed = true)
        client = mockk { every { newWebSocket(any(), any()) } returns webSocket }
        LiveDataWebSocket.webSocketClient = client
    }

    @AfterEach
    fun tearDown() {
        LiveDataWebSocket.webSocketClient = null
        unmockkObject(BiliLiveHttpApi)
        Dispatchers.resetMain()
    }

    @Test
    fun `initial danmu info fetch is retried with backoff`() =
        runTest(testDispatcher) {
            // Given: 第一次取弹幕信息失败，第二次成功
            var attempts = 0
            coEvery { BiliLiveHttpApi.getLiveDanmuInfo(ROOM_ID) } coAnswers {
                attempts++
                if (attempts == 1) throw IOException("flaky network")
                danmuInfo()
            }

            // When
            val collector = launch { LiveDataWebSocket.connectLiveEvent(ROOM_ID).collect() }
            runCurrent()

            // Then: 第一次失败时不建连接，退避 1 秒后重试成功才连
            assertThat(attempts).isEqualTo(1)
            verify(exactly = 0) { client.newWebSocket(any(), any()) }
            advanceTimeBy(1_001)
            runCurrent()
            assertThat(attempts).isEqualTo(2)
            verify(exactly = 1) { client.newWebSocket(any(), any()) }
            coVerify(exactly = 2) { BiliLiveHttpApi.getLiveDanmuInfo(ROOM_ID) }

            collector.cancel()
        }

    @Test
    fun `danmu info fetch that keeps failing keeps retrying without connecting`() =
        runTest(testDispatcher) {
            // Given: 一直失败
            coEvery { BiliLiveHttpApi.getLiveDanmuInfo(ROOM_ID) } throws IOException("down")

            // When: 过了 1s + 2s + 4s 三次退避
            val collector = launch { LiveDataWebSocket.connectLiveEvent(ROOM_ID).collect() }
            runCurrent()
            advanceTimeBy(1_001)
            runCurrent()
            advanceTimeBy(2_001)
            runCurrent()
            advanceTimeBy(4_001)
            runCurrent()

            // Then: 试了 4 次（首次 + 3 次重试），一次都没建连接，也没有放弃
            coVerify(exactly = 4) { BiliLiveHttpApi.getLiveDanmuInfo(ROOM_ID) }
            verify(exactly = 0) { client.newWebSocket(any(), any()) }
            assertThat(collector.isActive).isTrue()

            collector.cancel()
        }

    @Test
    fun `danmu info fetched on the first try connects exactly once`() =
        runTest(testDispatcher) {
            coEvery { BiliLiveHttpApi.getLiveDanmuInfo(ROOM_ID) } returns danmuInfo()

            val collector = launch { LiveDataWebSocket.connectLiveEvent(ROOM_ID).collect() }
            runCurrent()
            advanceTimeBy(30_001)
            runCurrent()

            // 连上之后不会再取一次弹幕信息（token 只在断连且未鉴权成功时才刷新）
            coVerify(exactly = 1) { BiliLiveHttpApi.getLiveDanmuInfo(ROOM_ID) }
            verify(exactly = 1) { client.newWebSocket(any(), any()) }

            collector.cancel()
        }

    private fun danmuInfo() =
        BiliResponse(
            code = 0,
            message = "0",
            data =
                DanmuInfoData(
                    group = "g",
                    businessId = 1,
                    refreshRowFactor = 1f,
                    refreshRate = 1,
                    maxDelay = 1,
                    token = "token",
                    hostList =
                        listOf(
                            HostListItem(host = "danmu.example.com", port = 2243, wssPort = 2245, wsPort = 2244),
                        ),
                ),
        )

    private companion object {
        const val ROOM_ID = 123
    }
}
