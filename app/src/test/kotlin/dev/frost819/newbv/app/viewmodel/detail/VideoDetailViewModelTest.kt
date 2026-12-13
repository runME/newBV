package dev.frost819.newbv.app.viewmodel.detail

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.data.VideoInfoRepository
import dev.frost819.newbv.app.data.VideoSharedState
import dev.frost819.newbv.biliapi.entity.FavoriteFolderMetadata
import dev.frost819.newbv.biliapi.entity.user.Author
import dev.frost819.newbv.biliapi.entity.video.Dimension
import dev.frost819.newbv.biliapi.entity.video.UserActions
import dev.frost819.newbv.biliapi.entity.video.VideoDetail
import dev.frost819.newbv.biliapi.entity.video.VideoPage
import dev.frost819.newbv.biliapi.entity.video.season.Episode
import dev.frost819.newbv.biliapi.entity.video.season.Section
import dev.frost819.newbv.biliapi.entity.video.season.UgcSeason
import dev.frost819.newbv.biliapi.http.entity.video.OneClickTripleAction
import dev.frost819.newbv.biliapi.repositories.CoinRepository
import dev.frost819.newbv.biliapi.repositories.FavoriteRepository
import dev.frost819.newbv.biliapi.repositories.LikeRepository
import dev.frost819.newbv.biliapi.repositories.OneClickTripleActionRepository
import dev.frost819.newbv.biliapi.repositories.UserRepository
import dev.frost819.newbv.biliapi.repositories.VideoDetailRepository
import dev.frost819.newbv.data.datastore.Prefs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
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
import java.util.Date

/**
 * [VideoDetailViewModel] 的单元测试。
 *
 * 验证详情数据加载、点赞/投币/收藏操作、一键三连、超时/错误处理。
 * 使用 MockK mock 所有 Repository。
 */
class VideoDetailViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    private lateinit var videoDetailRepository: VideoDetailRepository
    private lateinit var likeRepository: LikeRepository
    private lateinit var coinRepository: CoinRepository
    private lateinit var favoriteRepository: FavoriteRepository
    private lateinit var oneClickTripleActionRepository: OneClickTripleActionRepository
    private lateinit var userRepository: UserRepository
    private lateinit var videoInfoRepository: VideoInfoRepository
    private lateinit var viewModel: VideoDetailViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        videoDetailRepository = mockk()
        likeRepository = mockk()
        coinRepository = mockk()
        favoriteRepository = mockk()
        oneClickTripleActionRepository = mockk()
        userRepository = mockk()
        videoInfoRepository = mockk(relaxed = true)
        every { videoInfoRepository.videoSharedState } returns MutableStateFlow(null)

        mockkObject(Prefs)
        coEvery { Prefs.isLogin } returns false
    }

    @AfterEach
    fun tearDown() {
        io.mockk.unmockkObject(Prefs)
        Dispatchers.resetMain()
    }

    private fun createViewModel(aid: Long = 1L): VideoDetailViewModel {
        val savedStateHandle = SavedStateHandle(mapOf("aid" to aid))
        return VideoDetailViewModel(
            videoDetailRepository = videoDetailRepository,
            likeRepository = likeRepository,
            coinRepository = coinRepository,
            favoriteRepository = favoriteRepository,
            oneClickTripleActionRepository = oneClickTripleActionRepository,
            userRepository = userRepository,
            videoInfoRepository = videoInfoRepository,
            savedStateHandle = savedStateHandle,
        )
    }

    private fun fakeVideoDetail(aid: Long = 1L) =
        VideoDetail(
            bvid = "BV$aid",
            aid = aid,
            cid = 100L,
            cover = "https://example.com/cover.jpg",
            title = "测试视频 $aid",
            publishDate = Date(1700000000000L),
            description = "这是测试视频描述",
            stat =
                VideoDetail.Stat(
                    view = 10000,
                    danmaku = 500,
                    reply = 200,
                    favorite = 300,
                    coin = 100,
                    share = 50,
                    like = 800,
                    historyRank = 0,
                ),
            author = Author(mid = 999L, name = "测试UP", face = ""),
            pages =
                listOf(
                    VideoPage(cid = 100L, index = 1, title = "P1", duration = 600, dimension = mockk()),
                ),
            ugcSeason = null,
            relatedVideos = emptyList(),
            redirectToEp = false,
            epid = null,
            argueTip = null,
            tags = emptyList(),
            userActions = UserActions(),
            history = VideoDetail.History(0, 0),
        )

    @Test
    fun `init loads video detail successfully`() =
        runTest(testDispatcher) {
            val detail = fakeVideoDetail()
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail

            viewModel = createViewModel(aid = 1L)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertThat(state.detail).isNotNull()
            assertThat(state.detail?.title).isEqualTo("测试视频 1")
            assertThat(state.loading).isFalse()
            assertThat(state.error).isFalse()
        }

    @Test
    fun `init sets error on network failure`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } throws IOException("network error")

            viewModel = createViewModel(aid = 1L)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertThat(state.detail).isNull()
            assertThat(state.error).isTrue()
            assertThat(state.loading).isFalse()
            assertThat(state.errorTip).contains("network error")
        }

    @Test
    fun `toggleLike updates liked state on success`() =
        runTest(testDispatcher) {
            val detail =
                fakeVideoDetail().copy(
                    userActions = UserActions(like = false, coin = false, favorite = false),
                )
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail
            coEvery { likeRepository.updateVideoLiked(any(), any(), any(), any()) } returns Unit

            viewModel = createViewModel(aid = 1L)
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.isLiked).isFalse()

            viewModel.toggleLike(true)
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.isLiked).isTrue()
        }

    @Test
    fun `toggleLike emits toast on failure`() =
        runTest(testDispatcher) {
            val detail = fakeVideoDetail()
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail
            coEvery { likeRepository.updateVideoLiked(any(), any(), any(), any()) } throws Exception("already liked")

            viewModel = createViewModel(aid = 1L)
            advanceUntilIdle()

            viewModel.uiEffect.test {
                viewModel.toggleLike(true)
                advanceUntilIdle()

                val effect = awaitItem()
                assertThat(effect).isInstanceOf(VideoDetailUiEffect.ShowToast::class.java)
                assertThat((effect as VideoDetailUiEffect.ShowToast).message).contains("点赞失败")
            }
        }

    @Test
    fun `sendCoin updates coined state on success`() =
        runTest(testDispatcher) {
            val detail =
                fakeVideoDetail().copy(
                    userActions = UserActions(coin = false),
                )
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail
            coEvery { coinRepository.sendVideoCoin(any(), any(), any(), any()) } returns Unit

            viewModel = createViewModel(aid = 1L)
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.isCoined).isFalse()

            viewModel.sendCoin()
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.isCoined).isTrue()
        }

    @Test
    fun `sendCoin emits toast on failure`() =
        runTest(testDispatcher) {
            val detail = fakeVideoDetail()
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail
            coEvery { coinRepository.sendVideoCoin(any(), any(), any(), any()) } throws Exception("no coins")

            viewModel = createViewModel(aid = 1L)
            advanceUntilIdle()

            viewModel.uiEffect.test {
                viewModel.sendCoin()
                advanceUntilIdle()

                val effect = awaitItem()
                assertThat(effect).isInstanceOf(VideoDetailUiEffect.ShowToast::class.java)
                assertThat((effect as VideoDetailUiEffect.ShowToast).message).contains("投币失败")
            }
        }

    @Test
    fun `sendCoin pressed twice before the first request finishes sends one request`() =
        runTest(testDispatcher) {
            val detail =
                fakeVideoDetail().copy(
                    userActions = UserActions(coin = false),
                )
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail
            val slowResponse = CompletableDeferred<Unit>()
            coEvery { coinRepository.sendVideoCoin(any(), any(), any(), any()) } coAnswers {
                slowResponse.await()
            }

            viewModel = createViewModel(aid = 1L)
            advanceUntilIdle()

            // 遥控器连按两下投币，第一下的请求还没回来：不能再扣一枚硬币
            viewModel.sendCoin()
            testScheduler.runCurrent()
            viewModel.sendCoin()
            testScheduler.runCurrent()

            coVerify(exactly = 1) { coinRepository.sendVideoCoin(any(), any(), any(), any()) }

            slowResponse.complete(Unit)
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.isCoined).isTrue()
        }

    @Test
    fun `sendCoin can be pressed again after a failed request`() =
        runTest(testDispatcher) {
            val detail = fakeVideoDetail()
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail
            coEvery { coinRepository.sendVideoCoin(any(), any(), any(), any()) } throws Exception("no coins")

            viewModel = createViewModel(aid = 1L)
            advanceUntilIdle()

            viewModel.sendCoin()
            advanceUntilIdle()
            viewModel.sendCoin()
            advanceUntilIdle()

            // 失败后守卫要归还，否则一次网络错误之后投币按钮就永久点不动了
            coVerify(exactly = 2) { coinRepository.sendVideoCoin(any(), any(), any(), any()) }
        }

    @Test
    fun `toggleFollow pressed twice ends up following and sends one request`() =
        runTest(testDispatcher) {
            val detail = fakeVideoDetail()
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail
            val slowResponse = CompletableDeferred<Boolean>()
            coEvery { userRepository.followUser(any(), any()) } coAnswers { slowResponse.await() }

            viewModel = createViewModel()
            advanceUntilIdle()
            assertThat(viewModel.uiState.value.isFollowing).isFalse()

            // 连按两下：第二次读到的还是「未关注」，不拦的话会发两次关注、状态翻转两次
            viewModel.toggleFollow()
            testScheduler.runCurrent()
            viewModel.toggleFollow()
            testScheduler.runCurrent()

            coVerify(exactly = 1) { userRepository.followUser(any(), any()) }

            slowResponse.complete(true)
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.isFollowing).isTrue()
        }

    @Test
    fun `aid property matches route parameter`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns fakeVideoDetail()

            viewModel = createViewModel(aid = 999L)
            advanceUntilIdle()

            assertThat(viewModel.aid).isEqualTo(999L)
            coVerify { videoDetailRepository.getVideoDetail(aid = 999L, any(), any()) }
        }

    @Test
    fun `toggleFollow follows UP on success`() =
        runTest(testDispatcher) {
            val detail = fakeVideoDetail()
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail
            coEvery { userRepository.followUser(any(), any()) } returns true

            viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.toggleFollow()
            advanceUntilIdle()

            coVerify { userRepository.followUser(mid = 999L, any()) }
            assertThat(viewModel.uiState.value.isFollowing).isTrue()
        }

    @Test
    fun `toggleFollow unfollows UP on success`() =
        runTest(testDispatcher) {
            val detail = fakeVideoDetail()
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail
            coEvery { Prefs.isLogin } returns true
            coEvery { userRepository.checkIsFollowing(any()) } returns true
            coEvery { userRepository.unfollowUser(any(), any()) } returns true

            viewModel = createViewModel()
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.isFollowing).isTrue()

            viewModel.toggleFollow()
            advanceUntilIdle()

            coVerify { userRepository.unfollowUser(mid = 999L, any()) }
            assertThat(viewModel.uiState.value.isFollowing).isFalse()
        }

    @Test
    fun `toggleFollow emits toast on failure`() =
        runTest(testDispatcher) {
            val detail = fakeVideoDetail()
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail
            coEvery { userRepository.followUser(any(), any()) } throws RuntimeException("already followed")

            viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.uiEffect.test {
                viewModel.toggleFollow()
                advanceUntilIdle()

                val effect = awaitItem()
                assertThat(effect).isInstanceOf(VideoDetailUiEffect.ShowToast::class.java)
                assertThat((effect as VideoDetailUiEffect.ShowToast).message).contains("关注失败")
            }
        }

    @Test
    fun `toggleFollow is no-op when detail is null`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } throws RuntimeException("error")

            viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.toggleFollow()
            advanceUntilIdle()

            coVerify(exactly = 0) { userRepository.followUser(any(), any()) }
            coVerify(exactly = 0) { userRepository.unfollowUser(any(), any()) }
        }

    @Test
    fun `updateFavorite updates favorite state on success`() =
        runTest(testDispatcher) {
            val detail = fakeVideoDetail()
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail
            coEvery { favoriteRepository.updateVideoToFavoriteFolder(any(), any(), any(), any()) } returns Unit

            viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.updateFavorite(listOf(1L, 2L))
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.isFavorite).isTrue()
            assertThat(viewModel.uiState.value.videoFavoriteFolderIds).containsExactly(1L, 2L)
        }

    @Test
    fun `updateFavorite emits toast on failure`() =
        runTest(testDispatcher) {
            val detail = fakeVideoDetail()
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail
            coEvery { favoriteRepository.updateVideoToFavoriteFolder(any(), any(), any(), any()) } throws
                RuntimeException("fav error")

            viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.uiEffect.test {
                viewModel.updateFavorite(listOf(1L))
                advanceUntilIdle()

                val effect = awaitItem()
                assertThat(effect).isInstanceOf(VideoDetailUiEffect.ShowToast::class.java)
                assertThat((effect as VideoDetailUiEffect.ShowToast).message).contains("收藏失败")
            }
        }

    @Test
    fun `toggleFavorite with default folder adds to favorite`() =
        runTest(testDispatcher) {
            val detail = fakeVideoDetail()
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail
            coEvery { Prefs.isLogin } returns true
            coEvery { favoriteRepository.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns
                listOf(
                    FavoriteFolderMetadata(
                        id = 10,
                        fid = 10,
                        mid = 1L,
                        title = "默认收藏夹",
                        cover = null,
                        videoInThisFav = false,
                        mediaCount = 5,
                    ),
                )
            coEvery { favoriteRepository.updateVideoToFavoriteFolder(any(), any(), any(), any()) } returns Unit

            viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.toggleFavorite()
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.isFavorite).isTrue()
        }

    @Test
    fun `toggleFavorite falls back to the oldest folder when the default folder was renamed`() =
        runTest(testDispatcher) {
            val detail = fakeVideoDetail()
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail
            coEvery { Prefs.isLogin } returns true
            // 默认收藏夹被用户改了名字，但它的 id 仍然是最小的
            coEvery { favoriteRepository.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns
                listOf(
                    FavoriteFolderMetadata(
                        id = 30,
                        fid = 30,
                        mid = 1L,
                        title = "番剧",
                        cover = null,
                        videoInThisFav = false,
                        mediaCount = 5,
                    ),
                    FavoriteFolderMetadata(
                        id = 12,
                        fid = 12,
                        mid = 1L,
                        title = "我的收藏",
                        cover = null,
                        videoInThisFav = false,
                        mediaCount = 5,
                    ),
                )
            coEvery { favoriteRepository.updateVideoToFavoriteFolder(any(), any(), any(), any()) } returns Unit

            viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.toggleFavorite()
            advanceUntilIdle()

            // 不再提示「未找到默认收藏夹」，而是收藏到 id 最小的那个
            coVerify {
                favoriteRepository.updateVideoToFavoriteFolder(
                    aid = any(),
                    addMediaIds = listOf(12L),
                    // 快速收藏的既有语义：同时从其余收藏夹里移除
                    delMediaIds = listOf(30L),
                    preferApiType = any(),
                )
            }
            assertThat(viewModel.uiState.value.isFavorite).isTrue()
        }

    @Test
    fun `toggleFavorite without any folder emits toast`() =
        runTest(testDispatcher) {
            val detail = fakeVideoDetail()
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail
            coEvery { Prefs.isLogin } returns true
            coEvery { favoriteRepository.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns
                emptyList()

            viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.uiEffect.test {
                viewModel.toggleFavorite()
                advanceUntilIdle()

                val effect = awaitItem()
                assertThat(effect).isInstanceOf(VideoDetailUiEffect.ShowToast::class.java)
                assertThat((effect as VideoDetailUiEffect.ShowToast).message).contains("未找到默认收藏夹")
            }
        }

    @Test
    fun `toggleFavorite unfavorites when already favorited`() =
        runTest(testDispatcher) {
            val detail =
                fakeVideoDetail().copy(
                    userActions = UserActions(favorite = true),
                )
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail
            coEvery { Prefs.isLogin } returns true
            coEvery { favoriteRepository.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns
                listOf(
                    FavoriteFolderMetadata(
                        id = 10,
                        fid = 10,
                        mid = 1L,
                        title = "默认收藏夹",
                        cover = null,
                        videoInThisFav = true,
                        mediaCount = 5,
                    ),
                )
            coEvery { favoriteRepository.updateVideoToFavoriteFolder(any(), any(), any(), any()) } returns Unit

            viewModel = createViewModel()
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.isFavorite).isTrue()

            viewModel.toggleFavorite()
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.isFavorite).isFalse()
        }

    @Test
    fun `oneClickTripleAction updates all states on success`() =
        runTest(testDispatcher) {
            val detail = fakeVideoDetail()
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail
            coEvery { oneClickTripleActionRepository.sendVideoOneClickTripleAction(any(), any(), any()) } returns
                OneClickTripleAction(like = true, coin = true, fav = true)

            viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.uiEffect.test {
                viewModel.oneClickTripleAction()
                advanceUntilIdle()

                val effect = awaitItem()
                assertThat(effect).isInstanceOf(VideoDetailUiEffect.ShowToast::class.java)
                assertThat((effect as VideoDetailUiEffect.ShowToast).message).isEqualTo("一键三连")
            }

            assertThat(viewModel.uiState.value.isLiked).isTrue()
            assertThat(viewModel.uiState.value.isCoined).isTrue()
            assertThat(viewModel.uiState.value.isFavorite).isTrue()
        }

    @Test
    fun `oneClickTripleAction emits toast on failure`() =
        runTest(testDispatcher) {
            val detail = fakeVideoDetail()
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail
            coEvery { oneClickTripleActionRepository.sendVideoOneClickTripleAction(any(), any(), any()) } throws
                RuntimeException("triple error")

            viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.uiEffect.test {
                viewModel.oneClickTripleAction()
                advanceUntilIdle()

                val effect = awaitItem()
                assertThat(effect).isInstanceOf(VideoDetailUiEffect.ShowToast::class.java)
                assertThat((effect as VideoDetailUiEffect.ShowToast).message).contains("一键三连失败")
            }
        }

    @Test
    fun `oneClickTripleAction is no-op when detail is null`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } throws RuntimeException("error")

            viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.oneClickTripleAction()
            advanceUntilIdle()

            coVerify(exactly = 0) { oneClickTripleActionRepository.sendVideoOneClickTripleAction(any(), any(), any()) }
        }

    @Test
    fun `updateVideoList single video calls repository`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns fakeVideoDetail()

            viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.updateVideoList(aid = 1L, cid = 100L, title = "测试视频 1")
            advanceUntilIdle()

            coVerify { videoInfoRepository.updateVideoList(any()) }
        }

    @Test
    fun `updateVideoList sectionIndex with ugcSeason episodes`() =
        runTest(testDispatcher) {
            val ugcSeason =
                UgcSeason(
                    id = 1,
                    title = "合集",
                    cover = "",
                    sections =
                        listOf(
                            Section(
                                id = 1,
                                title = "第一集",
                                episodes =
                                    listOf(
                                        Episode(
                                            id = 1,
                                            aid = 100L,
                                            bvid = "BV100",
                                            cid = 1000L,
                                            epid = 1,
                                            title = "P1",
                                            longTitle = "第一话",
                                            cover = "",
                                            duration = 600,
                                            dimension = Dimension(1920, 1080),
                                        ),
                                        Episode(
                                            id = 2,
                                            aid = 200L,
                                            bvid = "BV200",
                                            cid = 2000L,
                                            epid = 2,
                                            title = "P2",
                                            longTitle = "第二话",
                                            cover = "",
                                            duration = 600,
                                            dimension = Dimension(1920, 1080),
                                        ),
                                    ),
                            ),
                        ),
                )
            val detail = fakeVideoDetail().copy(ugcSeason = ugcSeason)
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail

            viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.updateVideoList(sectionIndex = 0)
            advanceUntilIdle()

            coVerify { videoInfoRepository.updateVideoList(any()) }
        }

    @Test
    fun `updateVideoList sectionIndex with null ugcSeason does nothing`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns fakeVideoDetail()

            viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.updateVideoList(sectionIndex = 0)
            advanceUntilIdle()

            coVerify(exactly = 0) { videoInfoRepository.updateVideoList(any()) }
        }

    @Test
    fun `loadVideoDetail when logged in fetches favorite folders and following`() =
        runTest(testDispatcher) {
            val detail = fakeVideoDetail()
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns detail
            coEvery { Prefs.isLogin } returns true
            coEvery { Prefs.uid } returns 123L
            coEvery { favoriteRepository.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns
                listOf(
                    FavoriteFolderMetadata(
                        id = 1,
                        fid = 1,
                        mid = 123L,
                        title = "收藏夹1",
                        cover = null,
                        videoInThisFav = true,
                        mediaCount = 10,
                    ),
                )
            coEvery { userRepository.checkIsFollowing(any()) } returns true

            viewModel = createViewModel()
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.favoriteFolders).hasSize(1)
            assertThat(viewModel.uiState.value.videoFavoriteFolderIds).contains(1L)
            assertThat(viewModel.uiState.value.isFollowing).isTrue()
        }

    @Test
    fun `resume info of another video is not picked up as this page's`() =
        runTest(testDispatcher) {
            // 从播放器里叠开这个详情页：共享状态里是正在播放的另一个视频的进度与收藏状态
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns fakeVideoDetail(aid = 1L)
            val shared = MutableStateFlow<VideoSharedState?>(null)
            every { videoInfoRepository.videoSharedState } returns shared
            viewModel = createViewModel(aid = 1L)
            advanceUntilIdle()

            shared.value =
                VideoSharedState(
                    aid = 2L,
                    favorited = true,
                    lastPlayedCid = 555L,
                    lastPlayedTime = 300,
                )
            runCurrent()

            // Then: 别的视频的分 P 与进度不能变成这一页的续播入口
            assertThat(viewModel.uiState.value.historyLastPlayedCid).isEqualTo(0L)
            assertThat(viewModel.uiState.value.historyLastPlayedTime).isEqualTo(0)
            assertThat(viewModel.uiState.value.isFavorite).isFalse()

            shared.value = VideoSharedState(aid = 1L, lastPlayedCid = 100L, lastPlayedTime = 42)
            runCurrent()

            assertThat(viewModel.uiState.value.historyLastPlayedCid).isEqualTo(100L)
            assertThat(viewModel.uiState.value.historyLastPlayedTime).isEqualTo(42)
        }

    @Test
    fun `updateFavorite pressed twice before the first request finishes sends the latest selection`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns fakeVideoDetail()
            val firstRequest = CompletableDeferred<Unit>()
            var requests = 0
            coEvery { favoriteRepository.updateVideoToFavoriteFolder(any(), any(), any(), any()) } coAnswers {
                // 收藏夹弹窗连按两下的情形：第一个请求还没回来，第二个就来了
                if (++requests == 1) firstRequest.await()
            }
            viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.updateFavorite(listOf(1L))
            runCurrent()
            viewModel.updateFavorite(listOf(1L, 2L))
            runCurrent()
            assertThat(requests).isEqualTo(1)

            firstRequest.complete(Unit)
            advanceUntilIdle()

            // Then: 第二次切换没有丢，服务端最终是最后选的那一套
            coVerify(exactly = 1) {
                favoriteRepository.updateVideoToFavoriteFolder(
                    aid = 1L,
                    addMediaIds = listOf(1L, 2L),
                    delMediaIds = any(),
                    preferApiType = any(),
                )
            }
            assertThat(viewModel.uiState.value.videoFavoriteFolderIds).containsExactly(1L, 2L)
        }

    @Test
    fun `a failed favorite update leaves the shared favorite state untouched`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns fakeVideoDetail()
            coEvery { favoriteRepository.updateVideoToFavoriteFolder(any(), any(), any(), any()) } throws
                RuntimeException("fav error")
            viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.updateFavorite(listOf(1L))
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.isFavorite).isFalse()
            // 共享状态是给播放器读的：请求失败了它不能说「已收藏」
            verify(exactly = 0) { videoInfoRepository.updateVideoActionState(any(), any(), any(), any()) }
        }

    @Test
    fun `favorite folders and following status are fetched in parallel without holding the page`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns fakeVideoDetail()
            coEvery { Prefs.isLogin } returns true
            coEvery { Prefs.uid } returns 123L
            val folderRequest = CompletableDeferred<Unit>()
            coEvery { favoriteRepository.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } coAnswers {
                folderRequest.await()
                emptyList()
            }
            var followingChecked = false
            coEvery { userRepository.checkIsFollowing(any()) } coAnswers {
                followingChecked = true
                true
            }
            viewModel = createViewModel()
            runCurrent()

            // Given: 收藏夹的请求还挂着
            // Then: 页面不再等它，关注状态也和它并发、不排在它后面
            assertThat(viewModel.uiState.value.loading).isFalse()
            assertThat(viewModel.uiState.value.detail).isNotNull()
            assertThat(followingChecked).isTrue()

            folderRequest.complete(Unit)
            advanceUntilIdle()
        }

    @Test
    fun `loadVideoDetail retry after error succeeds`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } throws RuntimeException("first error")

            viewModel = createViewModel()
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.error).isTrue()

            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns fakeVideoDetail()

            viewModel.loadVideoDetail()
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.error).isFalse()
            assertThat(viewModel.uiState.value.detail).isNotNull()
        }

    // ------------------------------------------------------------------
    // 番剧的一集：换成番剧详情页
    // ------------------------------------------------------------------

    @Test
    fun `loadVideoDetail of a bangumi episode swaps the page for the season page`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns
                fakeVideoDetail()
                    .copy(redirectToEp = true, epid = 2008927, redirectsToBangumi = true)

            viewModel = createViewModel()
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.seasonEpid).isEqualTo(2008927)
            assertThat(viewModel.uiState.value.loading).isFalse()
        }

    @Test
    fun `loadVideoDetail of a bangumi episode does not fetch what only the video page needs`() =
        runTest(testDispatcher) {
            coEvery { Prefs.isLogin } returns true
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns
                fakeVideoDetail()
                    .copy(redirectToEp = true, epid = 2008927, redirectsToBangumi = true)

            viewModel = createViewModel()
            advanceUntilIdle()

            // 页面马上要换成番剧详情页
            coVerify(exactly = 0) { favoriteRepository.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) }
            coVerify(exactly = 0) { userRepository.checkIsFollowing(any()) }
        }

    @Test
    fun `loadVideoDetail of a plain upload keeps the video detail page`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns fakeVideoDetail()

            viewModel = createViewModel()
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.seasonEpid).isNull()
            assertThat(viewModel.uiState.value.detail).isNotNull()
        }

    @Test
    fun `loadVideoDetail of a course episode keeps the video detail page`() =
        runTest(testDispatcher) {
            // 课程同样重定向到带分集 ID 的页面，但番剧详情页打不开它
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns
                fakeVideoDetail().copy(redirectToEp = true, epid = 123, redirectsToBangumi = false)

            viewModel = createViewModel()
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.seasonEpid).isNull()
            assertThat(viewModel.uiState.value.detail).isNotNull()
        }

    @Test
    fun `loadVideoDetail of a bangumi redirect without an episode id keeps the video detail page`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns
                fakeVideoDetail().copy(redirectToEp = true, redirectsToBangumi = true)

            viewModel = createViewModel()
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.seasonEpid).isNull()
        }

    @Test
    fun `loadVideoDetail of a bangumi episode that fails leaves the page on the error screen`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } throws IOException("network error")

            viewModel = createViewModel()
            advanceUntilIdle()

            // 跳走之前页面不渲染详情内容；没跳成就得回到错误页，不能一直转圈
            assertThat(viewModel.uiState.value.seasonEpid).isNull()
            assertThat(viewModel.uiState.value.error).isTrue()
        }

    @Test
    fun `loadVideoDetail retry that reveals a bangumi episode swaps the page for the season page`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } throws IOException("network error")

            viewModel = createViewModel()
            advanceUntilIdle()

            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } returns
                fakeVideoDetail().copy(redirectToEp = true, epid = 7, redirectsToBangumi = true)
            viewModel.loadVideoDetail()
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.seasonEpid).isEqualTo(7)
        }

    @Test
    fun `toggleLike is no-op when detail is null`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } throws RuntimeException("error")

            viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.toggleLike(true)
            advanceUntilIdle()

            coVerify(exactly = 0) { likeRepository.updateVideoLiked(any(), any(), any(), any()) }
        }

    @Test
    fun `sendCoin is no-op when detail is null`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } throws RuntimeException("error")

            viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.sendCoin()
            advanceUntilIdle()

            coVerify(exactly = 0) { coinRepository.sendVideoCoin(any(), any(), any(), any()) }
        }

    @Test
    fun `updateFavorite is no-op when detail is null`() =
        runTest(testDispatcher) {
            coEvery { videoDetailRepository.getVideoDetail(any(), any(), any()) } throws RuntimeException("error")

            viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.updateFavorite(listOf(1L))
            advanceUntilIdle()

            coVerify(exactly = 0) { favoriteRepository.updateVideoToFavoriteFolder(any(), any(), any(), any()) }
        }
}
