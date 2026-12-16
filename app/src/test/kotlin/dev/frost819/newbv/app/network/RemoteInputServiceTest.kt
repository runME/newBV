package dev.frost819.newbv.app.network

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.data.BlockRepository
import dev.frost819.newbv.app.data.BlockedUser
import dev.frost819.newbv.data.datastore.Prefs
import dev.frost819.newbv.data.repository.SearchHistoryRepository
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Provider

/**
 * [RemoteInputService] 的单元测试。
 *
 * 用真实的 [HttpServer]（随机端口）和真实的 [BlockRepository]，只把搜索历史换成替身。
 * 服务的启停在自己的 IO 线程上排队做，这里用真实的时钟等它落地。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RemoteInputServiceTest {
    private lateinit var server: HttpServer
    private lateinit var blockRepository: BlockRepository
    private lateinit var history: SearchHistoryRepository
    private lateinit var service: RemoteInputService

    companion object {
        @JvmStatic
        @BeforeAll
        fun initPrefs() {
            Prefs.resetForTesting()
            val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
            val file = File.createTempFile("test_remote_input", ".preferences_pb")
            file.deleteOnExit()
            Prefs.init(PreferenceDataStoreFactory.create(scope = scope, produceFile = { file }))
        }

        @JvmStatic
        @AfterAll
        fun cleanup() {
            // Leave Prefs initialized to avoid async write exceptions
        }
    }

    @BeforeEach
    fun setUp() {
        // 黑名单的写要跳到主线程：让它就地执行
        Dispatchers.setMain(Dispatchers.Unconfined)
        runBlocking { Prefs.clear() }
        server = HttpServer(assetProvider = { null }, logFileProvider = { emptyList() }, manualLogCreator = { null })
        blockRepository = BlockRepository()
        history = mockk(relaxed = true)
        service =
            RemoteInputService(
                httpServerProvider = Provider { server },
                blockRepository = blockRepository,
                searchHistoryRepository = history,
                context = mockk<Context>(relaxed = true),
            )
        service.localIpAddress = { "192.168.1.10" }
    }

    @AfterEach
    fun tearDown() {
        awaitStopped()
        Dispatchers.resetMain()
    }

    /** 等服务起来，返回带访问码的地址。 */
    private fun awaitRunning(): String =
        runBlocking {
            val url =
                withTimeout(10_000) {
                    service.url.first { it != null }
                }
            checkNotNull(url) { "本地服务没有起来" }
        }

    private fun awaitStopped() =
        runBlocking {
            withTimeout(10_000) {
                while (server.isRunning()) delay(20)
            }
        }

    @Test
    fun `nothing runs until a page is around and the user has opened the code`() =
        runBlocking {
            assertThat(server.isRunning()).isFalse()

            val page = Any()
            service.retain(page, search = true)
            assertThat(server.isRunning()).isFalse()

            service.activate()
            val url = awaitRunning()

            assertThat(server.isRunning()).isTrue()
            assertThat(url).matches("http://192\\.168\\.1\\.10:\\d+/input\\?token=[0-9a-f]{16}")

            service.release(page)
            awaitStopped()
            assertThat(service.url.value).isNull()
        }

    @Test
    fun `opening the code with no page around starts nothing`() {
        service.activate()

        assertThat(server.isRunning()).isFalse()
        assertThat(service.url.value).isNull()
    }

    @Test
    fun `after the last page leaves the code has to be opened again`() =
        runBlocking {
            val page = Any()
            service.retain(page, search = true)
            service.activate()
            val first = awaitRunning()
            service.release(page)
            awaitStopped()

            // 回到了页面上，但没有再打开二维码
            service.retain(page, search = true)
            delay(300)
            assertThat(server.isRunning()).isFalse()
            assertThat(service.acceptsSearch()).isFalse()

            service.activate()
            val second = awaitRunning()
            // 重新开一次换一个新的访问码，旧的那个扫不出来了
            assertThat(second).isNotEqualTo(first)

            service.release(page)
            awaitStopped()
        }

    @Test
    fun `a page that retains twice keeps the server until both are released`() =
        runBlocking {
            val page = Any()
            service.retain(page, search = false)
            service.retain(page, search = false)
            service.activate()
            awaitRunning()

            service.release(page)
            assertThat(server.isRunning()).isTrue()

            service.release(page)
            awaitStopped()
        }

    @Test
    fun `search words are taken only while a search page is around`() =
        runBlocking {
            assertThat(service.acceptsSearch()).isFalse()

            // 服务开着，但只有设置页这种不搜的页面在用
            val settings = Any()
            service.retain(settings, search = false)
            service.activate()
            awaitRunning()
            assertThat(service.acceptsSearch()).isFalse()

            val search = Any()
            service.retain(search, search = true)
            assertThat(service.acceptsSearch()).isTrue()

            // 搜索页走了，只剩设置页：服务还开着，但不再收搜索词
            service.release(search)
            assertThat(service.acceptsSearch()).isFalse()
            assertThat(server.isRunning()).isTrue()

            service.release(settings)
            awaitStopped()
        }

    @Test
    fun `an accepted keyword is recorded in history and handed to the tv`() =
        runBlocking {
            val page = Any()
            service.retain(page, search = true)
            service.activate()
            awaitRunning()

            service.keywords.test {
                assertThat(service.submitSearch("海尔兄弟")).isTrue()
                assertThat(awaitItem()).isEqualTo("海尔兄弟")
            }
            coVerify(exactly = 1) { history.addHistory("海尔兄弟") }

            service.release(page)
            awaitStopped()
        }

    @Test
    fun `a refused keyword is not recorded`() =
        runBlocking {
            assertThat(service.submitSearch("词")).isFalse()

            coVerify(exactly = 0) { history.addHistory(any()) }
        }

    @Test
    fun `block and unblock reach the block list`() =
        runBlocking {
            service.block(42L, "UP 甲")
            assertThat(service.blockedUsers()).containsExactly(BlockedUser(42L, "UP 甲"))
            assertThat(blockRepository.blockedUsers.value).containsExactly(BlockedUser(42L, "UP 甲"))

            service.unblock(42L)
            assertThat(service.blockedUsers()).isEmpty()

            // 不合法的 mid 什么都不做
            service.block(0L, "无效")
            assertThat(service.blockedUsers()).isEmpty()
        }

    @Test
    fun `start and stop in quick succession never leaves a dead server behind`() =
        runBlocking {
            // 进了又出、出了又进：前一次的「停」不能落到后一次的「起」后面
            repeat(5) {
                val page = Any()
                service.retain(page, search = true)
                service.activate()
                service.release(page)
            }
            val page = Any()
            service.retain(page, search = true)
            service.activate()
            val url = awaitRunning()

            // 真发一个请求：服务是活的，入口页照常种 Cookie 并跳回自身。
            // 地址里的局域网 IP 是替身给的，请求发给本机端口
            val port = requireNotNull(server.getPort()) { "服务没有在监听" }
            val local = "http://localhost:$port$REMOTE_INPUT_PATH?$ACCESS_TOKEN_QUERY_PARAM=${server.getAccessToken()}"
            val connection = URL(local).openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 5000
                assertThat(connection.responseCode).isEqualTo(302)
            } finally {
                connection.disconnect()
            }

            service.release(page)
            awaitStopped()
        }

    // ── 页内搜索的弹窗（runME 补充）────────────────────────────────────

    @Test
    fun `while the in-page search dialog is around a keyword goes to it and nowhere else`() =
        runBlocking {
            val dialog = Any()
            // 没打开二维码之前和别的页面一样：不收词
            service.retainFilter(dialog)
            assertThat(service.acceptsSearch()).isFalse()

            service.activate()
            awaitRunning()
            assertThat(service.acceptsSearch()).isTrue()

            service.filterKeywords.test {
                service.keywords.test {
                    assertThat(service.submitSearch("教程")).isTrue()
                    // 筛当前页面不算一次搜索：不走跳到搜索结果页的那条路
                    expectNoEvents()
                }
                assertThat(awaitItem()).isEqualTo("教程")
            }
            coVerify(exactly = 0) { history.addHistory(any()) }

            service.releaseFilter(dialog)
            awaitStopped()
        }

    @Test
    fun `the in-page search dialog takes the keyword over a search page that is also around`() =
        runBlocking {
            val page = Any()
            service.retain(page, search = true)
            val dialog = Any()
            service.retainFilter(dialog)
            service.activate()
            awaitRunning()

            service.filterKeywords.test {
                service.keywords.test {
                    assertThat(service.submitSearch("教程")).isTrue()
                    expectNoEvents()
                }
                assertThat(awaitItem()).isEqualTo("教程")
            }
            coVerify(exactly = 0) { history.addHistory(any()) }

            // 弹窗关了，搜索页还在：词回到去搜索结果页的那条路，并且记历史
            service.releaseFilter(dialog)
            assertThat(service.acceptsSearch()).isTrue()
            service.keywords.test {
                assertThat(service.submitSearch("教程")).isTrue()
                assertThat(awaitItem()).isEqualTo("教程")
            }
            coVerify(exactly = 1) { history.addHistory("教程") }

            service.release(page)
            awaitStopped()
        }

    @Test
    fun `the in-page search dialog on its own keeps the server up until it closes`() =
        runBlocking {
            val dialog = Any()
            service.retainFilter(dialog)
            service.activate()
            awaitRunning()

            // 弹窗是最后一个在用的页面：关掉就停服务，下次要重新扫码
            service.releaseFilter(dialog)
            assertThat(service.acceptsSearch()).isFalse()
            assertThat(service.url.value).isNull()
            awaitStopped()

            // 多释放一次不报错；服务没开时词也收不下
            service.releaseFilter(dialog)
            assertThat(service.submitSearch("教程")).isFalse()
        }
}
