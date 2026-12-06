package dev.frost819.newbv.app.viewmodel.player

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.ui.action.player.SubtitleSettingAction
import dev.frost819.newbv.biliapi.entity.video.Subtitle
import dev.frost819.newbv.biliapi.entity.video.SubtitleAiStatus
import dev.frost819.newbv.biliapi.entity.video.SubtitleAiType
import dev.frost819.newbv.biliapi.entity.video.SubtitleType
import dev.frost819.newbv.biliapi.repositories.VideoPlayRepository
import dev.frost819.newbv.data.datastore.Prefs
import io.ktor.client.HttpClient
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import dev.frost819.newbv.data.datastore.ApiType as DataApiType

/**
 * [SubtitleViewModel] 的单元测试。
 *
 * 验证字幕状态更新逻辑（字体大小、透明度、底部间距的设置），以及字幕列表与字幕文件的加载：
 * 切集、换轨道、关字幕时，迟到的旧响应不能改掉当前状态。
 */
class SubtitleViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var videoPlayRepository: VideoPlayRepository
    private lateinit var httpClient: HttpClient
    private lateinit var viewModel: SubtitleViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        mockkObject(Prefs)
        every { Prefs.defaultSubtitleFontSize } returns 24
        every { Prefs.defaultSubtitleBackgroundOpacity } returns 0.4f
        every { Prefs.defaultSubtitleBottomPadding } returns 12
        every { Prefs.defaultSubtitleFontSize = any() } answers {}
        every { Prefs.defaultSubtitleBackgroundOpacity = any() } answers {}
        every { Prefs.defaultSubtitleBottomPadding = any() } answers {}
        every { Prefs.apiType } returns DataApiType.Web

        videoPlayRepository = mockk()
        httpClient = mockk()
        viewModel = SubtitleViewModel(videoPlayRepository, httpClient)
    }

    @AfterEach
    fun tearDown() {
        unmockkAll()
        Dispatchers.resetMain()
    }

    @Test
    fun `initial state has default values`() {
        val state = viewModel.subtitleState.value
        assertThat(state.fontSize).isEqualTo(24)
        assertThat(state.opacity).isEqualTo(0.4f)
        assertThat(state.bottomPadding).isEqualTo(12)
    }

    @Test
    fun `initial subtitleId is -1`() {
        assertThat(viewModel.subtitleId.value).isEqualTo(-1L)
    }

    @Test
    fun `updateSubtitleState SetFontSize updates font size`() =
        runTest(testDispatcher) {
            viewModel.updateSubtitleState(SubtitleSettingAction.SetFontSize(32))
            advanceUntilIdle()

            assertThat(viewModel.subtitleState.value.fontSize).isEqualTo(32)
        }

    @Test
    fun `updateSubtitleState SetOpacity updates opacity`() =
        runTest(testDispatcher) {
            viewModel.updateSubtitleState(SubtitleSettingAction.SetOpacity(0.8f))
            advanceUntilIdle()

            assertThat(viewModel.subtitleState.value.opacity).isEqualTo(0.8f)
        }

    @Test
    fun `updateSubtitleState SetBottomPadding updates padding`() =
        runTest(testDispatcher) {
            viewModel.updateSubtitleState(SubtitleSettingAction.SetBottomPadding(24))
            advanceUntilIdle()

            assertThat(viewModel.subtitleState.value.bottomPadding).isEqualTo(24)
        }

    @Test
    fun `toggleSubtitle does nothing when subtitle list is empty`() =
        runTest(testDispatcher) {
            assertThat(viewModel.subtitleId.value).isEqualTo(-1L)
            viewModel.toggleSubtitle()
            advanceUntilIdle()
            assertThat(viewModel.subtitleId.value).isEqualTo(-1L)
        }

    @Test
    fun `selectSubtitle minus one disables subtitle`() =
        runTest(testDispatcher) {
            viewModel.selectSubtitle(-1L)
            advanceUntilIdle()
            assertThat(viewModel.subtitleId.value).isEqualTo(-1L)
            assertThat(viewModel.subtitleData.value).isEmpty()
        }

    @Test
    fun `clearSubtitle resets all subtitle state`() =
        runTest(testDispatcher) {
            viewModel.clearSubtitle()

            assertThat(viewModel.subtitleList.value).isEmpty()
            assertThat(viewModel.subtitleId.value).isEqualTo(-1L)
            assertThat(viewModel.subtitleData.value).isEmpty()
        }

    @Test
    fun `updateSubtitleState SetFontSize persists to Prefs`() =
        runTest(testDispatcher) {
            viewModel.updateSubtitleState(SubtitleSettingAction.SetFontSize(48))
            advanceUntilIdle()

            verify { Prefs.defaultSubtitleFontSize = 48 }
        }

    @Test
    fun `updateSubtitleState SetOpacity persists to Prefs`() =
        runTest(testDispatcher) {
            viewModel.updateSubtitleState(SubtitleSettingAction.SetOpacity(0.6f))
            advanceUntilIdle()

            verify { Prefs.defaultSubtitleBackgroundOpacity = 0.6f }
        }

    @Test
    fun `updateSubtitleState SetBottomPadding persists to Prefs`() =
        runTest(testDispatcher) {
            viewModel.updateSubtitleState(SubtitleSettingAction.SetBottomPadding(30))
            advanceUntilIdle()

            verify { Prefs.defaultSubtitleBottomPadding = 30 }
        }

    @Test
    fun `updateSubtitleState with no change is no-op`() =
        runTest(testDispatcher) {
            val initialFontSize = viewModel.subtitleState.value.fontSize
            viewModel.updateSubtitleState(SubtitleSettingAction.SetFontSize(initialFontSize))
            advanceUntilIdle()

            assertThat(viewModel.subtitleState.value.fontSize).isEqualTo(initialFontSize)
        }

    @Test
    fun `toggleSubtitle does nothing when subtitle is active and list is empty`() =
        runTest(testDispatcher) {
            assertThat(viewModel.subtitleId.value).isEqualTo(-1L)
            viewModel.toggleSubtitle()
            advanceUntilIdle()
            assertThat(viewModel.subtitleId.value).isEqualTo(-1L)
        }

    private fun fakeSubtitle(id: Long) =
        Subtitle(
            id = id,
            lang = "zh-CN",
            langDoc = "中文（$id）",
            url = "https://example.com/subtitle/$id.json",
            type = SubtitleType.CC,
            aiType = SubtitleAiType.Normal,
            aiStatus = SubtitleAiStatus.None,
        )

    /** 只含一条字幕的 BCC 文件正文。 */
    private fun bcc(content: String) = """{"body":[{"from":0.5,"to":2.5,"content":"$content"}]}"""

    private fun subtitleContents() = viewModel.subtitleData.value.map { it.content }

    /** 用指定的下载实现重建被测对象，并把后台调度器换成测试调度器。 */
    private fun newViewModel(downloader: suspend (url: String) -> String): SubtitleViewModel =
        SubtitleViewModel(videoPlayRepository, httpClient).also {
            it.ioDispatcher = testDispatcher
            it.subtitleDownloader = downloader
        }

    @Test
    fun `subtitle list of the previous video arriving late is dropped`() =
        runTest(testDispatcher) {
            val slowList = CompletableDeferred<List<Subtitle>>()
            coEvery { videoPlayRepository.getSubtitle(1L, 1L, any()) } coAnswers {
                withContext(NonCancellable) { slowList.await() }
            }
            coEvery { videoPlayRepository.getSubtitle(2L, 2L, any()) } returns listOf(fakeSubtitle(21))
            viewModel = newViewModel { bcc("正文") }

            // 视频 1 的字幕列表还没回来，用户已经切到了视频 2
            viewModel.loadSubtitleList(1, 1)
            testScheduler.runCurrent()
            viewModel.clearSubtitle()
            viewModel.loadSubtitleList(2, 2)
            testScheduler.runCurrent()
            assertThat(viewModel.subtitleList.value.map { it.id }).containsExactly(21L)

            slowList.complete(listOf(fakeSubtitle(11)))
            advanceUntilIdle()

            // 上一个视频的列表不能盖到当前视频上
            assertThat(viewModel.subtitleList.value.map { it.id }).containsExactly(21L)
        }

    @Test
    fun `selecting another track while the first is downloading keeps the latest choice`() =
        runTest(testDispatcher) {
            coEvery { videoPlayRepository.getSubtitle(any(), any(), any()) } returns
                listOf(fakeSubtitle(1), fakeSubtitle(2))
            val slowTrack = CompletableDeferred<Unit>()
            viewModel =
                newViewModel { url ->
                    if (url == fakeSubtitle(1).url) {
                        // 模拟没被取消干净的慢请求：取消之后照样会把结果送回来
                        withContext(NonCancellable) { slowTrack.await() }
                        bcc("轨道一")
                    } else {
                        bcc("轨道二")
                    }
                }
            viewModel.loadSubtitleList(1, 1)
            advanceUntilIdle()

            // 轨道一还在下载，用户改选了轨道二
            viewModel.selectSubtitle(1)
            testScheduler.runCurrent()
            viewModel.selectSubtitle(2)
            testScheduler.runCurrent()
            assertThat(viewModel.subtitleId.value).isEqualTo(2L)
            assertThat(subtitleContents()).containsExactly("轨道二")

            slowTrack.complete(Unit)
            advanceUntilIdle()

            assertThat(viewModel.subtitleId.value).isEqualTo(2L)
            assertThat(subtitleContents()).containsExactly("轨道二")
        }

    @Test
    fun `turning subtitles off while a download is pending keeps them off`() =
        runTest(testDispatcher) {
            coEvery { videoPlayRepository.getSubtitle(any(), any(), any()) } returns listOf(fakeSubtitle(1))
            val slowTrack = CompletableDeferred<Unit>()
            viewModel =
                newViewModel {
                    withContext(NonCancellable) { slowTrack.await() }
                    bcc("轨道一")
                }
            viewModel.loadSubtitleList(1, 1)
            advanceUntilIdle()

            viewModel.selectSubtitle(1)
            testScheduler.runCurrent()
            viewModel.selectSubtitle(-1L)
            slowTrack.complete(Unit)
            advanceUntilIdle()

            assertThat(viewModel.subtitleId.value).isEqualTo(-1L)
            assertThat(viewModel.subtitleData.value).isEmpty()
        }

    @Test
    fun `subtitle download that never returns gives up after the timeout`() =
        runTest(testDispatcher) {
            coEvery { videoPlayRepository.getSubtitle(any(), any(), any()) } returns listOf(fakeSubtitle(1))
            viewModel = newViewModel { CompletableDeferred<String>().await() }
            viewModel.loadSubtitleList(1, 1)
            advanceUntilIdle()

            viewModel.selectSubtitle(1)
            advanceTimeBy(10_000)
            testScheduler.runCurrent()

            assertThat(viewModel.subtitleId.value).isEqualTo(-1L)
            assertThat(viewModel.subtitleData.value).isEmpty()
        }
}
