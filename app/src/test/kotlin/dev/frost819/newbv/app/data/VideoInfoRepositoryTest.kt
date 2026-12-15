package dev.frost819.newbv.app.data

import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.entity.player.PlayQueueOrder
import dev.frost819.newbv.app.entity.player.VideoListItem
import dev.frost819.newbv.biliapi.entity.ApiType
import dev.frost819.newbv.biliapi.entity.user.Author
import dev.frost819.newbv.biliapi.entity.video.Dimension
import dev.frost819.newbv.biliapi.entity.video.RelatedVideo
import dev.frost819.newbv.biliapi.entity.video.UserActions
import dev.frost819.newbv.biliapi.entity.video.VideoDetail
import dev.frost819.newbv.biliapi.entity.video.VideoPage
import dev.frost819.newbv.biliapi.entity.video.season.Episode
import dev.frost819.newbv.biliapi.entity.video.season.SeasonDetail
import dev.frost819.newbv.biliapi.entity.video.season.Section
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorBlockServer
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorCategory
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorSegment
import dev.frost819.newbv.biliapi.repositories.SponsorBlockRepository
import dev.frost819.newbv.biliapi.repositories.VideoDetailRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.Date

/**
 * [VideoInfoRepository] 的单元测试。
 *
 * 验证 StateFlow 传播：视频列表、详情、相关视频、历史进度的更新与重置。
 */
class VideoInfoRepositoryTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var videoDetailRepository: VideoDetailRepository
    private lateinit var repository: VideoInfoRepository

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        videoDetailRepository = mockk()
        repository = VideoInfoRepository(videoDetailRepository)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun fakeVideoDetail(
        relatedVideos: List<RelatedVideo> = emptyList(),
        history: VideoDetail.History = VideoDetail.History(0, 0),
        aid: Long = 1L,
        pages: List<VideoPage> = emptyList(),
    ): VideoDetail =
        VideoDetail(
            bvid = "BV1xx",
            aid = aid,
            cid = 10L,
            cover = "",
            title = "test",
            publishDate = Date(),
            description = "",
            stat = VideoDetail.Stat(0, 0, 0, 0, 0, 0, 0, 0),
            author = Author(0, "", ""),
            pages = pages,
            ugcSeason = null,
            relatedVideos = relatedVideos,
            redirectToEp = false,
            epid = null,
            argueTip = null,
            tags = emptyList(),
            userActions = UserActions(),
            history = history,
        )

    private fun fakeRelatedVideo(aid: Long = 1L): RelatedVideo =
        RelatedVideo(
            aid = aid,
            cid = 10L,
            cover = "",
            title = "related",
            duration = 60,
            author = null,
            jumpToSeason = false,
            epid = null,
            view = 0,
            danmaku = 0,
        )

    // ── initial state ────────────────────────────────────────────────

    @Test
    fun `initial state has empty videoList`() {
        assertThat(repository.videoList.value).isEmpty()
    }

    @Test
    fun `initial state has null videoDetail`() {
        assertThat(repository.videoDetail.value).isNull()
    }

    @Test
    fun `initial state has empty relatedVideos`() {
        assertThat(repository.relatedVideos.value).isEmpty()
    }

    @Test
    fun `initial state has null videoSharedState`() {
        assertThat(repository.videoSharedState.value).isNull()
    }

    // ── updateVideoList ──────────────────────────────────────────────

    @Test
    fun `updateVideoList propagates to StateFlow`() =
        runTest(testDispatcher) {
            val items =
                listOf(
                    VideoListItem(aid = 1, cid = 10, title = "视频1"),
                    VideoListItem(aid = 2, cid = 20, title = "视频2"),
                )

            repository.updateVideoList(items)
            advanceUntilIdle()

            assertThat(repository.videoList.value).hasSize(2)
            assertThat(repository.videoList.value[0].title).isEqualTo("视频1")
        }

    @Test
    fun `videoList StateFlow emits on update`() =
        runTest(testDispatcher) {
            repository.videoList.test {
                assertThat(awaitItem()).isEmpty()

                val items = listOf(VideoListItem(aid = 1, cid = 10, title = "视频1"))
                repository.updateVideoList(items)
                advanceUntilIdle()

                val emitted = awaitItem()
                assertThat(emitted).hasSize(1)
                assertThat(emitted[0].aid).isEqualTo(1)
            }
        }

    // ── updateVideoDetail ────────────────────────────────────────────

    @Test
    fun `updateVideoDetail sets videoDetail`() =
        runTest(testDispatcher) {
            val detail = fakeVideoDetail()

            repository.updateVideoDetail(detail)
            advanceUntilIdle()

            assertThat(repository.videoDetail.value).isEqualTo(detail)
        }

    @Test
    fun `updateVideoDetail sets relatedVideos from detail`() =
        runTest(testDispatcher) {
            val related = listOf(fakeRelatedVideo(1), fakeRelatedVideo(2))
            val detail = fakeVideoDetail(relatedVideos = related)

            repository.updateVideoDetail(detail)
            advanceUntilIdle()

            assertThat(repository.relatedVideos.value).hasSize(2)
            assertThat(repository.relatedVideos.value[0].aid).isEqualTo(1)
        }

    @Test
    fun `updateVideoDetail sets lastPlayedCid and lastPlayedTime in sharedState`() =
        runTest(testDispatcher) {
            val detail = fakeVideoDetail(history = VideoDetail.History(progress = 300, lastPlayedCid = 999L))

            repository.updateVideoDetail(detail)
            advanceUntilIdle()

            val shared = repository.videoSharedState.value
            assertThat(shared?.lastPlayedCid).isEqualTo(999L)
            assertThat(shared?.lastPlayedTime).isEqualTo(300)
        }

    @Test
    fun `videoDetail StateFlow emits on updateVideoDetail`() =
        runTest(testDispatcher) {
            repository.videoDetail.test {
                assertThat(awaitItem()).isNull()

                val detail = fakeVideoDetail()
                repository.updateVideoDetail(detail)
                advanceUntilIdle()

                assertThat(awaitItem()).isEqualTo(detail)
            }
        }

    // ── loadVideoDetail ──────────────────────────────────────────────

    @Test
    fun `loadVideoDetail success updates all state`() =
        runTest(testDispatcher) {
            val related = listOf(fakeRelatedVideo(10))
            val detail = fakeVideoDetail(relatedVideos = related, history = VideoDetail.History(500, 50L))
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail

            repository.loadVideoDetail(aid = 1L, preferApiType = ApiType.Web)
            advanceUntilIdle()

            assertThat(repository.videoDetail.value).isEqualTo(detail)
            assertThat(repository.relatedVideos.value).hasSize(1)
            assertThat(repository.videoSharedState.value?.lastPlayedCid).isEqualTo(50L)
            assertThat(repository.videoSharedState.value?.lastPlayedTime).isEqualTo(500)
        }

    @Test
    fun `loadVideoDetail failure does not crash and leaves state unchanged`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } throws
                RuntimeException("network error")

            repository.loadVideoDetail(aid = 1L, preferApiType = ApiType.Web)
            advanceUntilIdle()

            assertThat(repository.videoDetail.value).isNull()
            assertThat(repository.relatedVideos.value).isEmpty()
        }

    @Test
    fun `loadVideoDetail uses ApiType Web by default`() =
        runTest(testDispatcher) {
            val detail = fakeVideoDetail()
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail

            repository.loadVideoDetail(aid = 1L, preferApiType = ApiType.Web)
            advanceUntilIdle()

            coVerify { videoDetailRepository.getVideoDetail(1L, ApiType.Web, "") }
        }

    @Test
    fun `loadVideoDetail discards stale response from an older request`() =
        runTest(testDispatcher) {
            // 快速切视频：视频 1 的请求先发后至，不得覆盖视频 2 的详情
            val firstResponseGate = CompletableDeferred<Unit>()
            var callCount = 0
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } coAnswers {
                callCount++
                if (callCount == 1) {
                    firstResponseGate.await()
                    fakeVideoDetail(aid = 1L)
                } else {
                    fakeVideoDetail(aid = 2L)
                }
            }

            val firstRequest = launch { repository.loadVideoDetail(aid = 1L, preferApiType = ApiType.Web) }
            runCurrent()
            repository.loadVideoDetail(aid = 2L, preferApiType = ApiType.Web)
            firstResponseGate.complete(Unit)
            firstRequest.join()

            assertThat(repository.videoDetail.value?.aid).isEqualTo(2L)
        }

    // ── updateUgcPages ───────────────────────────────────────────────

    @Test
    fun `updateUgcPages adds pages to videos with multiple pages`() =
        runTest(testDispatcher) {
            val items = listOf(VideoListItem(aid = 1, cid = 10, title = "视频1"))
            repository.updateVideoList(items)
            advanceUntilIdle()

            val pages =
                listOf(
                    VideoPage(cid = 10L, index = 1, title = "P1", duration = 60, dimension = Dimension(1920, 1080)),
                    VideoPage(cid = 20L, index = 2, title = "P2", duration = 120, dimension = Dimension(1920, 1080)),
                )
            coEvery { videoDetailRepository.getUgcPages(any(), any()) } returns pages

            repository.updateUgcPages(preferApiType = ApiType.Web)
            advanceUntilIdle()

            val updated = repository.videoList.value
            assertThat(updated[0].ugcPages).isNotNull()
            assertThat(updated[0].ugcPages).hasSize(2)
        }

    @Test
    fun `updateUgcPages does not modify single-page videos`() =
        runTest(testDispatcher) {
            val items = listOf(VideoListItem(aid = 1, cid = 10, title = "视频1"))
            repository.updateVideoList(items)
            advanceUntilIdle()

            val singlePage =
                listOf(
                    VideoPage(cid = 10L, index = 1, title = "P1", duration = 60, dimension = Dimension(1920, 1080)),
                )
            coEvery { videoDetailRepository.getUgcPages(any(), any()) } returns singlePage

            repository.updateUgcPages(preferApiType = ApiType.Web)
            advanceUntilIdle()

            assertThat(repository.videoList.value[0].ugcPages).isNull()
        }

    @Test
    fun `updateUgcPages failure leaves item unchanged and is retried on the next call`() =
        runTest(testDispatcher) {
            val items = listOf(VideoListItem(aid = 1, cid = 10, title = "视频1"))
            repository.updateVideoList(items)
            advanceUntilIdle()
            val pages = twoPages()
            coEvery { videoDetailRepository.getUgcPages(any(), any()) } throws RuntimeException("error")

            repository.updateUgcPages(preferApiType = ApiType.Web)
            advanceUntilIdle()

            assertThat(repository.videoList.value[0].ugcPages).isNull()
            assertThat(repository.videoList.value[0].title).isEqualTo("视频1")

            // 失败不能当成「没有子分 P」记下来，下次切集要重试
            coEvery { videoDetailRepository.getUgcPages(any(), any()) } returns pages
            repository.updateUgcPages(preferApiType = ApiType.Web)
            advanceUntilIdle()

            assertThat(repository.videoList.value[0].ugcPages).hasSize(2)
        }

    private fun twoPages(): List<VideoPage> =
        listOf(
            VideoPage(cid = 10L, index = 1, title = "P1", duration = 60, dimension = Dimension(1920, 1080)),
            VideoPage(cid = 20L, index = 2, title = "P2", duration = 120, dimension = Dimension(1920, 1080)),
        )

    @Test
    fun `updateUgcPages reuses the pages of the loaded detail without a request`() =
        runTest(testDispatcher) {
            repository.updateVideoList(listOf(VideoListItem(aid = 1, cid = 10, title = "视频1")))
            repository.updateVideoDetail(fakeVideoDetail(pages = twoPages()))
            coEvery { videoDetailRepository.getUgcPages(any(), any()) } returns twoPages()

            repository.updateUgcPages(preferApiType = ApiType.Web)
            advanceUntilIdle()

            assertThat(repository.videoList.value[0].ugcPages).hasSize(2)
            coVerify(exactly = 0) { videoDetailRepository.getUgcPages(any(), any()) }
        }

    @Test
    fun `updateUgcPages skips bangumi episodes and videos that already have pages`() =
        runTest(testDispatcher) {
            repository.updateVideoList(
                listOf(
                    VideoListItem(aid = 1, cid = 10, title = "番剧分集", epid = 100),
                    VideoListItem(aid = 2, cid = 20, title = "已知分P", ugcPages = twoPages()),
                    VideoListItem(aid = 3, cid = 30, title = "待查"),
                ),
            )
            coEvery { videoDetailRepository.getUgcPages(any(), any()) } returns twoPages()

            repository.updateUgcPages(preferApiType = ApiType.Web)
            advanceUntilIdle()

            coVerify(exactly = 1) { videoDetailRepository.getUgcPages(3L, ApiType.Web) }
            assertThat(repository.videoList.value[0].ugcPages).isNull()
        }

    @Test
    fun `updateUgcPages does not hang the pages of a collection upload under its first episode`() =
        runTest(testDispatcher) {
            // 老番的合集稿件与第 1 集共用 aid（【合集】葫芦兄弟）：播到它时详情里带着全季的分 P。
            // 挂到第 1 集下面的话，选集面板里它下面会多出一份与整季分集重复的分 P
            repository.updateVideoList(
                listOf(
                    VideoListItem(aid = 1, cid = 10, title = "1 神峰奇遇", epid = 100, seasonId = 2514),
                    VideoListItem(aid = 2, cid = 20, title = "2 七色葫芦", epid = 101, seasonId = 2514),
                ),
            )
            repository.updateVideoDetail(fakeVideoDetail(aid = 1, pages = twoPages()))

            repository.updateUgcPages(preferApiType = ApiType.Web)
            advanceUntilIdle()

            assertThat(repository.videoList.value[0].ugcPages).isNull()
        }

    @Test
    fun `updateUgcPages does not request the same video twice`() =
        runTest(testDispatcher) {
            repository.updateVideoList(
                listOf(
                    VideoListItem(aid = 1, cid = 10, title = "视频1"),
                    VideoListItem(aid = 2, cid = 20, title = "视频2"),
                ),
            )
            coEvery { videoDetailRepository.getUgcPages(any(), any()) } returns twoPages()

            // 播放器每切一集都会补一次分 P：第二次不应再发请求
            repository.updateUgcPages(preferApiType = ApiType.Web)
            repository.updateUgcPages(preferApiType = ApiType.Web)
            advanceUntilIdle()

            coVerify(exactly = 2) { videoDetailRepository.getUgcPages(any(), any()) }
            assertThat(repository.videoList.value.map { it.ugcPages?.size }).containsExactly(2, 2)
        }

    @Test
    fun `updateUgcPages forgets cached pages of videos that left the list`() =
        runTest(testDispatcher) {
            repository.updateVideoList(listOf(VideoListItem(aid = 1, cid = 10, title = "视频1")))
            coEvery { videoDetailRepository.getUgcPages(any(), any()) } returns twoPages()
            repository.updateUgcPages(preferApiType = ApiType.Web)
            advanceUntilIdle()

            // 换成另一个播放列表后再换回来，缓存已清，重新请求
            repository.updateVideoList(listOf(VideoListItem(aid = 9, cid = 90, title = "视频9")))
            repository.updateVideoList(listOf(VideoListItem(aid = 1, cid = 10, title = "视频1")))
            repository.updateUgcPages(preferApiType = ApiType.Web)
            advanceUntilIdle()

            coVerify(exactly = 2) { videoDetailRepository.getUgcPages(1L, ApiType.Web) }
        }

    @Test
    fun `updateUgcPages limits how many requests run at once`() =
        runTest(testDispatcher) {
            repository.updateVideoList((1L..5L).map { VideoListItem(aid = it, cid = it * 10, title = "视频$it") })
            val started = mutableListOf<Long>()
            val gates = (1L..5L).associateWith { CompletableDeferred<Unit>() }
            coEvery { videoDetailRepository.getUgcPages(any(), any()) } coAnswers {
                val aid = firstArg<Long>()
                started += aid
                gates.getValue(aid).await()
                twoPages()
            }

            val job = launch { repository.updateUgcPages(preferApiType = ApiType.Web) }
            runCurrent()
            assertThat(started).containsExactly(1L, 2L, 3L).inOrder()

            gates.getValue(1L).complete(Unit)
            runCurrent()
            assertThat(started).containsExactly(1L, 2L, 3L, 4L).inOrder()

            gates.values.forEach { it.complete(Unit) }
            job.join()
            assertThat(started).hasSize(5)
        }

    @Test
    fun `updateUgcPages applies results to the list present when requests finish`() =
        runTest(testDispatcher) {
            repository.updateVideoList(
                listOf(
                    VideoListItem(aid = 1, cid = 10, title = "视频1"),
                    VideoListItem(aid = 2, cid = 20, title = "视频2"),
                ),
            )
            val slowResponse = CompletableDeferred<Unit>()
            coEvery { videoDetailRepository.getUgcPages(any(), any()) } coAnswers {
                if (firstArg<Long>() == 1L) slowResponse.await()
                twoPages()
            }

            val job = launch { repository.updateUgcPages(preferApiType = ApiType.Web) }
            runCurrent()
            // 请求期间用户换了播放列表：还在列表里的视频拿到分 P，新视频不受影响
            repository.updateVideoList(
                listOf(
                    VideoListItem(aid = 1, cid = 10, title = "改了标题"),
                    VideoListItem(aid = 9, cid = 90, title = "视频9"),
                ),
            )
            slowResponse.complete(Unit)
            job.join()

            val list = repository.videoList.value
            assertThat(list.map { it.aid }).containsExactly(1L, 9L).inOrder()
            assertThat(list[0].title).isEqualTo("改了标题")
            assertThat(list[0].ugcPages).hasSize(2)
            assertThat(list[1].ugcPages).isNull()
        }

    @Test
    fun `updateUgcPages is cancelled together with the caller`() =
        runTest(testDispatcher) {
            repository.updateVideoList((1L..5L).map { VideoListItem(aid = it, cid = it * 10, title = "视频$it") })
            coEvery { videoDetailRepository.getUgcPages(any(), any()) } coAnswers {
                CompletableDeferred<List<VideoPage>>().await()
            }

            val job = launch { repository.updateUgcPages(preferApiType = ApiType.Web) }
            runCurrent()
            job.cancelAndJoin()

            // 取消后不再发起剩余请求，列表保持原样
            coVerify(exactly = 3) { videoDetailRepository.getUgcPages(any(), any()) }
            assertThat(repository.videoList.value.all { it.ugcPages == null }).isTrue()
        }

    // ── getPgcEpisodes ───────────────────────────────────────────────

    private fun fakeEpisode(
        id: Int,
        aid: Long,
        cid: Long,
        title: String = "$id",
        longTitle: String = "第${id}集",
    ) = Episode(
        id = id,
        aid = aid,
        bvid = "BV$id",
        cid = cid,
        epid = id * 100,
        title = title,
        longTitle = longTitle,
        cover = "",
        duration = 1440,
        dimension = null,
    )

    private fun fakeSeasonDetail(
        episodes: List<Episode>,
        sections: List<Section> = emptyList(),
        seasonId: Int = 2514,
    ) = SeasonDetail(
        title = "葫芦兄弟",
        styles = emptyList(),
        cover = "",
        description = "",
        subType = 4,
        seasonId = seasonId,
        userStatus = SeasonDetail.UserStatus(follow = false, pay = false),
        publish = SeasonDetail.Publish(isPublished = true, publishDate = ""),
        newEpDesc = "",
        episodes = episodes,
        sections = sections,
    )

    @Test
    fun `getPgcEpisodes returns main and extra episodes with display titles`() =
        runTest(testDispatcher) {
            val pv = fakeEpisode(id = 9, aid = 900L, cid = 9000L, title = "预告", longTitle = "")
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns
                fakeSeasonDetail(
                    episodes = listOf(fakeEpisode(1, 100L, 1000L), fakeEpisode(2, 200L, 2000L)),
                    sections = listOf(Section(id = 5, title = "PV", episodes = listOf(pv))),
                )

            val items = repository.getPgcEpisodes(epid = 100, preferApiType = ApiType.Web)

            // 番剧接口的 title 只是序号，选集列表里要带上完整标题
            assertThat(items)
                .containsExactly(
                    VideoListItem(aid = 100L, cid = 1000L, epid = 100, seasonId = 2514, title = "1 第1集"),
                    VideoListItem(aid = 200L, cid = 2000L, epid = 200, seasonId = 2514, title = "2 第2集"),
                    VideoListItem(aid = 900L, cid = 9000L, epid = 900, seasonId = 2514, title = "预告"),
                ).inOrder()
            coVerify(exactly = 1) {
                videoDetailRepository.getPgcVideoDetail(
                    epid = 100,
                    seasonId = null,
                    preferApiType = ApiType.Web,
                )
            }
        }

    @Test
    fun `getPgcEpisodes passes the preferred api type`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns
                fakeSeasonDetail(episodes = listOf(fakeEpisode(1, 100L, 1000L)))

            repository.getPgcEpisodes(epid = 100, preferApiType = ApiType.App)

            coVerify(exactly = 1) {
                videoDetailRepository.getPgcVideoDetail(
                    epid = 100,
                    seasonId = null,
                    preferApiType = ApiType.App,
                )
            }
        }

    @Test
    fun `getPgcEpisodes returns null when the request fails`() =
        runTest(testDispatcher) {
            // 取不到整季分集只意味着没有选集列表，不能影响播放
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } throws
                RuntimeException("risk control")

            assertThat(repository.getPgcEpisodes(epid = 100, preferApiType = ApiType.Web)).isNull()
        }

    @Test
    fun `getPgcEpisodes returns null when the season has no episodes`() =
        runTest(testDispatcher) {
            // 空列表不能拿去替换播放列表，否则当前这一集也从选集里消失
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } returns
                fakeSeasonDetail(episodes = emptyList())

            assertThat(repository.getPgcEpisodes(epid = 100, preferApiType = ApiType.Web)).isNull()
        }

    @Test
    fun `getPgcEpisodes gives up when the request does not return in time`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } coAnswers {
                CompletableDeferred<SeasonDetail>().await()
            }
            // 哨兵：区分「还没返回」和「返回了 null」
            val pending = listOf(VideoListItem(aid = -1, cid = -1, title = "pending"))
            var result: List<VideoListItem>? = pending

            val job = launch { result = repository.getPgcEpisodes(epid = 100, preferApiType = ApiType.Web) }
            runCurrent()
            assertThat(result).isEqualTo(pending)

            advanceTimeBy(10_000L)
            runCurrent()

            assertThat(result).isNull()
            job.join()
        }

    @Test
    fun `getPgcEpisodes is cancelled together with the caller`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getPgcVideoDetail(any(), any(), any()) } coAnswers {
                CompletableDeferred<SeasonDetail>().await()
            }

            var returned = false
            val job =
                launch {
                    repository.getPgcEpisodes(epid = 100, preferApiType = ApiType.Web)
                    returned = true
                }
            runCurrent()
            job.cancelAndJoin()

            // 取消必须原样抛出：被吞成 null 的话调用方会把它当成「没有分集」继续往下走
            assertThat(returned).isFalse()
        }

    // ── updateHistory ────────────────────────────────────────────────

    @Test
    fun `updateHistory sets lastPlayedCid and lastPlayedTime in sharedState`() =
        runTest(testDispatcher) {
            repository.updateHistory(progress = 600, lastPlayedCid = 200L)
            advanceUntilIdle()

            assertThat(repository.videoSharedState.value?.lastPlayedCid).isEqualTo(200L)
            assertThat(repository.videoSharedState.value?.lastPlayedTime).isEqualTo(600)
        }

    @Test
    fun `updateHistory with negative progress sets negative value`() =
        runTest(testDispatcher) {
            repository.updateHistory(progress = -1, lastPlayedCid = 0L)
            advanceUntilIdle()

            assertThat(repository.videoSharedState.value?.lastPlayedTime).isEqualTo(-1)
        }

    @Test
    fun `videoSharedState emits lastPlayedCid on updateHistory`() =
        runTest(testDispatcher) {
            repository.videoSharedState.test {
                assertThat(awaitItem()).isNull()

                repository.updateHistory(progress = 100, lastPlayedCid = 42L)
                advanceUntilIdle()

                val shared = awaitItem()
                assertThat(shared?.lastPlayedCid).isEqualTo(42L)
            }
        }

    @Test
    fun `isDetailFresh only reuses the same video's detail within the time limit`() =
        runTest(testDispatcher) {
            var nowMs = 1_000L
            repository.now = { nowMs }
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns fakeVideoDetail(aid = 1L)
            assertThat(repository.isDetailFresh(aid = 1L, maxAgeMs = 120_000L)).isFalse()

            repository.loadVideoDetail(aid = 1L, preferApiType = ApiType.Web)
            advanceUntilIdle()

            // 刚加载过：复用
            assertThat(repository.isDetailFresh(aid = 1L, maxAgeMs = 120_000L)).isTrue()
            // 别的视频的详情不算
            assertThat(repository.isDetailFresh(aid = 2L, maxAgeMs = 120_000L)).isFalse()
            // 不给时限就不复用
            assertThat(repository.isDetailFresh(aid = 1L, maxAgeMs = 0L)).isFalse()
            // 到点即失效
            nowMs += 120_001L
            assertThat(repository.isDetailFresh(aid = 1L, maxAgeMs = 120_000L)).isFalse()
            // 时钟往回走（系统校时）同样不复用，宁可多取一次
            nowMs = 500L
            assertThat(repository.isDetailFresh(aid = 1L, maxAgeMs = 120_000L)).isFalse()
        }

    @Test
    fun `isDetailFresh does not reuse a detail cleared by reset`() =
        runTest(testDispatcher) {
            repository.now = { 1_000L }
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns fakeVideoDetail(aid = 1L)
            repository.loadVideoDetail(aid = 1L, preferApiType = ApiType.Web)
            advanceUntilIdle()

            repository.reset()

            assertThat(repository.isDetailFresh(aid = 1L, maxAgeMs = 120_000L)).isFalse()
        }

    // ── reset ────────────────────────────────────────────────────────

    @Test
    fun `reset clears all state`() =
        runTest(testDispatcher) {
            val items = listOf(VideoListItem(aid = 1, cid = 10, title = "视频1"))
            repository.updateVideoList(items)
            repository.updateVideoDetail(fakeVideoDetail())
            repository.updateHistory(progress = 100, lastPlayedCid = 50L)
            advanceUntilIdle()

            assertThat(repository.videoList.value).isNotEmpty()
            assertThat(repository.videoDetail.value).isNotNull()

            repository.reset()
            advanceUntilIdle()

            assertThat(repository.videoList.value).isEmpty()
            assertThat(repository.videoDetail.value).isNull()
            assertThat(repository.relatedVideos.value).isEmpty()
            assertThat(repository.videoSharedState.value).isNull()
        }

    // ── 「播放全部」的队列 ──────────────────────────────────────────

    private fun queueItem(aid: Long) = VideoListItem(aid = aid, cid = aid * 10, title = "视频$aid")

    @Test
    fun `a play queue becomes the video list and ends when another list is set`() =
        runTest(testDispatcher) {
            val items = listOf(queueItem(1), queueItem(2))

            val started =
                repository.startPlayQueue(title = "稍后再看", order = PlayQueueOrder.Sequential, items = items)

            assertThat(started).isTrue()
            assertThat(repository.videoList.value).containsExactlyElementsIn(items).inOrder()
            assertThat(repository.playQueue.value?.title).isEqualTo("稍后再看")
            assertThat(repository.playQueue.value?.canLoadMore).isFalse()

            // 在播放器里打开另一个视频的详情页：它自己的列表填进来，队列到此为止
            repository.updateVideoList(listOf(queueItem(9)))

            assertThat(repository.playQueue.value).isNull()
            assertThat(repository.videoList.value.map { it.aid }).containsExactly(9L)
        }

    @Test
    fun `a play queue without videos is not started`() =
        runTest(testDispatcher) {
            val started = repository.startPlayQueue("空", PlayQueueOrder.Sequential, emptyList())

            assertThat(started).isFalse()
            assertThat(repository.playQueue.value).isNull()
            assertThat(repository.videoList.value).isEmpty()
        }

    @Test
    fun `the next page of a queue is only fetched when it is almost played through`() =
        runTest(testDispatcher) {
            var page = 0
            repository.startPlayQueue(
                title = "收藏夹",
                order = PlayQueueOrder.Sequential,
                items = (1L..4L).map { queueItem(it) },
                loadMore = {
                    page += 1
                    // 第 3 页是空的：收藏夹到底了
                    if (page >= 3) emptyList() else listOf(queueItem(10L + page))
                },
            )

            // 后面还有 3 项，先不取
            assertThat(repository.extendPlayQueue(currentAid = 1L)).isFalse()
            assertThat(page).isEqualTo(0)

            // 只剩 2 项：取第 2 页
            assertThat(repository.extendPlayQueue(currentAid = 2L)).isTrue()
            assertThat(page).isEqualTo(1)
            assertThat(repository.videoList.value.map { it.aid }).containsExactly(1L, 2L, 3L, 4L, 11L).inOrder()

            // 补进来一项之后后面又够了，先不取
            assertThat(repository.extendPlayQueue(currentAid = 2L)).isFalse()
            assertThat(page).isEqualTo(1)

            assertThat(repository.extendPlayQueue(currentAid = 3L)).isTrue()
            assertThat(page).isEqualTo(2)
            assertThat(repository.videoList.value.map { it.aid }).containsExactly(1L, 2L, 3L, 4L, 11L, 12L).inOrder()

            // 空页：到底了，之后不再去取
            assertThat(repository.extendPlayQueue(currentAid = 12L)).isFalse()
            assertThat(page).isEqualTo(3)
            assertThat(repository.playQueue.value?.canLoadMore).isFalse()
            assertThat(repository.extendPlayQueue(currentAid = 12L)).isFalse()
            assertThat(page).isEqualTo(3)
        }

    @Test
    fun `a queue without a loader never fetches anything`() =
        runTest(testDispatcher) {
            repository.startPlayQueue("稍后再看", PlayQueueOrder.Reverse, listOf(queueItem(1)))

            assertThat(repository.extendPlayQueue(currentAid = 1L)).isFalse()
            assertThat(repository.videoList.value.map { it.aid }).containsExactly(1L)
        }

    @Test
    fun `videos already in the queue are not added twice when a page arrives`() =
        runTest(testDispatcher) {
            repository.startPlayQueue("收藏夹", PlayQueueOrder.Sequential, listOf(queueItem(1), queueItem(2))) {
                listOf(queueItem(2), queueItem(3))
            }

            assertThat(repository.extendPlayQueue(currentAid = 2L)).isTrue()
            assertThat(repository.videoList.value.map { it.aid }).containsExactly(1L, 2L, 3L).inOrder()
        }

    @Test
    fun `a page that arrives after the queue was replaced is dropped`() =
        runTest(testDispatcher) {
            val page = CompletableDeferred<List<VideoListItem>?>()
            repository.startPlayQueue("收藏夹", PlayQueueOrder.Sequential, listOf(queueItem(1))) { page.await() }

            val extending = launch { repository.extendPlayQueue(currentAid = 1L) }
            runCurrent()
            // 等这一页的时候，用户在播放器里打开了另一个视频的详情页
            repository.updateVideoList(listOf(queueItem(9)))
            page.complete(listOf(queueItem(2)))
            extending.join()

            assertThat(repository.videoList.value.map { it.aid }).containsExactly(9L)
            assertThat(repository.playQueue.value).isNull()
        }

    @Test
    fun `a queue stops growing at its size limit`() =
        runTest(testDispatcher) {
            val full = (1L..PLAY_QUEUE_MAX_ITEMS.toLong()).map { queueItem(it) }
            repository.startPlayQueue("收藏夹", PlayQueueOrder.Sequential, full) { listOf(queueItem(50_000L)) }

            assertThat(repository.extendPlayQueue(currentAid = full.last().aid)).isFalse()
            assertThat(repository.videoList.value).hasSize(PLAY_QUEUE_MAX_ITEMS)
        }

    @Test
    fun `inside a queue only the videos right after the current one get their pages`() =
        runTest(testDispatcher) {
            val requested = mutableListOf<Long>()
            repository.startPlayQueue("收藏夹", PlayQueueOrder.Sequential, (1L..10L).map { queueItem(it) })
            coEvery { videoDetailRepository.getUgcPages(any(), any()) } coAnswers {
                requested += firstArg<Long>()
                twoPages()
            }

            repository.updateUgcPages(preferApiType = ApiType.Web, currentAid = 4L)
            advanceUntilIdle()

            // 当前视频及其后 3 项；再往后等播到了再补
            assertThat(requested).containsExactly(4L, 5L, 6L, 7L).inOrder()
        }

    @Test
    fun `without a queue every video in the list gets its pages`() =
        runTest(testDispatcher) {
            val requested = mutableListOf<Long>()
            repository.updateVideoList((1L..6L).map { queueItem(it) })
            coEvery { videoDetailRepository.getUgcPages(any(), any()) } coAnswers {
                requested += firstArg<Long>()
                twoPages()
            }

            repository.updateUgcPages(preferApiType = ApiType.Web, currentAid = 4L)
            advanceUntilIdle()

            assertThat(requested).containsExactly(1L, 2L, 3L, 4L, 5L, 6L).inOrder()
        }

    @Test
    fun `reset ends a play queue`() =
        runTest(testDispatcher) {
            repository.startPlayQueue("稍后再看", PlayQueueOrder.Sequential, listOf(queueItem(1)))

            repository.reset()

            assertThat(repository.playQueue.value).isNull()
            assertThat(repository.videoList.value).isEmpty()
        }

    // ── 空降助手 ─────────────────────────────────────────────

    private val sponsorCategories = setOf(SponsorCategory.Sponsor, SponsorCategory.Intro)

    @Test
    fun `sponsor segments come back sorted as the node gave them`() =
        runTest(testDispatcher) {
            val sponsorBlockRepository = mockk<SponsorBlockRepository>()
            val withSponsor = VideoInfoRepository(videoDetailRepository, sponsorBlockRepository)
            val segments = listOf(SponsorSegment("a", SponsorCategory.Sponsor, 1_000L, 2_000L))
            coEvery {
                sponsorBlockRepository.getSkipSegments(
                    "BV1oK411q7mp",
                    934994900L,
                    sponsorCategories,
                    SponsorBlockServer.Primary,
                )
            } returns segments

            val result =
                withSponsor.getSponsorSegments(
                    "BV1oK411q7mp",
                    934994900L,
                    sponsorCategories,
                    SponsorBlockServer.Primary,
                )

            assertThat(result).isEqualTo(segments)
        }

    @Test
    fun `a node error yields no segments instead of throwing`() =
        runTest(testDispatcher) {
            val sponsorBlockRepository = mockk<SponsorBlockRepository>()
            val withSponsor = VideoInfoRepository(videoDetailRepository, sponsorBlockRepository)
            coEvery {
                sponsorBlockRepository.getSkipSegments(any(), any(), any(), any())
            } throws IOException("connection reset")

            val result =
                withSponsor.getSponsorSegments("BV1oK411q7mp", 934994900L, sponsorCategories, SponsorBlockServer.Backup)

            assertThat(result).isEmpty()
        }

    @Test
    fun `a node that does not answer in time yields no segments`() =
        runTest(testDispatcher) {
            val sponsorBlockRepository = mockk<SponsorBlockRepository>()
            val withSponsor = VideoInfoRepository(videoDetailRepository, sponsorBlockRepository)
            coEvery {
                sponsorBlockRepository.getSkipSegments(any(), any(), any(), any())
            } coAnswers {
                delay(60_000L)
                emptyList()
            }

            val result =
                withSponsor.getSponsorSegments(
                    "BV1oK411q7mp",
                    934994900L,
                    sponsorCategories,
                    SponsorBlockServer.Primary,
                )

            assertThat(result).isEmpty()
        }
}
