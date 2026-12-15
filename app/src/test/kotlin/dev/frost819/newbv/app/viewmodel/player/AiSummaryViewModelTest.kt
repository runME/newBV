package dev.frost819.newbv.app.viewmodel.player

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.data.VideoInfoRepository
import dev.frost819.newbv.biliapi.entity.video.VideoAiSummary
import dev.frost819.newbv.biliapi.entity.video.VideoDetail
import dev.frost819.newbv.biliapi.repositories.VideoDetailRepository
import dev.frost819.newbv.data.datastore.Prefs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException

/**
 * AI 总结 ViewModel 的单元测试：按需加载、同视频去重、失败可重试、迟到结果不覆盖。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AiSummaryViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    private lateinit var videoDetailRepository: VideoDetailRepository
    private lateinit var videoInfoRepository: VideoInfoRepository
    private lateinit var viewModel: AiSummaryViewModel

    private val summary =
        VideoAiSummary(
            summary = "总结",
            outline = listOf(VideoAiSummary.Section(title = "一", timestampSec = 5L, parts = emptyList())),
            stid = "1",
        )

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        mockkObject(Prefs)
        every { Prefs.isLogin } returns true
        videoDetailRepository = mockk()
        videoInfoRepository = mockk()
        every { videoInfoRepository.videoDetail } returns MutableStateFlow(null)
        viewModel = AiSummaryViewModel(videoDetailRepository, videoInfoRepository)
    }

    @AfterEach
    fun tearDown() {
        unmockkAll()
        Dispatchers.resetMain()
    }

    @Test
    fun `load publishes loading first and the summary once it arrives`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getAiSummary(aid = 10L, cid = 111L, bvid = null, upMid = 42L) } returns
                summary

            viewModel.load(aid = 10L, cid = 111L, upMid = 42L)
            // 防重入标记同步落下，不等协程调度
            assertThat(viewModel.uiState.value.loading).isTrue()

            runCurrent()

            val state = viewModel.uiState.value
            assertThat(state.loading).isFalse()
            assertThat(state.loaded).isTrue()
            assertThat(state.summary).isEqualTo(summary)
            assertThat(state.error).isFalse()
        }

    @Test
    fun `a video without a summary is loaded with null`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getAiSummary(any(), any(), any(), any()) } returns null

            viewModel.load(aid = 10L, cid = 111L)
            runCurrent()

            assertThat(viewModel.uiState.value).isEqualTo(AiSummaryUiState(loaded = true, summary = null))
        }

    @Test
    fun `a failure marks error and refresh retries`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getAiSummary(any(), any(), any(), any()) } throws IOException("network")
            viewModel.load(aid = 10L, cid = 111L)
            runCurrent()
            assertThat(viewModel.uiState.value.error).isTrue()
            assertThat(viewModel.uiState.value.loaded).isFalse()

            coEvery { videoDetailRepository.getAiSummary(any(), any(), any(), any()) } returns summary
            viewModel.refresh(aid = 10L, cid = 111L)
            assertThat(viewModel.uiState.value.loading).isTrue()
            runCurrent()

            assertThat(viewModel.uiState.value.summary).isEqualTo(summary)
            assertThat(viewModel.uiState.value.error).isFalse()
            coVerify(
                exactly = 2,
            ) { videoDetailRepository.getAiSummary(aid = 10L, cid = 111L, bvid = null, upMid = null) }
        }

    @Test
    fun `a request slower than the timeout is a failure`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getAiSummary(any(), any(), any(), any()) } coAnswers {
                delay(Long.MAX_VALUE)
                error("unreachable")
            }

            viewModel.load(aid = 10L, cid = 111L)
            runCurrent()
            advanceTimeBy(10_000L)
            runCurrent()

            assertThat(viewModel.uiState.value.error).isTrue()
            assertThat(viewModel.uiState.value.loading).isFalse()
        }

    @Test
    fun `load is skipped while loading and once a video has loaded`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getAiSummary(any(), any(), any(), any()) } returns summary

            viewModel.load(aid = 10L, cid = 111L)
            viewModel.load(aid = 10L, cid = 111L)
            runCurrent()
            viewModel.load(aid = 10L, cid = 111L)
            runCurrent()
            // 另一个分 P 是另一个视频，要重新请求
            viewModel.load(aid = 10L, cid = 222L)
            runCurrent()

            coVerify(exactly = 1) { videoDetailRepository.getAiSummary(aid = 10L, cid = 111L, any(), any()) }
            coVerify(exactly = 1) { videoDetailRepository.getAiSummary(aid = 10L, cid = 222L, any(), any()) }
        }

    @Test
    fun `reset clears the panel and lets the same video load again`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getAiSummary(any(), any(), any(), any()) } returns summary
            viewModel.load(aid = 10L, cid = 111L)
            runCurrent()

            viewModel.reset()

            assertThat(viewModel.uiState.value).isEqualTo(AiSummaryUiState())
            viewModel.load(aid = 10L, cid = 111L)
            runCurrent()
            coVerify(exactly = 2) { videoDetailRepository.getAiSummary(any(), any(), any(), any()) }
        }

    @Test
    fun `a late result from the request a refresh replaced is discarded`() =
        runTest(testDispatcher) {
            val slow = CompletableDeferred<VideoAiSummary?>()
            coEvery { videoDetailRepository.getAiSummary(aid = 10L, cid = 111L, bvid = null, upMid = null) } coAnswers {
                // 不可取消的调用段：被取消后仍然会返回
                withContext(NonCancellable) { slow.await() }
            }
            viewModel.load(aid = 10L, cid = 111L)
            runCurrent()

            val fresh = summary.copy(summary = "新总结")
            coEvery { videoDetailRepository.getAiSummary(aid = 10L, cid = 111L, bvid = "BV1", upMid = null) } returns
                fresh
            every { videoInfoRepository.videoDetail } returns
                MutableStateFlow(
                    mockk<VideoDetail> {
                        every { aid } returns 10L
                        every { bvid } returns "BV1"
                    },
                )
            viewModel.refresh(aid = 10L, cid = 111L)
            runCurrent()
            assertThat(viewModel.uiState.value.summary).isEqualTo(fresh)

            slow.complete(summary.copy(summary = "旧总结"))
            runCurrent()

            assertThat(viewModel.uiState.value.summary).isEqualTo(fresh)
        }

    @Test
    fun `bvid is taken from the cached detail of the same video`() =
        runTest(testDispatcher) {
            every { videoInfoRepository.videoDetail } returns
                MutableStateFlow(
                    mockk<VideoDetail> {
                        every { aid } returns 10L
                        every { bvid } returns "BV1xx411c7DD"
                    },
                )
            coEvery { videoDetailRepository.getAiSummary(any(), any(), any(), any()) } returns null

            viewModel.load(aid = 10L, cid = 111L)
            runCurrent()
            coVerify(
                exactly = 1,
            ) { videoDetailRepository.getAiSummary(aid = 10L, cid = 111L, bvid = "BV1xx411c7DD", upMid = null) }

            // 缓存是另一个视频的详情：不带 bvid
            every { videoInfoRepository.videoDetail } returns
                MutableStateFlow(
                    mockk<VideoDetail> {
                        every { aid } returns 99L
                        every { bvid } returns "BVother"
                    },
                )
            viewModel.load(aid = 10L, cid = 222L)
            runCurrent()
            coVerify(
                exactly = 1,
            ) { videoDetailRepository.getAiSummary(aid = 10L, cid = 222L, bvid = null, upMid = null) }
        }

    @Test
    fun `ids that cannot identify a video are ignored`() =
        runTest(testDispatcher) {
            viewModel.load(aid = 0L, cid = 111L)
            viewModel.load(aid = 10L, cid = 0L)
            viewModel.refresh(aid = 0L, cid = 111L)
            runCurrent()

            coVerify(exactly = 0) { videoDetailRepository.getAiSummary(any(), any(), any(), any()) }
            assertThat(viewModel.uiState.value).isEqualTo(AiSummaryUiState())
        }

    @Test
    fun `not logged in marks loginRequired without requesting`() =
        runTest(testDispatcher) {
            every { Prefs.isLogin } returns false

            viewModel.load(aid = 10L, cid = 111L)
            runCurrent()

            val expected = AiSummaryUiState(loginRequired = true)
            assertThat(viewModel.uiState.value).isEqualTo(expected)
            coVerify(exactly = 0) { videoDetailRepository.getAiSummary(any(), any(), any(), any()) }

            // 「重新获取」也不该白发一次必回 -101 的请求
            viewModel.refresh(aid = 10L, cid = 111L)
            runCurrent()
            assertThat(viewModel.uiState.value).isEqualTo(expected)
            coVerify(exactly = 0) { videoDetailRepository.getAiSummary(any(), any(), any(), any()) }

            // 登录之后重试：按正常流程请求
            every { Prefs.isLogin } returns true
            coEvery { videoDetailRepository.getAiSummary(aid = 10L, cid = 111L, bvid = null, upMid = null) } returns
                summary
            viewModel.refresh(aid = 10L, cid = 111L)
            assertThat(viewModel.uiState.value.loading).isTrue()
            assertThat(viewModel.uiState.value.loginRequired).isFalse()
            runCurrent()
            assertThat(viewModel.uiState.value.summary).isEqualTo(summary)
        }

    @Test
    fun `logging out mid flight cancels the request and marks loginRequired`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getAiSummary(any(), any(), any(), any()) } coAnswers {
                delay(Long.MAX_VALUE)
                error("unreachable")
            }
            viewModel.load(aid = 10L, cid = 111L)
            runCurrent()

            every { Prefs.isLogin } returns false
            viewModel.load(aid = 10L, cid = 111L)
            runCurrent()

            assertThat(viewModel.uiState.value).isEqualTo(AiSummaryUiState(loginRequired = true))
        }
}
