package dev.frost819.newbv.player

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.player.impl.exo.ExoMediaPlayer
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * [ExoMediaPlayer.tcpSpeed] 的插桩测试。
 *
 * 吞吐计挂在数据源上、只统计网络传输。这里用本地 MockWebServer 当媒体源（走 HTTP），
 * 验证起播时有读数、下载停下来之后读数衰减归零，以及调试信息里带着这一项；
 * 不依赖外部网络。
 */
@RunWith(AndroidJUnit4::class)
class ExoMediaPlayerThroughputTest {
    private companion object {
        private const val LATCH_TIMEOUT_SEC = 30L

        /** 比吞吐计的窗口（3 秒）更长：下载停下这么久之后读数应当归零。 */
        private const val IDLE_WAIT_MS = 4_500L
    }

    private lateinit var context: Context
    private lateinit var player: ExoMediaPlayer
    private lateinit var server: MockWebServer

    private fun <T> runOnMain(block: () -> T): T {
        val result = arrayOfNulls<Any>(1)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            result[0] = block()
        }
        @Suppress("UNCHECKED_CAST")
        return result[0] as T
    }

    private fun runOnMainVoid(block: () -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { block }
    }

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        val video = Buffer().write(context.assets.open("test_video.mp4").use { it.readBytes() })
        // 任何路径都返回这段视频：一次播放发出几个请求由加载器决定
        server =
            MockWebServer().apply {
                dispatcher =
                    object : Dispatcher() {
                        override fun dispatch(request: RecordedRequest): MockResponse =
                            MockResponse().setBody(video.clone())
                    }
                start()
            }
        runOnMain {
            player =
                ExoMediaPlayer(
                    context = context,
                    options = VideoPlayerOptions(userAgent = "test-agent"),
                    httpClient = OkHttpUtil.generateCustomSslOkHttpClient(context),
                )
        }
        runOnMainVoid { player.setOptions() }
    }

    @After
    fun teardown() {
        runOnMainVoid {
            if (this::player.isInitialized) player.release()
        }
        server.shutdown()
    }

    @Test
    fun tcpSpeed_reportsNetworkThroughputWhileLoadingAndSettlesToZero() {
        val readyLatch = CountDownLatch(1)
        val errorRef = AtomicReference<Exception?>(null)
        // 就绪那一刻的读数：此时媒体数据还在下载，这是最稳定的一次采样点
        val speedAtReady = AtomicLong(0L)
        val listener =
            object : VideoPlayerListener {
                override fun onError(error: Exception) {
                    errorRef.set(error)
                }

                override fun onReady() {
                    speedAtReady.set(player.tcpSpeed)
                    readyLatch.countDown()
                }

                override fun onPlay() {}

                override fun onPause() {}

                override fun onBuffering() {}

                override fun onEnd() {}

                override fun onSeekBack(seekBackIncrementMs: Long) {}

                override fun onSeekForward(seekForwardIncrementMs: Long) {}
            }
        // MockWebServer.url 会做一次反向解析，主线程上不允许；地址在进来之前算好
        val url = server.url("/video.mp4").toString()
        runOnMain {
            player.setPlayerEventListener(listener)
            player.playUrl(url, null)
            player.prepare()
            player.start()
        }
        check(readyLatch.await(LATCH_TIMEOUT_SEC, TimeUnit.SECONDS)) {
            // 播放器给的异常层层包着，根因（4xx、明文被拦、解码失败）只在链条末端
            val causes = generateSequence<Throwable>(errorRef.get()) { it.cause }.toList()
            "onReady not received within ${LATCH_TIMEOUT_SEC}s. Error: $causes"
        }

        // 整段视频只有 4MB，本地回环上很快下完；之后不再有网络传输，读数应衰减到 0
        Thread.sleep(IDLE_WAIT_MS)

        assertThat(speedAtReady.get()).isGreaterThan(0L)
        assertThat(runOnMain { player.tcpSpeed }).isEqualTo(0L)
    }

    @Test
    fun debugInfo_showsTheNetworkLine() {
        val readyLatch = CountDownLatch(1)
        val errorRef = AtomicReference<Exception?>(null)
        val listener =
            object : VideoPlayerListener {
                override fun onError(error: Exception) {
                    errorRef.set(error)
                }

                override fun onReady() {
                    readyLatch.countDown()
                }

                override fun onPlay() {}

                override fun onPause() {}

                override fun onBuffering() {}

                override fun onEnd() {}

                override fun onSeekBack(seekBackIncrementMs: Long) {}

                override fun onSeekForward(seekForwardIncrementMs: Long) {}
            }
        val url = server.url("/video.mp4").toString()
        runOnMain {
            player.setPlayerEventListener(listener)
            player.playUrl(url, null)
            player.prepare()
        }
        check(readyLatch.await(LATCH_TIMEOUT_SEC, TimeUnit.SECONDS)) {
            val causes = generateSequence<Throwable>(errorRef.get()) { it.cause }.toList()
            "onReady not received within ${LATCH_TIMEOUT_SEC}s. Error: $causes"
        }

        val info = runOnMain { player.debugInfo }

        assertThat(info).containsMatch(Regex("""net: \d+(\.\d+)? [KM]B/s""").toPattern())
    }
}
