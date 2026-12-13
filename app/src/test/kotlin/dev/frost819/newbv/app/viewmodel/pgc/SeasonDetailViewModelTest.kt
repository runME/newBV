package dev.frost819.newbv.app.viewmodel.pgc

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.data.VideoInfoRepository
import dev.frost819.newbv.app.data.VideoSharedState
import dev.frost819.newbv.app.entity.player.VideoListItem
import dev.frost819.newbv.biliapi.entity.video.Dimension
import dev.frost819.newbv.biliapi.entity.video.season.Episode
import dev.frost819.newbv.biliapi.entity.video.season.PgcSeason
import dev.frost819.newbv.biliapi.entity.video.season.SeasonDetail
import dev.frost819.newbv.biliapi.entity.video.season.Section
import dev.frost819.newbv.biliapi.repositories.UserRepository
import dev.frost819.newbv.biliapi.repositories.VideoDetailRepository
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException

/**
 * [SeasonDetailViewModel] 的单元测试。
 *
 * 验证番剧详情加载、追番操作、播放跳转逻辑。
 */
class SeasonDetailViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    private lateinit var videoDetailRepository: VideoDetailRepository
    private lateinit var userRepository: UserRepository
    private lateinit var videoInfoRepository: VideoInfoRepository
    private lateinit var sharedState: MutableStateFlow<VideoSharedState?>
    private lateinit var viewModel: SeasonDetailViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        videoDetailRepository = mockk()
        userRepository = mockk()
        videoInfoRepository = mockk()
        sharedState = MutableStateFlow(null)
        every { videoInfoRepository.videoSharedState } returns sharedState
        every { videoInfoRepository.updateVideoList(any()) } just Runs
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(
        seasonId: Long = 100L,
        epid: Long? = null,
    ): SeasonDetailViewModel {
        val savedStateHandle = SavedStateHandle(mapOf("seasonId" to seasonId, "epid" to epid))
        return SeasonDetailViewModel(
            videoDetailRepository = videoDetailRepository,
            userRepository = userRepository,
            videoInfoRepository = videoInfoRepository,
            savedStateHandle = savedStateHandle,
        )
    }

    private fun fakeSeasonDetail(
        seasonId: Int = 100,
        follow: Boolean = false,
        progress: SeasonDetail.UserStatus.Progress? = null,
    ) = SeasonDetail(
        title = "测试番剧",
        originTitle = null,
        styles = listOf("热血", "奇幻"),
        cover = "https://example.com/cover.jpg",
        description = "这是测试番剧简介",
        subType = 1,
        seasonId = seasonId,
        userStatus =
            SeasonDetail.UserStatus(
                follow = follow,
                pay = false,
                progress = progress,
            ),
        publish = SeasonDetail.Publish(isPublished = true, publishDate = "2024-01"),
        newEpDesc = "第1话",
        seasons =
            listOf(
                PgcSeason(
                    seasonId = 100,
                    title = "第一季",
                    shortTitle = "第一季",
                    cover = "",
                    horizontalCover = null,
                ),
                PgcSeason(
                    seasonId = 200,
                    title = "第二季",
                    shortTitle = "第二季",
                    cover = "",
                    horizontalCover = null,
                ),
            ),
        episodes =
            listOf(
                Episode(
                    id = 1,
                    aid = 10001L,
                    bvid = "BV10001",
                    cid = 20001L,
                    epid = 1001,
                    title = "第1话",
                    longTitle = "第一话",
                    cover = "https://example.com/ep1.jpg",
                    duration = 1440,
                    dimension = Dimension(1920, 1080),
                ),
                Episode(
                    id = 2,
                    aid = 10002L,
                    bvid = "BV10002",
                    cid = 20002L,
                    epid = 1002,
                    title = "第2话",
                    longTitle = "第二话",
                    cover = "https://example.com/ep2.jpg",
                    duration = 1440,
                    dimension = Dimension(1920, 1080),
                ),
            ),
        sections = emptyList(),
    )

    /** 分集不在正片里、在附加分组里的那一集（epid 1003，cid 20003）。 */
    private val sectionEpisode =
        Episode(
            id = 3,
            aid = 10003L,
            bvid = "BV10003",
            cid = 20003L,
            epid = 1003,
            title = "特别篇",
            longTitle = "SP1",
            cover = "",
            duration = 600,
            dimension = Dimension(1920, 1080),
        )

    /** [fakeSeasonDetail] 加上一个只含 [sectionEpisode] 的附加分组。 */
    private fun fakeSeasonDetailWithSection(progress: SeasonDetail.UserStatus.Progress? = null) =
        fakeSeasonDetail(progress = progress).copy(
            sections = listOf(Section(id = 1, title = "特别篇", episodes = listOf(sectionEpisode))),
        )

    @Test
    fun `init loads season detail successfully`() =
        runTest(testDispatcher) {
            val detail = fakeSeasonDetail(follow = true)
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns detail

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertThat(state.seasonDetail).isNotNull()
            assertThat(state.seasonDetail?.title).isEqualTo("测试番剧")
            assertThat(state.loading).isFalse()
            assertThat(state.error).isFalse()
            assertThat(state.isFollowing).isTrue()
        }

    @Test
    fun `init sets error on network failure`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } throws IOException("network error")

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertThat(state.seasonDetail).isNull()
            assertThat(state.loading).isFalse()
            assertThat(state.error).isTrue()
        }

    @Test
    fun `toggleFollow calls addSeasonFollow when not following`() =
        runTest(testDispatcher) {
            val detail = fakeSeasonDetail(follow = false)
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns detail
            coEvery { userRepository.addSeasonFollow(any(), any()) } returns "追番成功"

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            viewModel.toggleFollow()
            advanceUntilIdle()

            coVerify { userRepository.addSeasonFollow(seasonId = 100, any()) }
            assertThat(viewModel.uiState.value.isFollowing).isTrue()
        }

    @Test
    fun `toggleFollow pressed twice ends up following and sends one request`() =
        runTest(testDispatcher) {
            val detail = fakeSeasonDetail(follow = false)
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns detail
            val slowResponse = CompletableDeferred<String>()
            coEvery { userRepository.addSeasonFollow(any(), any()) } coAnswers { slowResponse.await() }

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            // 连按两下：不拦的话会发两次追番、状态翻转两次，界面显示未追但服务端已追
            viewModel.toggleFollow()
            testScheduler.runCurrent()
            viewModel.toggleFollow()
            testScheduler.runCurrent()

            coVerify(exactly = 1) { userRepository.addSeasonFollow(any(), any()) }

            slowResponse.complete("追番成功")
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.isFollowing).isTrue()
        }

    @Test
    fun `toggleFollow calls delSeasonFollow when following`() =
        runTest(testDispatcher) {
            val detail = fakeSeasonDetail(follow = true)
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns detail
            coEvery { userRepository.delSeasonFollow(any(), any()) } returns "取消追番成功"

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            viewModel.toggleFollow()
            advanceUntilIdle()

            coVerify { userRepository.delSeasonFollow(seasonId = 100, any()) }
            assertThat(viewModel.uiState.value.isFollowing).isFalse()
        }

    @Test
    fun `onPlay emits NavigateToPlayer with first episode when no progress`() =
        runTest(testDispatcher) {
            val detail = fakeSeasonDetail(progress = null)
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns detail

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            viewModel.uiEffect.test {
                viewModel.onPlay()
                advanceUntilIdle()

                val effect = awaitItem()
                assertThat(effect).isInstanceOf(SeasonDetailUiEffect.NavigateToPlayer::class.java)
                val navEffect = effect as SeasonDetailUiEffect.NavigateToPlayer
                assertThat(navEffect.aid).isEqualTo(10001L)
                assertThat(navEffect.cid).isEqualTo(20001L)
                assertThat(navEffect.epid).isEqualTo(1001)
            }
        }

    @Test
    fun `onPlay emits NavigateToPlayer with last watched episode`() =
        runTest(testDispatcher) {
            val detail =
                fakeSeasonDetail(
                    progress =
                        SeasonDetail.UserStatus.Progress(
                            lastEpId = 1002,
                            lastEpIndex = "第2话",
                            lastTime = 300,
                        ),
                )
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns detail

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            viewModel.uiEffect.test {
                viewModel.onPlay()
                advanceUntilIdle()

                val effect = awaitItem()
                val navEffect = effect as SeasonDetailUiEffect.NavigateToPlayer
                assertThat(navEffect.aid).isEqualTo(10002L)
                assertThat(navEffect.cid).isEqualTo(20002L)
                assertThat(navEffect.epid).isEqualTo(1002)
            }
        }

    // ------------------------------------------------------------------
    // 经由分集 ID 进来（历史里的番剧条目、视频详情页转来）
    // ------------------------------------------------------------------

    @Test
    fun `onPlay starts from the episode in the route when there is no local playback history`() =
        runTest(testDispatcher) {
            // 服务端记录停在第 1 集，而用户是点着第 2 集进来的
            val detail =
                fakeSeasonDetail(
                    progress =
                        SeasonDetail.UserStatus.Progress(
                            lastEpId = 1001,
                            lastEpIndex = "第1话",
                            lastTime = 300,
                        ),
                )
            coEvery { videoDetailRepository.getPgcVideoDetail(1002, null, any()) } returns detail

            viewModel = createViewModel(seasonId = 0L, epid = 1002L)
            advanceUntilIdle()

            viewModel.uiEffect.test {
                viewModel.onPlay()
                advanceUntilIdle()

                val navEffect = awaitItem() as SeasonDetailUiEffect.NavigateToPlayer
                assertThat(navEffect.epid).isEqualTo(1002)
                assertThat(navEffect.aid).isEqualTo(10002L)
            }
        }

    @Test
    fun `season detail drops the server progress time when the route points at another episode`() =
        runTest(testDispatcher) {
            val detail =
                fakeSeasonDetail(
                    progress =
                        SeasonDetail.UserStatus.Progress(
                            lastEpId = 1001,
                            lastEpIndex = "第1话",
                            lastTime = 300,
                        ),
                )
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns detail

            viewModel = createViewModel(seasonId = 0L, epid = 1002L)
            advanceUntilIdle()

            // 第 1 集看到 5 分钟，不能把这段进度套到用户点进来的第 2 集上
            assertThat(viewModel.uiState.value.historyLastPlayedCid).isEqualTo(20002L)
            assertThat(viewModel.uiState.value.historyLastPlayedTime).isEqualTo(0)
        }

    @Test
    fun `season detail keeps the server progress time when the route points at the same episode`() =
        runTest(testDispatcher) {
            val detail =
                fakeSeasonDetail(
                    progress =
                        SeasonDetail.UserStatus.Progress(
                            lastEpId = 1002,
                            lastEpIndex = "第2话",
                            lastTime = 300,
                        ),
                )
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns detail

            viewModel = createViewModel(seasonId = 0L, epid = 1002L)
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.historyLastPlayedCid).isEqualTo(20002L)
            assertThat(viewModel.uiState.value.historyLastPlayedTime).isEqualTo(300)
        }

    @Test
    fun `season detail finds the episode in the route among the extra sections`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns
                fakeSeasonDetailWithSection()

            // PV、特别篇这类分集不在正片列表里，续播位置要在附加分组里找
            viewModel = createViewModel(seasonId = 0L, epid = 1003L)
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.historyLastPlayedCid).isEqualTo(20003L)
        }

    @Test
    fun `season detail finds the episode of the server progress among the extra sections`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns
                fakeSeasonDetailWithSection(
                    progress =
                        SeasonDetail.UserStatus.Progress(
                            lastEpId = 1003,
                            lastEpIndex = "特别篇",
                            lastTime = 300,
                        ),
                )

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.historyLastPlayedCid).isEqualTo(20003L)
            assertThat(viewModel.uiState.value.historyLastPlayedTime).isEqualTo(300)
        }

    @Test
    fun `onPlay resumes an episode in the extra sections`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns
                fakeSeasonDetailWithSection()

            viewModel = createViewModel(seasonId = 0L, epid = 1003L)
            advanceUntilIdle()

            viewModel.uiEffect.test {
                viewModel.onPlay()
                advanceUntilIdle()

                val navEffect = awaitItem() as SeasonDetailUiEffect.NavigateToPlayer
                assertThat(navEffect.epid).isEqualTo(1003)
                assertThat(navEffect.cid).isEqualTo(20003L)
            }
        }

    @Test
    fun `season detail adopts a shared playback history of an episode in the extra sections`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns
                fakeSeasonDetailWithSection()

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            sharedState.value = VideoSharedState(aid = 10003L, lastPlayedCid = 20003L, lastPlayedTime = 45)
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.historyLastPlayedCid).isEqualTo(20003L)
            assertThat(viewModel.uiState.value.historyLastPlayedTime).isEqualTo(45)
        }

    @Test
    fun `onPlay resumes the local playback history over the episode in the route`() =
        runTest(testDispatcher) {
            val detail = fakeSeasonDetail(progress = null)
            // 详情压到订阅之后才回来。真机上订阅先建立（那时详情还是空的）、记录之后不再变化，
            // 只靠订阅收不到它；测试调度器下若让详情立刻返回，订阅时的初始值正好能命中，测不出这一点
            val response = CompletableDeferred<SeasonDetail>()
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } coAnswers {
                response.await()
            }
            // 打开这一页之前，视频详情页已经把这一季第 1 集的稿件历史写了进去
            sharedState.value = VideoSharedState(aid = 10001L, lastPlayedCid = 20001L, lastPlayedTime = 120)

            viewModel = createViewModel(seasonId = 0L, epid = 1002L)
            // 详情还挂着时只能 runCurrent：advanceUntilIdle 会把虚拟时间推过超时，请求就被取消了
            testScheduler.runCurrent()
            response.complete(detail)
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.historyLastPlayedCid).isEqualTo(20001L)
            assertThat(viewModel.uiState.value.historyLastPlayedTime).isEqualTo(120)

            viewModel.uiEffect.test {
                viewModel.onPlay()
                advanceUntilIdle()

                val navEffect = awaitItem() as SeasonDetailUiEffect.NavigateToPlayer
                assertThat(navEffect.epid).isEqualTo(1001)
            }
        }

    @Test
    fun `season detail ignores a shared playback history that is not from this season`() =
        runTest(testDispatcher) {
            val detail = fakeSeasonDetail(progress = null)
            val response = CompletableDeferred<SeasonDetail>()
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } coAnswers {
                response.await()
            }
            sharedState.value = VideoSharedState(aid = 555L, lastPlayedCid = 77777L, lastPlayedTime = 120)

            viewModel = createViewModel(seasonId = 100L)
            testScheduler.runCurrent()
            response.complete(detail)
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.historyLastPlayedCid).isEqualTo(0L)
        }

    @Test
    fun `onPlay falls back to the first episode when the episode in the route is not in this season`() =
        runTest(testDispatcher) {
            val detail = fakeSeasonDetail(progress = null)
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns detail

            viewModel = createViewModel(seasonId = 0L, epid = 9999L)
            advanceUntilIdle()

            viewModel.uiEffect.test {
                viewModel.onPlay()
                advanceUntilIdle()

                val navEffect = awaitItem() as SeasonDetailUiEffect.NavigateToPlayer
                assertThat(navEffect.epid).isEqualTo(1001)
            }
        }

    @Test
    fun `onPlay falls back to the server progress when the episode in the route is not in this season`() =
        runTest(testDispatcher) {
            val detail =
                fakeSeasonDetail(
                    progress =
                        SeasonDetail.UserStatus.Progress(
                            lastEpId = 1002,
                            lastEpIndex = "第2话",
                            lastTime = 300,
                        ),
                )
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns detail

            viewModel = createViewModel(seasonId = 0L, epid = 9999L)
            advanceUntilIdle()

            viewModel.uiEffect.test {
                viewModel.onPlay()
                advanceUntilIdle()

                val navEffect = awaitItem() as SeasonDetailUiEffect.NavigateToPlayer
                assertThat(navEffect.epid).isEqualTo(1002)
            }
        }

    @Test
    fun `onSwitchSeason loads new season detail`() =
        runTest(testDispatcher) {
            val detail1 = fakeSeasonDetail(seasonId = 100, follow = true)
            val detail2 = fakeSeasonDetail(seasonId = 200, follow = false)
            coEvery { videoDetailRepository.getPgcVideoDetail(null, 100, any()) } returns detail1
            coEvery { videoDetailRepository.getPgcVideoDetail(null, 200, any()) } returns detail2

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            assertThat(
                viewModel.uiState.value.seasonDetail
                    ?.seasonId,
            ).isEqualTo(100)
            assertThat(viewModel.uiState.value.isFollowing).isTrue()

            viewModel.onSwitchSeason(200)
            advanceUntilIdle()

            assertThat(
                viewModel.uiState.value.seasonDetail
                    ?.seasonId,
            ).isEqualTo(200)
            assertThat(viewModel.uiState.value.isFollowing).isFalse()
        }

    @Test
    fun `switching seasons twice in a row keeps the season selected last`() =
        runTest(testDispatcher) {
            // 连按两下切季：上一季的请求还在路上，后选的那一季才是要看的
            val staleSeason = fakeSeasonDetail(seasonId = 100)
            val selectedSeason = fakeSeasonDetail(seasonId = 200)
            val stale = CompletableDeferred<Unit>()
            coEvery { videoDetailRepository.getPgcVideoDetail(null, 100, any()) } coAnswers {
                stale.await()
                staleSeason
            }
            coEvery { videoDetailRepository.getPgcVideoDetail(null, 200, any()) } returns selectedSeason
            viewModel = createViewModel(seasonId = 100L)
            runCurrent()

            viewModel.onSwitchSeason(200)
            runCurrent()
            assertThat(
                viewModel.uiState.value.seasonDetail
                    ?.seasonId,
            ).isEqualTo(200)

            // When: 先请求的那一季这时才回来
            stale.complete(Unit)
            advanceUntilIdle()

            // Then: 页面停在最后选的那一季上
            assertThat(
                viewModel.uiState.value.seasonDetail
                    ?.seasonId,
            ).isEqualTo(200)
            assertThat(viewModel.uiState.value.loading).isFalse()
        }

    @Test
    fun `toggleFollow emits toast on failure`() =
        runTest(testDispatcher) {
            val detail = fakeSeasonDetail(follow = false)
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns detail
            coEvery { userRepository.addSeasonFollow(any(), any()) } throws RuntimeException("follow error")

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            viewModel.uiEffect.test {
                viewModel.toggleFollow()
                advanceUntilIdle()

                val effect = awaitItem()
                assertThat(effect).isInstanceOf(SeasonDetailUiEffect.ShowToast::class.java)
                assertThat((effect as SeasonDetailUiEffect.ShowToast).message).contains("追番失败")
            }
        }

    @Test
    fun `toggleFollow is no-op when detail is null`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } throws IOException("error")

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            viewModel.toggleFollow()
            advanceUntilIdle()

            coVerify(exactly = 0) { userRepository.addSeasonFollow(any(), any()) }
            coVerify(exactly = 0) { userRepository.delSeasonFollow(any(), any()) }
        }

    @Test
    fun `toggleFollow with toast message emits ShowToast`() =
        runTest(testDispatcher) {
            val detail = fakeSeasonDetail(follow = false)
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns detail
            coEvery { userRepository.addSeasonFollow(any(), any()) } returns "追番成功！"

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            viewModel.uiEffect.test {
                viewModel.toggleFollow()
                advanceUntilIdle()

                val effect = awaitItem()
                assertThat(effect).isInstanceOf(SeasonDetailUiEffect.ShowToast::class.java)
                assertThat((effect as SeasonDetailUiEffect.ShowToast).message).isEqualTo("追番成功！")
            }
        }

    @Test
    fun `onPlayEpisode emits NavigateToPlayer`() =
        runTest(testDispatcher) {
            val detail = fakeSeasonDetail()
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns detail

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            viewModel.uiEffect.test {
                viewModel.onPlayEpisode(detail.episodes[1])
                advanceUntilIdle()

                val effect = awaitItem()
                assertThat(effect).isInstanceOf(SeasonDetailUiEffect.NavigateToPlayer::class.java)
                val navEffect = effect as SeasonDetailUiEffect.NavigateToPlayer
                assertThat(navEffect.aid).isEqualTo(10002L)
                assertThat(navEffect.cid).isEqualTo(20002L)
            }
        }

    @Test
    fun `onPlay with progress but episode not found falls back to first`() =
        runTest(testDispatcher) {
            val detail =
                fakeSeasonDetail(
                    progress =
                        SeasonDetail.UserStatus.Progress(
                            lastEpId = 9999,
                            lastEpIndex = "不存在",
                            lastTime = 300,
                        ),
                )
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns detail

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            viewModel.uiEffect.test {
                viewModel.onPlay()
                advanceUntilIdle()

                val effect = awaitItem()
                val navEffect = effect as SeasonDetailUiEffect.NavigateToPlayer
                assertThat(navEffect.aid).isEqualTo(10001L)
            }
        }

    @Test
    fun `onPlay with no episodes does nothing`() =
        runTest(testDispatcher) {
            val detail = fakeSeasonDetail().copy(episodes = emptyList())
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns detail

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            viewModel.uiEffect.test {
                viewModel.onPlay()
                advanceUntilIdle()

                expectNoEvents()
            }
        }

    @Test
    fun `onPlay is no-op when detail is null`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } throws IOException("error")

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            viewModel.uiEffect.test {
                viewModel.onPlay()
                advanceUntilIdle()

                expectNoEvents()
            }
        }

    @Test
    fun `onSwitchSeason error sets error state`() =
        runTest(testDispatcher) {
            val detail = fakeSeasonDetail(seasonId = 100, follow = true)
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns detail

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } throws IOException("switch error")
            viewModel.onSwitchSeason(200)
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.error).isTrue()
            assertThat(viewModel.uiState.value.loading).isFalse()
        }

    @Test
    fun `onPlay finds episode in sections`() =
        runTest(testDispatcher) {
            val sectionEpisode =
                Episode(
                    id = 3,
                    aid = 10003L,
                    bvid = "BV10003",
                    cid = 20003L,
                    epid = 1003,
                    title = "特别篇",
                    longTitle = "SP1",
                    cover = "",
                    duration = 600,
                    dimension = Dimension(1920, 1080),
                )
            val detail =
                fakeSeasonDetail().copy(
                    sections =
                        listOf(
                            Section(id = 1, title = "特别篇", episodes = listOf(sectionEpisode)),
                        ),
                )
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns detail

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            viewModel.uiEffect.test {
                viewModel.onPlayEpisode(sectionEpisode)
                advanceUntilIdle()

                val effect = awaitItem()
                val navEffect = effect as SeasonDetailUiEffect.NavigateToPlayer
                assertThat(navEffect.aid).isEqualTo(10003L)
                assertThat(navEffect.epid).isEqualTo(1003)
            }
        }

    @Test
    fun `init seeds historyLastPlayed from server progress`() =
        runTest(testDispatcher) {
            val detail =
                fakeSeasonDetail(
                    progress =
                        SeasonDetail.UserStatus.Progress(
                            lastEpId = 1002,
                            lastEpIndex = "第2话",
                            lastTime = 300,
                        ),
                )
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns detail

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.historyLastPlayedCid).isEqualTo(20002L)
            assertThat(viewModel.uiState.value.historyLastPlayedTime).isEqualTo(300)
        }

    @Test
    fun `shared playback history updates lastPlayed when cid belongs to season`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns fakeSeasonDetail()

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            sharedState.value = VideoSharedState(aid = 10002L, lastPlayedCid = 20002L, lastPlayedTime = 120)
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.historyLastPlayedCid).isEqualTo(20002L)
            assertThat(viewModel.uiState.value.historyLastPlayedTime).isEqualTo(120)
        }

    @Test
    fun `shared playback history ignores cid not in season`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns fakeSeasonDetail()

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            sharedState.value = VideoSharedState(aid = 999L, lastPlayedCid = 99999L, lastPlayedTime = 60)
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.historyLastPlayedCid).isEqualTo(0L)
        }

    @Test
    fun `onPlayEpisode populates player video list from season episodes`() =
        runTest(testDispatcher) {
            val detail = fakeSeasonDetail()
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns detail

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            viewModel.onPlayEpisode(detail.episodes[1])
            advanceUntilIdle()

            val slot = slot<List<VideoListItem>>()
            verify { videoInfoRepository.updateVideoList(capture(slot)) }
            assertThat(slot.captured).hasSize(2)
            assertThat(slot.captured[1].cid).isEqualTo(20002L)
            assertThat(slot.captured[1].epid).isEqualTo(1002)
            assertThat(slot.captured[1].seasonId).isEqualTo(100)
        }

    @Test
    fun `onPlayEpisode hands the player episode titles that carry the episode names`() =
        runTest(testDispatcher) {
            // 番剧接口在有完整标题时把 title 给成纯序号；照搬的话播放器的选集列表里只有 1、2、3
            val first =
                Episode(
                    id = 1,
                    aid = 10001L,
                    bvid = "BV10001",
                    cid = 20001L,
                    epid = 1001,
                    title = "1",
                    longTitle = "神峰奇遇",
                    cover = "",
                    duration = 1440,
                    dimension = null,
                )
            val second =
                first.copy(
                    id = 2,
                    aid = 10002L,
                    bvid = "BV10002",
                    cid = 20002L,
                    epid = 1002,
                    title = "2",
                    longTitle = "七色葫芦",
                )
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns
                fakeSeasonDetail().copy(episodes = listOf(first, second))

            viewModel = createViewModel(seasonId = 100L)
            advanceUntilIdle()

            viewModel.uiEffect.test {
                viewModel.onPlayEpisode(second)
                advanceUntilIdle()

                val navEffect = awaitItem() as SeasonDetailUiEffect.NavigateToPlayer
                // 播放器顶部的标题也来自这里
                assertThat(navEffect.title).isEqualTo("2 七色葫芦")
            }

            val slot = slot<List<VideoListItem>>()
            verify { videoInfoRepository.updateVideoList(capture(slot)) }
            assertThat(slot.captured.map { it.title }).containsExactly("1 神峰奇遇", "2 七色葫芦").inOrder()
        }
}
