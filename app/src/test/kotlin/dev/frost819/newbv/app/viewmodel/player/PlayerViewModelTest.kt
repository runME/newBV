package dev.frost819.newbv.app.viewmodel.player

import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dev.frost819.newbv.app.data.VideoInfoRepository
import dev.frost819.newbv.app.data.VideoSharedState
import dev.frost819.newbv.app.entity.player.PlayQueue
import dev.frost819.newbv.app.entity.player.PlayQueueOrder
import dev.frost819.newbv.app.entity.player.VideoAspectRatio
import dev.frost819.newbv.app.entity.player.VideoListItem
import dev.frost819.newbv.app.network.cast.CastCommand
import dev.frost819.newbv.app.network.cast.CastCommandBus
import dev.frost819.newbv.app.network.cast.CastPlayState
import dev.frost819.newbv.app.network.cast.CastReport
import dev.frost819.newbv.app.ui.action.player.MediaProfileSettingAction
import dev.frost819.newbv.app.ui.state.player.MediaProfileState
import dev.frost819.newbv.app.ui.state.player.PlayerState
import dev.frost819.newbv.app.ui.state.player.PlayerUiEffect
import dev.frost819.newbv.app.ui.state.player.PlayerUiState
import dev.frost819.newbv.app.ui.state.player.SeekerState
import dev.frost819.newbv.app.ui.state.player.SleepTimerState
import dev.frost819.newbv.app.util.FakeAndroidMainDispatcher
import dev.frost819.newbv.app.util.PlaybackCandidate
import dev.frost819.newbv.app.util.PlayerConstants
import dev.frost819.newbv.app.util.VideoCapabilityProvider
import dev.frost819.newbv.biliapi.entity.DashAudio
import dev.frost819.newbv.biliapi.entity.DashVideo
import dev.frost819.newbv.biliapi.entity.FavoriteFolderMetadata
import dev.frost819.newbv.biliapi.entity.PlayData
import dev.frost819.newbv.biliapi.entity.user.Author
import dev.frost819.newbv.biliapi.entity.video.Dimension
import dev.frost819.newbv.biliapi.entity.video.RelatedVideo
import dev.frost819.newbv.biliapi.entity.video.VideoDetail
import dev.frost819.newbv.biliapi.entity.video.VideoPage
import dev.frost819.newbv.biliapi.entity.video.VideoViewPoint
import dev.frost819.newbv.biliapi.entity.video.season.SkipRange
import dev.frost819.newbv.biliapi.entity.video.season.SkipRanges
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorBlockServer
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorCategory
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorSegment
import dev.frost819.newbv.biliapi.http.entity.video.OneClickTripleAction
import dev.frost819.newbv.biliapi.repositories.AuthRepository
import dev.frost819.newbv.biliapi.repositories.CoinRepository
import dev.frost819.newbv.biliapi.repositories.FavoriteRepository
import dev.frost819.newbv.biliapi.repositories.LikeRepository
import dev.frost819.newbv.biliapi.repositories.OneClickTripleActionRepository
import dev.frost819.newbv.biliapi.repositories.VideoPlayRepository
import dev.frost819.newbv.biliapi.util.toBv
import dev.frost819.newbv.data.datastore.ActionAfterPlay
import dev.frost819.newbv.data.datastore.Audio
import dev.frost819.newbv.data.datastore.PlaySpeed
import dev.frost819.newbv.data.datastore.Prefs
import dev.frost819.newbv.data.datastore.Resolution
import dev.frost819.newbv.data.datastore.SleepTimerOption
import dev.frost819.newbv.data.datastore.SponsorBlockMode
import dev.frost819.newbv.data.datastore.VideoCodec
import dev.frost819.newbv.data.datastore.VideoEnhanceMode
import dev.frost819.newbv.player.AbstractVideoPlayer
import dev.frost819.newbv.player.CdnSelector
import dev.frost819.newbv.player.VideoEnhanceState
import dev.frost819.newbv.player.VideoPlayerListener
import dev.frost819.newbv.player.impl.exo.ExoPlayerFactory
import dev.frost819.newbv.player.impl.exo.MediaRequestHeaders
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
import java.io.IOException
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import dev.frost819.newbv.biliapi.entity.ApiType as BiliApiType
import dev.frost819.newbv.data.datastore.ApiType as DataApiType

/**
 * [PlayerViewModel] 的单元测试。
 *
 * 验证播放器状态管理、播放控制、切集逻辑、播放结束动作、
 * 监听器回调等核心功能。
 *
 * 使用 MockK mock 所有 Repository 和播放器实例，
 * Prefs 通过 mockkObject 模拟。videoPlayer 和 videoPlayerListener
 * 通过反射设置/获取（因为它们有 private setter / 是 private 字段）。
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PlayerViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    private lateinit var videoPlayRepository: VideoPlayRepository
    private lateinit var videoInfoRepository: VideoInfoRepository
    private lateinit var authRepository: AuthRepository
    private lateinit var exoPlayerFactory: ExoPlayerFactory
    private lateinit var videoCapabilityProvider: VideoCapabilityProvider
    private lateinit var likeRepository: LikeRepository
    private lateinit var coinRepository: CoinRepository
    private lateinit var favoriteRepository: FavoriteRepository
    private lateinit var oneClickTripleActionRepository: OneClickTripleActionRepository
    private lateinit var cdnSelector: CdnSelector
    private lateinit var castBus: CastCommandBus
    private lateinit var viewModel: PlayerViewModel
    private lateinit var mockPlayer: AbstractVideoPlayer

    /** 当前生效的「播放全部」队列；多数用例里是 null。 */
    private val playQueue = MutableStateFlow<PlayQueue?>(null)

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)

        videoPlayRepository = mockk(relaxed = true)
        videoInfoRepository = mockk(relaxed = true)
        authRepository = mockk(relaxed = true)
        exoPlayerFactory = mockk()
        videoCapabilityProvider = mockk()
        every { videoCapabilityProvider.isDecodable(any()) } returns true
        likeRepository = mockk(relaxed = true)
        coinRepository = mockk(relaxed = true)
        favoriteRepository = mockk(relaxed = true)
        oneClickTripleActionRepository = mockk(relaxed = true)
        cdnSelector = mockk(relaxed = true)

        mockkObject(Prefs)
        every { Prefs.apiType } returns DataApiType.Web
        every { Prefs.defaultQuality } returns Resolution.R1080P
        every { Prefs.defaultVideoCodec } returns VideoCodec.AVC
        every { Prefs.defaultAudio } returns Audio.A192K
        every { Prefs.incognitoMode } returns true
        every { Prefs.actionAfterPlay } returns ActionAfterPlay.Pause
        every { Prefs.defaultPlaySpeed } returns PlaySpeed.X1
        every { Prefs.enableSoftwareVideoDecoder } returns false
        every { Prefs.autoSelectCdn } returns false
        every { Prefs.videoEnhanceMode } returns VideoEnhanceMode.Off
        every { Prefs.hdrQualityEnabled } returns true
        every { Prefs.skipIntro } returns true
        every { Prefs.skipOutro } returns true
        // 空降助手默认关闭：不在用例里打开就不会去问社区节点
        every { Prefs.sponsorBlockMode } returns SponsorBlockMode.Off
        every { Prefs.sponsorBlockCategoryMask } returns SponsorCategory.DEFAULT_MASK
        every { Prefs.sponsorBlockServer } returns SponsorBlockServer.Primary
        every { Prefs.sleepTimerMinutes } returns 0
        every { Prefs.sleepTimerMinutes = any() } answers {}
        every { Prefs.defaultPlaySpeed = any() } answers {}

        mockPlayer = mockk(relaxed = true)

        every { videoInfoRepository.videoList } returns MutableStateFlow(emptyList())
        every { videoInfoRepository.relatedVideos } returns MutableStateFlow(emptyList())
        every { videoInfoRepository.videoDetail } returns MutableStateFlow(null)
        every { videoInfoRepository.videoSharedState } returns MutableStateFlow(null)
        // 默认不在「播放全部」里；用例按需放进一个队列
        playQueue.value = null
        every { videoInfoRepository.playQueue } returns playQueue
        coEvery { videoInfoRepository.extendPlayQueue(any()) } returns false

        castBus = CastCommandBus()
        viewModel =
            PlayerViewModel(
                videoPlayRepository = videoPlayRepository,
                videoInfoRepository = videoInfoRepository,
                authRepository = authRepository,
                exoPlayerFactory = exoPlayerFactory,
                videoCapabilityProvider = videoCapabilityProvider,
                likeRepository = likeRepository,
                coinRepository = coinRepository,
                favoriteRepository = favoriteRepository,
                oneClickTripleActionRepository = oneClickTripleActionRepository,
                cdnSelector = cdnSelector,
                castCommandBus = castBus,
            )
        // 取流与地址解析默认跑在真实 IO 线程上，测试调度器管不到；换成测试调度器后加载的每一步都由用例推进
        viewModel.ioDispatcher = testDispatcher
    }

    @AfterEach
    fun tearDown() {
        runCatching { viewModel.viewModelScope.cancel() }
        unmockkObject(Prefs)
        Dispatchers.resetMain()
    }

    /**
     * 跑一个会启动周期任务的用例，结束时取消 viewModelScope。
     *
     * [PlayerViewModel.init] 会启动「同时观看」的轮询（`while (isActive) { …; delay(N) }`）。
     * 清理写在用例体末尾时，用例中途抛异常就轮不到它，轮询会一直活到 `runTest` 收尾：
     * 那时虚拟时间被一路推进，测试进程自旋到内存耗尽（AGENTS.md §11.5.4、§11.5.12）。
     */
    private fun runPlayerTest(block: suspend TestScope.() -> Unit) =
        runTest(testDispatcher) {
            try {
                block()
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    // ── Helpers ──────────────────────────────────────────────

    /**
     * Set the videoPlayer field via reflection.
     *
     * videoPlayer is `var by mutableStateOf(null) private set`,
     * so we access the Compose delegate field and set its value directly.
     */
    private fun setVideoPlayer(player: AbstractVideoPlayer?) {
        val field = PlayerViewModel::class.java.getDeclaredField("videoPlayer${'$'}delegate")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val delegate = field.get(viewModel) as MutableState<AbstractVideoPlayer?>
        delegate.value = player
    }

    /**
     * 让 ViewModel 进入「用户要播放」的意图。
     *
     * 正式代码里加载视频（loadVideoWithResources）就会落下这个意图；
     * 直接调 executePlayback 的用例在这里补上。
     */
    private fun wantPlayback() {
        viewModel.resumePlayback()
    }

    /**
     * Get the private videoPlayerListener field via reflection.
     *
     * The listener is a `private val` anonymous object implementing [VideoPlayerListener].
     */
    private fun getVideoPlayerListener(): VideoPlayerListener {
        val field = PlayerViewModel::class.java.getDeclaredField("videoPlayerListener")
        field.isAccessible = true
        return field.get(viewModel) as VideoPlayerListener
    }

    /**
     * Update _uiState directly via reflection, for test setup.
     */
    private fun updateUiState(transform: (PlayerUiState) -> PlayerUiState) {
        val field = PlayerViewModel::class.java.getDeclaredField("_uiState")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val state = field.get(viewModel) as MutableStateFlow<PlayerUiState>
        state.value = transform(state.value)
    }

    @Test
    fun `sendVideoCoin pressed twice before the first request finishes sends one request`() =
        runTest(testDispatcher) {
            updateUiState { it.copy(aid = 100L) }
            val slowResponse = CompletableDeferred<Unit>()
            coEvery {
                coinRepository.sendVideoCoin(aid = 100L, preferApiType = any())
            } coAnswers {
                slowResponse.await()
            }

            // 遥控器连按两下投币，第一下的请求还没回来：不能再扣一枚硬币
            viewModel.sendVideoCoin()
            testScheduler.runCurrent()
            viewModel.sendVideoCoin()
            testScheduler.runCurrent()

            coVerify(exactly = 1) {
                coinRepository.sendVideoCoin(aid = 100L, preferApiType = any())
            }

            slowResponse.complete(Unit)
            testScheduler.runCurrent()
        }

    @Test
    fun `toggleVideoLike pressed twice before the first request finishes sends one request`() =
        runTest(testDispatcher) {
            updateUiState { it.copy(aid = 100L) }
            val slowResponse = CompletableDeferred<Unit>()
            coEvery {
                likeRepository.updateVideoLiked(aid = 100L, like = any(), preferApiType = any())
            } coAnswers {
                slowResponse.await()
            }

            // 连按两下：第二下读到的是旧状态，会把「已点赞」再发一遍
            viewModel.toggleVideoLike()
            testScheduler.runCurrent()
            viewModel.toggleVideoLike()
            testScheduler.runCurrent()

            coVerify(exactly = 1) {
                likeRepository.updateVideoLiked(aid = 100L, like = eq(true), preferApiType = any())
            }

            slowResponse.complete(Unit)
            testScheduler.runCurrent()
        }

    @Test
    fun `toggleVideoFavorite pressed twice before the first request finishes sends one request`() =
        runTest(testDispatcher) {
            updateUiState { it.copy(aid = 100L) }
            val slowResponse = CompletableDeferred<List<FavoriteFolderMetadata>>()
            coEvery {
                favoriteRepository.getAllFavoriteFolderMetadataList(mid = any(), rid = 100L, preferApiType = any())
            } coAnswers {
                slowResponse.await()
            }

            viewModel.toggleVideoFavorite()
            testScheduler.runCurrent()
            viewModel.toggleVideoFavorite()
            testScheduler.runCurrent()

            coVerify(exactly = 1) {
                favoriteRepository.getAllFavoriteFolderMetadataList(mid = any(), rid = 100L, preferApiType = any())
            }

            slowResponse.complete(emptyList())
            testScheduler.runCurrent()
        }

    @Test
    fun `oneClickTripleAction pressed twice before the first request finishes sends one request`() =
        runTest(testDispatcher) {
            updateUiState { it.copy(aid = 100L) }
            val slowResponse = CompletableDeferred<OneClickTripleAction?>()
            coEvery {
                oneClickTripleActionRepository.sendVideoOneClickTripleAction(
                    aid = 100L,
                    preferApiType = any(),
                    bvid = any(),
                )
            } coAnswers {
                slowResponse.await()
            }

            // 长按被按键重复触发：多发一次就多投一枚硬币
            viewModel.oneClickTripleAction()
            testScheduler.runCurrent()
            viewModel.oneClickTripleAction()
            testScheduler.runCurrent()

            coVerify(exactly = 1) {
                oneClickTripleActionRepository.sendVideoOneClickTripleAction(
                    aid = 100L,
                    preferApiType = any(),
                    bvid = any(),
                )
            }

            slowResponse.complete(null)
            testScheduler.runCurrent()
        }

    @Test
    fun `oneClickTripleAction does not send the bvid of another video's detail`() =
        runTest(testDispatcher) {
            updateUiState { it.copy(aid = 100L) }
            // 共享的详情还停在上一个视频上（当前视频的详情没加载出来）
            every { videoInfoRepository.videoDetail } returns
                MutableStateFlow(
                    mockk<VideoDetail> {
                        every { aid } returns 999L
                        every { bvid } returns "BV1xx411c7DD"
                    },
                )

            viewModel.oneClickTripleAction()
            testScheduler.runCurrent()

            // aid 与 bvid 必须出自同一个稿件：对不上时只带 aid
            coVerify(exactly = 1) {
                oneClickTripleActionRepository.sendVideoOneClickTripleAction(
                    aid = 100L,
                    preferApiType = any(),
                    bvid = null,
                )
            }
        }

    // ── init tests ───────────────────────────────────────────

    @Test
    fun `init sets uiState with correct values`() {
        // init's state update is synchronous; no runTest needed to avoid
        // the infinite clock updater coroutine hanging runTest's scheduler drain
        viewModel.init(
            aid = 100L,
            cid = 200L,
            epid = 300,
            title = "Test Video",
            lastPlayed = 60,
            fromSeason = false,
            subType = 0,
            seasonId = 0,
            authorMid = 999L,
            authorName = "TestUP",
        )

        val state = viewModel.uiState.value
        assertThat(state.aid).isEqualTo(100L)
        assertThat(state.cid).isEqualTo(200L)
        assertThat(state.epid).isEqualTo(300)
        assertThat(state.title).isEqualTo("Test Video")
        assertThat(state.lastPlayed).isEqualTo(60)
        assertThat(state.fromSeason).isFalse()
        assertThat(state.authorMid).isEqualTo(999L)
        assertThat(state.authorName).isEqualTo("TestUP")
    }

    @Test
    fun `init with zero epid sets epid to null`() {
        viewModel.init(
            aid = 1L,
            cid = 2L,
            epid = 0,
            title = "Test",
            lastPlayed = 0,
            fromSeason = false,
            subType = 0,
            seasonId = 0,
            authorName = "UP",
        )

        assertThat(viewModel.uiState.value.epid).isNull()
    }

    @Test
    fun `init with null epid keeps epid null`() {
        viewModel.init(
            aid = 1L,
            cid = 2L,
            epid = null,
            title = "Test",
            lastPlayed = 0,
            fromSeason = false,
            subType = 0,
            seasonId = 0,
            authorName = "UP",
        )

        assertThat(viewModel.uiState.value.epid).isNull()
    }

    // ── togglePlayPause tests ────────────────────────────────

    @Test
    fun `togglePlayPause pauses when playing`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.isPlaying } returns true
            getVideoPlayerListener().onPlay()

            viewModel.togglePlayPause()

            verify { mockPlayer.pause() }
            assertThat(viewModel.uiState.value.playerState).isEqualTo(PlayerState.Paused)
        }

    @Test
    fun `togglePlayPause pauses while rebuffering`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            getVideoPlayerListener().onPlay()
            // 重新缓冲时 isPlaying 恒为 false，但用户并没有暂停
            every { mockPlayer.isPlaying } returns false
            getVideoPlayerListener().onBuffering()

            viewModel.togglePlayPause()

            // 以前按 isPlaying 判断，这里会走成分支 start()，缓冲期间暂停键无效
            verify { mockPlayer.pause() }
            verify(exactly = 0) { mockPlayer.start() }
            assertThat(viewModel.uiState.value.playerState).isEqualTo(PlayerState.Paused)
        }

    @Test
    fun `pausePlayback pauses while rebuffering`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            getVideoPlayerListener().onPlay()
            every { mockPlayer.isPlaying } returns false
            getVideoPlayerListener().onBuffering()

            viewModel.pausePlayback()

            // 打开评论面板、切到后台都走这里；以前缓冲期间不调 pause()，缓冲一结束就在后台出声
            verify { mockPlayer.pause() }
            assertThat(viewModel.uiState.value.playerState).isEqualTo(PlayerState.Paused)
        }

    @Test
    fun `rebuffering keeps the Playing state`() =
        runTest(testDispatcher) {
            val listener = getVideoPlayerListener()
            listener.onPlay()

            // ExoPlayer 重新缓冲时先回调 STATE_BUFFERING，再回调 isPlaying=false
            listener.onBuffering()
            listener.onPause()

            assertThat(viewModel.uiState.value.playerState).isEqualTo(PlayerState.Playing)
            assertThat(viewModel.uiState.value.isBuffering).isTrue()
        }

    // 不放进 runTest：onReady 会启动进度轮询（无限循环任务），虚拟时间会被无限推进直到 OOM（AGENTS.md §11.5.4）；
    // 这里断言的都是同步状态变更，用不到虚拟时间
    @Test
    fun `onReady stops the spinner when the user paused during buffering`() {
        setVideoPlayer(mockPlayer)
        every { Prefs.showPlayerDebugInfo } returns false
        val listener = getVideoPlayerListener()
        listener.onPlay()
        listener.onBuffering()
        viewModel.pausePlayback()

        // 用户暂停后数据就绪：播放器不会起播、也没有 onPlay 来收起转圈
        listener.onReady()

        assertThat(viewModel.uiState.value.playerState).isEqualTo(PlayerState.Paused)
        assertThat(viewModel.uiState.value.isBuffering).isFalse()
    }

    @Test
    fun `togglePlayPause starts when paused`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.isPlaying } returns false

            viewModel.togglePlayPause()

            verify { mockPlayer.start() }
        }

    @Test
    fun `togglePlayPause does nothing when player is null`() =
        runTest(testDispatcher) {
            viewModel.togglePlayPause()
        }

    // ── seekToTime test ──────────────────────────────────────

    @Test
    fun `seekToTime updates seekerState`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)

            viewModel.seekToTime(5000L)

            verify { mockPlayer.seekTo(5000L) }
            assertThat(viewModel.seekerState.value.currentTime).isEqualTo(5000L)
        }

    // ── backToStart test ─────────────────────────────────────

    @Test
    fun `backToStart seeks to 0 and clears showBackToStart`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            updateUiState { it.copy(showBackToStart = true) }

            viewModel.backToStart()

            verify { mockPlayer.seekTo(0) }
            assertThat(viewModel.uiState.value.showBackToStart).isFalse()
        }

    // ── playNewVideo tests ──────────────────────────────────

    @Test
    fun `playNewVideo clears playData and resets UI state`() =
        runTest(testDispatcher) {
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } coAnswers {
                delay(Long.MAX_VALUE)
                error("unreachable")
            }

            viewModel.playNewVideo(VideoListItem(aid = 10, cid = 20, title = "New Video"))

            val state = viewModel.uiState.value
            assertThat(state.aid).isEqualTo(10L)
            assertThat(state.cid).isEqualTo(20L)
            assertThat(state.title).isEqualTo("New Video")
            assertThat(state.isBuffering).isTrue()
            assertThat(state.availableQuality).isEmpty()
            assertThat(state.videoShot).isNull()
            assertThat(state.lastPlayed).isEqualTo(0)
        }

    @Test
    fun `playNewVideo emits videoSwitchEvent`() =
        runTest(testDispatcher) {
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } coAnswers {
                delay(Long.MAX_VALUE)
                error("unreachable")
            }

            viewModel.videoSwitchEvent.test {
                viewModel.playNewVideo(VideoListItem(aid = 10, cid = 20, title = "New Video"))
                advanceUntilIdle()

                val event = awaitItem()
                assertThat(event.aid).isEqualTo(10L)
                assertThat(event.cid).isEqualTo(20L)
            }
        }

    @Test
    fun `playNewVideo pauses old player`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } coAnswers {
                delay(Long.MAX_VALUE)
                error("unreachable")
            }

            viewModel.playNewVideo(VideoListItem(aid = 10, cid = 20, title = "New"))

            verify { mockPlayer.pause() }
        }

    @Test
    fun `playNewVideo applies author from list item immediately`() =
        runTest(testDispatcher) {
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } coAnswers {
                delay(Long.MAX_VALUE)
                error("unreachable")
            }

            viewModel.playNewVideo(
                VideoListItem(
                    aid = 10,
                    cid = 20,
                    title = "New",
                    authorMid = 555L,
                    authorName = "卡片UP",
                ),
            )

            val state = viewModel.uiState.value
            assertThat(state.authorMid).isEqualTo(555L)
            assertThat(state.authorName).isEqualTo("卡片UP")
        }

    @Test
    fun `playNewVideo overrides author with loaded detail`() =
        runTest(testDispatcher) {
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } coAnswers {
                delay(Long.MAX_VALUE)
                error("unreachable")
            }
            val detail = fakeVideoDetail(cid = 20L)
            every { detail.aid } returns 10L
            every { detail.author } returns Author(mid = 777L, name = "详情UP", face = "")
            every { videoInfoRepository.videoDetail } returns MutableStateFlow(detail)

            viewModel.playNewVideo(
                VideoListItem(
                    aid = 10,
                    cid = 20,
                    title = "New",
                    authorMid = 555L,
                    authorName = "卡片UP",
                ),
            )
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertThat(state.authorMid).isEqualTo(777L)
            assertThat(state.authorName).isEqualTo("详情UP")
        }

    @Test
    fun `playNewVideo clears stale author when list item has none`() =
        runPlayerTest {
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } coAnswers {
                delay(Long.MAX_VALUE)
                error("unreachable")
            }
            initSession(aid = 1, cid = 2)

            viewModel.playNewVideo(VideoListItem(aid = 10, cid = 20, title = "New"))

            // 详情返回前不能沿用上一个视频的 UP 主，否则“UP 主页”会跳错人
            val state = viewModel.uiState.value
            assertThat(state.authorMid).isEqualTo(0L)
            assertThat(state.authorName).isEmpty()
            viewModel.viewModelScope.cancel()
        }

    // ── online watching polling tests ────────────────────────

    /**
     * 初始化 ViewModel 并进入播放会话（会启动时钟与在线人数观察者任务）。
     */
    private fun initSession(
        aid: Long,
        cid: Long,
    ) {
        viewModel.init(
            aid = aid,
            cid = cid,
            epid = null,
            title = "Video",
            lastPlayed = 0,
            fromSeason = false,
            subType = 0,
            seasonId = 0,
            authorMid = 1L,
            authorName = "UP",
        )
    }

    @Test
    fun `init fetches online watching immediately when cid ready`() =
        runPlayerTest {
            coEvery { videoInfoRepository.getOnlineWatchingText(any(), any(), any()) } returns "9.4万+"

            initSession(aid = 10, cid = 20)
            runCurrent()

            assertThat(viewModel.uiState.value.onlineWatching).isEqualTo("9.4万+")
            viewModel.viewModelScope.cancel()
        }

    @Test
    fun `online watching refreshes periodically every 60s`() =
        runPlayerTest {
            var calls = 0
            coEvery { videoInfoRepository.getOnlineWatchingText(any(), any(), any()) } coAnswers {
                calls++
                "count$calls"
            }

            initSession(aid = 10, cid = 20)
            runCurrent()
            assertThat(viewModel.uiState.value.onlineWatching).isEqualTo("count1")

            advanceTimeBy(60_000L)
            runCurrent()
            assertThat(viewModel.uiState.value.onlineWatching).isEqualTo("count2")

            advanceTimeBy(60_000L)
            runCurrent()
            assertThat(viewModel.uiState.value.onlineWatching).isEqualTo("count3")
            viewModel.viewModelScope.cancel()
        }

    @Test
    fun `online watching keeps previous text on refresh failure`() =
        runPlayerTest {
            var calls = 0
            coEvery { videoInfoRepository.getOnlineWatchingText(any(), any(), any()) } coAnswers {
                calls++
                if (calls == 1) "9.4万+" else throw RuntimeException("network error")
            }

            initSession(aid = 10, cid = 20)
            runCurrent()
            assertThat(viewModel.uiState.value.onlineWatching).isEqualTo("9.4万+")

            advanceTimeBy(60_000L)
            runCurrent()
            assertThat(viewModel.uiState.value.onlineWatching).isEqualTo("9.4万+")
            viewModel.viewModelScope.cancel()
        }

    @Test
    fun `playNewVideo clears online watching then refetches for new cid instantly`() =
        runPlayerTest {
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } coAnswers {
                delay(Long.MAX_VALUE)
                error("unreachable")
            }
            var calls = 0
            coEvery { videoInfoRepository.getOnlineWatchingText(any(), any(), any()) } coAnswers {
                calls++
                "count$calls"
            }

            initSession(aid = 10, cid = 20)
            runCurrent()
            assertThat(viewModel.uiState.value.onlineWatching).isEqualTo("count1")

            // 切集时同步清空旧文案；cid 变化触发观察者立即拉取，无需等待刷新周期
            viewModel.playNewVideo(VideoListItem(aid = 11, cid = 21, title = "Second"))
            assertThat(viewModel.uiState.value.onlineWatching).isEmpty()

            runCurrent()
            assertThat(viewModel.uiState.value.onlineWatching).isEqualTo("count2")

            // 验证第二次请求使用的是新视频的 aid/cid
            coVerify {
                videoInfoRepository.getOnlineWatchingText(aid = 11L, cid = 21L, preferApiType = any())
            }
            viewModel.viewModelScope.cancel()
        }

    @Test
    fun `online watching skips fetch while cid not ready and fetches once it becomes valid`() =
        runPlayerTest {
            var calls = 0
            coEvery { videoInfoRepository.getOnlineWatchingText(any(), any(), any()) } coAnswers {
                calls++
                "text$calls"
            }

            initSession(aid = 10, cid = 0)
            runCurrent()
            advanceTimeBy(6_000L)
            runCurrent()
            assertThat(calls).isEqualTo(0)

            // 详情返回、cid 就绪 → 立即拉取（无固定等待）
            updateUiState { it.copy(cid = 20L) }
            runCurrent()

            assertThat(calls).isEqualTo(1)
            assertThat(viewModel.uiState.value.onlineWatching).isEqualTo("text1")
            viewModel.viewModelScope.cancel()
        }

    @Test
    fun `online watching does not refetch when unrelated state changes`() =
        runPlayerTest {
            var calls = 0
            coEvery { videoInfoRepository.getOnlineWatchingText(any(), any(), any()) } coAnswers {
                calls++
                ""
            }

            initSession(aid = 10, cid = 20)
            runCurrent()
            assertThat(calls).isEqualTo(1)

            // 标题等无关字段变化不影响 cid 去重，不应重新拉取
            updateUiState { it.copy(title = "Changed") }
            runCurrent()
            assertThat(calls).isEqualTo(1)
            viewModel.viewModelScope.cancel()
        }

    // ── updatePlaySpeed tests ────────────────────────────────

    @Test
    fun `updatePlaySpeed updates state and player`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)

            viewModel.updatePlaySpeed(1.5f)

            assertThat(viewModel.uiState.value.playSpeed).isEqualTo(1.5f)
            verify { mockPlayer.speed = 1.5f }
        }

    @Test
    fun `updatePlaySpeed with forceUpdate applies even when unchanged`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)

            viewModel.updatePlaySpeed(1f, forceUpdate = true)

            assertThat(viewModel.uiState.value.playSpeed).isEqualTo(1f)
            verify { mockPlayer.speed = 1f }
        }

    @Test
    fun `updatePlaySpeed does nothing when speed unchanged and not forced`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)

            viewModel.updatePlaySpeed(1f)

            assertThat(viewModel.uiState.value.playSpeed).isEqualTo(1f)
            verify(exactly = 0) { mockPlayer.speed = any() }
        }

    // ── toggleLoop test ──────────────────────────────────────

    @Test
    fun `toggleLoop toggles isLooping`() =
        runTest(testDispatcher) {
            assertThat(viewModel.uiState.value.isLooping).isFalse()

            viewModel.toggleLoop()
            assertThat(viewModel.uiState.value.isLooping).isTrue()

            viewModel.toggleLoop()
            assertThat(viewModel.uiState.value.isLooping).isFalse()
        }

    // ── updateVideoAspectRatio test ──────────────────────────

    @Test
    fun `updateVideoAspectRatio updates state`() =
        runTest(testDispatcher) {
            viewModel.updateVideoAspectRatio(VideoAspectRatio.FourToThree)

            assertThat(viewModel.uiState.value.aspectRatio).isEqualTo(VideoAspectRatio.FourToThree)
        }

    // ── Listener callback tests ──────────────────────────────

    @Test
    fun `onError sets PlayerState Error with user facing message`() =
        runTest(testDispatcher) {
            val listener = getVideoPlayerListener()
            updateUiState { it.copy(isBuffering = true) }

            listener.onError(RuntimeException("test error"))

            val state = viewModel.uiState.value
            assertThat(state.playerState).isInstanceOf(PlayerState.Error::class.java)
            // 面向用户的提示不再透传原始英文异常信息
            assertThat((state.playerState as PlayerState.Error).message).isEqualTo("播放失败，请稍后重试")
            assertThat(state.isBuffering).isFalse()
        }

    @Test
    fun `onError for audio sink failure asks user to switch track`() =
        runTest(testDispatcher) {
            val listener = getVideoPlayerListener()
            val audioError =
                RuntimeException(
                    "Unexpected runtime error",
                    IllegalArgumentException("Buffer too small").apply {
                        stackTrace =
                            arrayOf(
                                StackTraceElement(
                                    "androidx.media3.exoplayer.audio.DefaultAudioSink",
                                    "handleBuffer",
                                    "DefaultAudioSink.java",
                                    954,
                                ),
                            )
                    },
                )

            listener.onError(audioError)

            val state = viewModel.uiState.value
            assertThat((state.playerState as PlayerState.Error).message)
                .isEqualTo("音频解码失败，请尝试切换音轨")
        }

    @Test
    fun `onPause after error keeps error state`() =
        runTest(testDispatcher) {
            // Given: 出错后 ExoPlayer 会立刻回调 isPlaying=false
            val listener = getVideoPlayerListener()
            listener.onError(RuntimeException("boom"))

            // When
            listener.onPause()

            // Then: 错误提示不能被暂停态覆盖
            assertThat(viewModel.uiState.value.playerState).isInstanceOf(PlayerState.Error::class.java)
        }

    @Test
    fun `onPlay sets PlayerState Playing and clears isBuffering`() =
        runTest(testDispatcher) {
            val listener = getVideoPlayerListener()
            updateUiState { it.copy(isBuffering = true) }

            listener.onPlay()

            val state = viewModel.uiState.value
            assertThat(state.playerState).isEqualTo(PlayerState.Playing)
            assertThat(state.isBuffering).isFalse()
        }

    @Test
    fun `onPlay with lastPlayed greater than zero seeks and clears lastPlayed`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            val listener = getVideoPlayerListener()
            updateUiState { it.copy(lastPlayed = 30, isBuffering = true) }

            listener.onPlay()

            verify { mockPlayer.seekTo(30_000L) }
            assertThat(viewModel.uiState.value.lastPlayed).isEqualTo(0)
            assertThat(viewModel.uiState.value.showBackToStart).isTrue()
        }

    @Test
    fun `resume position is seeked before playback starts`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            updateUiState { it.copy(lastPlayed = 30) }
            wantPlayback()

            viewModel.executePlayback(
                PlayerViewModel.MediaUrls(
                    "https://cdn.example/v.m4s",
                    "https://cdn.example/a.m4s",
                    videoEnhance = null,
                ),
            )

            // prepare 之后、start 之前 seek：播放器直接从续播点开始缓冲，不会先播一下片头
            verifyOrder {
                mockPlayer.playUrl("https://cdn.example/v.m4s", "https://cdn.example/a.m4s")
                mockPlayer.prepare()
                mockPlayer.seekTo(30_000L)
                mockPlayer.start()
            }
            assertThat(viewModel.uiState.value.lastPlayed).isEqualTo(0)
            assertThat(viewModel.uiState.value.showBackToStart).isTrue()

            // 第一帧渲染完的 onPlay 不再重复 seek
            getVideoPlayerListener().onPlay()
            verify(exactly = 1) { mockPlayer.seekTo(any()) }
        }

    @Test
    fun `playback starts from the beginning when there is no resume position`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            wantPlayback()

            viewModel.executePlayback(PlayerViewModel.MediaUrls("https://cdn.example/v.m4s", null, videoEnhance = null))

            verify(exactly = 0) { mockPlayer.seekTo(any()) }
            verify { mockPlayer.start() }
        }

    @Test
    fun `playback stays paused when the user paused while the video was loading`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            // 加载期间离开了播放页或切到后台
            viewModel.pausePlayback()

            viewModel.executePlayback(PlayerViewModel.MediaUrls("https://cdn.example/v.m4s", null, videoEnhance = null))

            // 人已经不在播放页，不能等地址解析完就在后台出声
            verify(exactly = 0) { mockPlayer.start() }
            verify(atLeast = 1) { mockPlayer.pause() }
            assertThat(viewModel.uiState.value.playerState).isEqualTo(PlayerState.Paused)
        }

    @Test
    fun `onPause sets PlayerState Paused`() =
        runTest(testDispatcher) {
            val listener = getVideoPlayerListener()

            listener.onPause()

            assertThat(viewModel.uiState.value.playerState).isEqualTo(PlayerState.Paused)
        }

    @Test
    fun `onBuffering sets isBuffering true`() =
        runTest(testDispatcher) {
            val listener = getVideoPlayerListener()

            listener.onBuffering()

            assertThat(viewModel.uiState.value.isBuffering).isTrue()
        }

    @Test
    fun `onEnd sets PlayerState Ended and emits PlayEnded effect`() =
        runTest(testDispatcher) {
            val listener = getVideoPlayerListener()

            viewModel.uiEffect.test {
                listener.onEnd()
                advanceUntilIdle()

                val effect = awaitItem()
                assertThat(effect).isEqualTo(PlayerUiEffect.PlayEnded)
            }

            assertThat(viewModel.uiState.value.playerState).isEqualTo(PlayerState.Ended)
        }

    // ── onPlaybackEnded tests ────────────────────────────────

    @Test
    fun `onPlaybackEnded with looping calls backToStart`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            updateUiState { it.copy(isLooping = true) }

            viewModel.onPlaybackEnded()

            verify { mockPlayer.seekTo(0) }
            assertThat(viewModel.uiState.value.showBackToStart).isFalse()
        }

    @Test
    fun `onPlaybackEnded without looping calls checkAndPlayNext`() =
        runTest(testDispatcher) {
            every { Prefs.actionAfterPlay } returns ActionAfterPlay.Pause
            updateUiState { it.copy(isLooping = false) }

            viewModel.onPlaybackEnded()
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.showSkipToNextEp).isFalse()
        }

    // ── checkAndPlayNext tests ────────────────────────────────

    @Test
    fun `checkAndPlayNext with Pause action does nothing`() =
        runTest(testDispatcher) {
            every { Prefs.actionAfterPlay } returns ActionAfterPlay.Pause

            viewModel.checkAndPlayNext()
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.showSkipToNextEp).isFalse()
        }

    @Test
    fun `checkAndPlayNext with Exit action emits FinishActivity`() =
        runTest(testDispatcher) {
            every { Prefs.actionAfterPlay } returns ActionAfterPlay.Exit

            viewModel.uiEffect.test {
                viewModel.checkAndPlayNext()
                advanceUntilIdle()

                val effect = awaitItem()
                assertThat(effect).isEqualTo(PlayerUiEffect.FinishActivity)
            }
        }

    @Test
    fun `checkAndPlayNext with PlayNext and no next target emits FinishActivity`() =
        runTest(testDispatcher) {
            every { Prefs.actionAfterPlay } returns ActionAfterPlay.PlayNext

            viewModel.uiEffect.test {
                viewModel.checkAndPlayNext()
                advanceUntilIdle()

                val effect = awaitItem()
                assertThat(effect).isEqualTo(PlayerUiEffect.FinishActivity)
            }
        }

    @Test
    fun `checkAndPlayNext with PlayRelated shows countdown`() =
        runTest(testDispatcher) {
            every { Prefs.actionAfterPlay } returns ActionAfterPlay.PlayRelated
            every { videoInfoRepository.relatedVideos } returns
                MutableStateFlow(
                    listOf(
                        RelatedVideo(
                            aid = 999L,
                            cid = 888L,
                            cover = "",
                            title = "Related Video",
                            duration = 0,
                            author = null,
                            jumpToSeason = false,
                            epid = null,
                            view = 0,
                            danmaku = 0,
                        ),
                    ),
                )

            viewModel.checkAndPlayNext()
            runCurrent()

            assertThat(viewModel.uiState.value.showSkipToNextEp).isTrue()
        }

    @Test
    fun `checkAndPlayNext with PlayRelated and no related videos falls through to PlayNext`() =
        runTest(testDispatcher) {
            every { Prefs.actionAfterPlay } returns ActionAfterPlay.PlayRelated
            every { videoInfoRepository.relatedVideos } returns MutableStateFlow(emptyList())

            viewModel.uiEffect.test {
                viewModel.checkAndPlayNext()
                advanceUntilIdle()

                val effect = awaitItem()
                assertThat(effect).isEqualTo(PlayerUiEffect.FinishActivity)
            }
        }

    // ── cancelPlayNext test ───────────────────────────────────

    @Test
    fun `cancelPlayNext clears showSkipToNextEp`() =
        runTest(testDispatcher) {
            updateUiState { it.copy(showSkipToNextEp = true) }
            assertThat(viewModel.uiState.value.showSkipToNextEp).isTrue()

            viewModel.cancelPlayNext()

            assertThat(viewModel.uiState.value.showSkipToNextEp).isFalse()
        }

    // ── onPlayerPageInactive (#346) ───────────────────────────

    /** 构造一条相关视频（用于触发「播放首个相关视频」连播）。 */
    private fun relatedVideo(
        aid: Long,
        cid: Long,
    ) = RelatedVideo(
        aid = aid,
        cid = cid,
        cover = "",
        title = "Related Video",
        duration = 0,
        author = null,
        jumpToSeason = false,
        epid = null,
        view = 0,
        danmaku = 0,
    )

    @Test
    fun `onPlayerPageInactive cancels pending related video auto play`() =
        runTest(testDispatcher) {
            // Given: 播放已结束，「播放首个相关视频」倒计时进行中
            every { Prefs.actionAfterPlay } returns ActionAfterPlay.PlayRelated
            every { videoInfoRepository.relatedVideos } returns
                MutableStateFlow(listOf(relatedVideo(aid = 999L, cid = 888L)))
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } coAnswers {
                delay(Long.MAX_VALUE)
                error("unreachable")
            }
            setVideoPlayer(mockPlayer)
            viewModel.checkAndPlayNext()
            runCurrent()
            assertThat(viewModel.uiState.value.showSkipToNextEp).isTrue()

            // When: 用户点开视频详情/UP 主页，播放页离开
            viewModel.onPlayerPageInactive()

            // Then: 倒计时被取消，过点后也不会切换视频（否则详情页会只有声音）
            assertThat(viewModel.uiState.value.showSkipToNextEp).isFalse()
            advanceTimeBy(PlayerConstants.COUNTDOWN_DURATION_MS + 1_000L)
            runCurrent()

            assertThat(viewModel.uiState.value.aid).isNotEqualTo(999L)
            verify(exactly = 0) { mockPlayer.playUrl(any(), any()) }
        }

    // ── 自动连播的预取 ─────────────────────────────────────────

    @Test
    fun `auto play fetches the next episode during the countdown and reuses it`() =
        runPlayerTest {
            // 自动连播有几秒倒计时，正好够把下一集的地址取回来；切过去时不再等取流接口
            every { Prefs.actionAfterPlay } returns ActionAfterPlay.PlayNext
            var playUrlCalls = 0
            every { mockPlayer.playUrl(any(), any()) } answers {
                playUrlCalls++
                null
            }
            playingFrom(
                playlist = listOf(VideoListItem(aid = 1L, cid = 100L, title = "current"), followingVideo()),
                aid = 1L,
                cid = 100L,
                epid = null,
            )

            viewModel.checkAndPlayNext()
            runCurrent()

            // 倒计时里只取地址，不动播放器
            coVerify(exactly = 1) {
                videoPlayRepository.getPlayData(
                    aid = 8L,
                    cid = 800L,
                    preferApiType = any(),
                )
            }
            verify(exactly = 0) { mockPlayer.playUrl(any(), any()) }

            advanceTimeBy(PlayerConstants.COUNTDOWN_DURATION_MS)
            runCurrent()
            // 下一集的首次加载在 IO 线程上：等它切回主线程、真正起了播
            awaitOnMain { playUrlCalls == 1 }

            assertThat(viewModel.uiState.value.cid).isEqualTo(800L)
            coVerify(exactly = 1) {
                videoPlayRepository.getPlayData(
                    aid = 8L,
                    cid = 800L,
                    preferApiType = any(),
                )
            }
            verify { mockPlayer.playUrl("https://example.com/80-7.m4s", "https://example.com/audio-30280.m4s") }
        }

    @Test
    fun `a prefetched address is only used for the same video and part`() =
        runPlayerTest {
            every { Prefs.actionAfterPlay } returns ActionAfterPlay.PlayNext
            val next = followingVideo()
            playingFrom(
                playlist = listOf(VideoListItem(aid = 1L, cid = 100L, title = "current"), next),
                aid = 1L,
                cid = 100L,
                epid = null,
            )
            var playUrlCalls = 0
            every { mockPlayer.playUrl(any(), any()) } answers {
                playUrlCalls++
                null
            }

            viewModel.checkAndPlayNext()
            runCurrent()
            // 倒计时被取消，用户转去看了同一个视频的另一个分 P：地址是按分 P 签发的，用不上
            viewModel.cancelPlayNext()
            viewModel.playNewVideo(VideoListItem(aid = 8L, cid = 801L, title = "P2"))
            awaitOnMain { playUrlCalls == 1 }

            coVerify(exactly = 1) {
                videoPlayRepository.getPlayData(
                    aid = 8L,
                    cid = 801L,
                    preferApiType = any(),
                )
            }

            // 之后播到预取过的那个分 P：预取的那一份已经随上一次不匹配的请求丢掉了
            viewModel.playNewVideo(next)
            awaitOnMain { playUrlCalls == 2 }

            coVerify(exactly = 1) {
                videoPlayRepository.getPlayData(
                    aid = 8L,
                    cid = 801L,
                    preferApiType = any(),
                )
            }

            coVerify(exactly = 2) {
                videoPlayRepository.getPlayData(
                    aid = 8L,
                    cid = 800L,
                    preferApiType = any(),
                )
            }
        }

    @Test
    fun `auto play still works when the prefetch fails`() =
        runPlayerTest {
            every { Prefs.actionAfterPlay } returns ActionAfterPlay.PlayNext
            playingFrom(
                playlist = listOf(VideoListItem(aid = 1L, cid = 100L, title = "current"), followingVideo()),
                aid = 1L,
                cid = 100L,
                epid = null,
            )
            var playUrlCalls = 0
            every { mockPlayer.playUrl(any(), any()) } answers {
                playUrlCalls++
                null
            }
            var attempts = 0
            coEvery {
                videoPlayRepository.getPlayData(
                    aid = 8L,
                    cid = 800L,
                    preferApiType = any(),
                )
            } coAnswers {
                attempts++
                if (attempts == 1) throw IOException("timeout")
                PlayData(
                    dashVideos = listOf(dashVideo(80, 7, "avc1.640028", 1920, 1080)),
                    dashAudios = listOf(dashAudio(30280)),
                )
            }

            viewModel.checkAndPlayNext()
            runCurrent()
            assertThat(attempts).isEqualTo(1)

            advanceTimeBy(PlayerConstants.COUNTDOWN_DURATION_MS)
            runCurrent()
            // 下一集的首次加载在 IO 线程上：等它切回主线程、真正起了播
            awaitOnMain { playUrlCalls == 1 }

            assertThat(attempts).isEqualTo(2)
            verify { mockPlayer.playUrl("https://example.com/80-7.m4s", "https://example.com/audio-30280.m4s") }
        }

    @Test
    fun `onPlayerPageInactive pauses playing player`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.isPlaying } returns true

            viewModel.onPlayerPageInactive()

            verify { mockPlayer.pause() }
        }

    // ── updateMediaProfile tests ──────────────────────────────

    @Test
    fun `wantsPlayback follows the user's intent rather than the player state`() =
        runPlayerTest {
            // Given: 还在加载、没出画面（playerState 不是 Playing），但用户是要播放的
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } coAnswers {
                delay(Long.MAX_VALUE)
                error("unreachable")
            }
            initSession(aid = 10L, cid = 100L)
            setVideoPlayer(mockPlayer)

            viewModel.loadVideoWithResources()

            // Then: 「先暂停、关掉面板再恢复」看的是它，缓冲期间同样算「要播放」
            assertThat(viewModel.wantsPlayback).isTrue()
            assertThat(viewModel.uiState.value.playerState).isNotEqualTo(PlayerState.Playing)

            viewModel.pausePlayback()
            assertThat(viewModel.wantsPlayback).isFalse()

            viewModel.resumePlayback()
            assertThat(viewModel.wantsPlayback).isTrue()
        }

    @Test
    fun `updateMediaProfile updates quality in state`() =
        runTest(testDispatcher) {
            viewModel.updateMediaProfile(MediaProfileSettingAction.SetQuality(116))

            assertThat(viewModel.uiState.value.mediaProfileState.qualityId).isEqualTo(116)
        }

    @Test
    fun `updateMediaProfile updates videoCodec in state`() =
        runTest(testDispatcher) {
            viewModel.updateMediaProfile(MediaProfileSettingAction.SetVideoCodec(VideoCodec.HEVC))

            assertThat(viewModel.uiState.value.mediaProfileState.videoCodec).isEqualTo(VideoCodec.HEVC)
        }

    @Test
    fun `updateMediaProfile updates audio in state`() =
        runTest(testDispatcher) {
            viewModel.updateMediaProfile(MediaProfileSettingAction.SetAudio(Audio.A132K))

            assertThat(viewModel.uiState.value.mediaProfileState.audio).isEqualTo(Audio.A132K)
        }

    @Test
    fun `updateMediaProfile does nothing when state unchanged`() =
        runTest(testDispatcher) {
            val before = viewModel.uiState.value.mediaProfileState

            viewModel.updateMediaProfile(MediaProfileSettingAction.SetQuality(80))

            assertThat(viewModel.uiState.value.mediaProfileState).isEqualTo(before)
        }

    @Test
    fun `updateMediaProfile with player pauses and re-resolves`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 5000L

            viewModel.updateMediaProfile(MediaProfileSettingAction.SetQuality(116))
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.mediaProfileState.qualityId).isEqualTo(116)
            verify { mockPlayer.pause() }
        }

    @Test
    fun `updateMediaProfile replays at current position after resolving`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 42_000L
            setPlayData(
                PlayData(
                    dashVideos = listOf(dashVideo(120, 7, "avc1.640034", 2160, 3840)),
                    dashAudios = listOf(dashAudio(30280)),
                ),
            )

            viewModel.updateMediaProfile(MediaProfileSettingAction.SetQuality(120))
            advanceUntilIdle()

            // 解析成功后从当前位置续播，并进入缓冲态
            verify { mockPlayer.playUrl(any(), any()) }
            verify { mockPlayer.seekTo(42_000L) }
            assertThat(viewModel.uiState.value.isBuffering).isTrue()
        }

    @Test
    fun `updateMediaProfile replays only the last choice when the earlier ranking returns late`() =
        runPlayerTest {
            // 开着自动选源时解析地址要测速：连选两档，先选的那一档后到，不能把后选的盖掉
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 1000L
            every { Prefs.autoSelectCdn } returns true
            setPlayData(
                PlayData(
                    dashVideos =
                        listOf(
                            dashVideo(80, 7, "avc1.640028", 1920, 1080),
                            dashVideo(32, 7, "avc1.64001F", 852, 480),
                        ),
                    dashAudios = listOf(dashAudio(30280)),
                ),
            )
            val slowRanking = CompletableDeferred<List<String>>()
            coEvery { cdnSelector.rank(any()) } coAnswers {
                val urls = firstArg<List<String>>()
                if (urls.any { it.contains("/80-") }) {
                    withContext(NonCancellable) { slowRanking.await() }
                } else {
                    urls
                }
            }

            // 默认就是 1080P：第一档要选别的（116 在播放数据里没有，会落到 1080P 的流上），否则原样返回
            viewModel.updateMediaProfile(MediaProfileSettingAction.SetQuality(116))
            runCurrent()
            assertThat(viewModel.uiState.value.mediaProfileState.qualityId).isEqualTo(116)
            viewModel.updateMediaProfile(MediaProfileSettingAction.SetQuality(32))
            runCurrent()

            verify { mockPlayer.playUrl("https://example.com/32-7.m4s", "https://example.com/audio-30280.m4s") }

            // 先选的那一档这时才测完
            slowRanking.complete(listOf("https://example.com/80-7.m4s"))
            runCurrent()

            verify(exactly = 1) { mockPlayer.playUrl(any(), any()) }
            verify(exactly = 0) { mockPlayer.playUrl("https://example.com/80-7.m4s", any()) }
            assertThat(viewModel.uiState.value.mediaProfileState.qualityId).isEqualTo(32)
            assertThat(viewModel.uiState.value.isBuffering).isTrue()
        }

    @Test
    fun `updateMediaProfile ranks video and audio candidates concurrently`() =
        runPlayerTest {
            // 视频与音频两路先后各测一遍只是白等：一路还挂着时另一路就该已经在测了
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 1000L
            every { Prefs.autoSelectCdn } returns true
            setPlayData(
                PlayData(
                    dashVideos = listOf(dashVideo(80, 7, "avc1.640028", 1920, 1080)),
                    dashAudios = listOf(dashAudio(30280), dashAudio(30232)),
                ),
            )
            val videoRanking = CompletableDeferred<List<String>>()
            val ranked = mutableListOf<String>()
            coEvery { cdnSelector.rank(any()) } coAnswers {
                val urls = firstArg<List<String>>()
                ranked.add(urls.first())
                if (urls.first().endsWith("/80-7.m4s")) videoRanking.await()
                urls
            }

            viewModel.updateMediaProfile(MediaProfileSettingAction.SetQuality(116))
            runCurrent()

            // 视频那一路还挂着，音频那一路已经在测了
            assertThat(ranked).contains("https://example.com/audio-30280.m4s")
            verify(exactly = 0) { mockPlayer.playUrl(any(), any()) }

            videoRanking.complete(listOf("https://example.com/80-7.m4s"))
            runCurrent()

            verify { mockPlayer.playUrl("https://example.com/80-7.m4s", "https://example.com/audio-30280.m4s") }
        }

    @Test
    fun `playNewVideo discards a quality change still being ranked for the previous video`() =
        runPlayerTest {
            // 上一档还在测速就切了视频：测完不能拿旧视频的地址去重播，那会把新视频顶掉
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 1000L
            every { Prefs.autoSelectCdn } returns true
            setPlayData(
                PlayData(
                    dashVideos = listOf(dashVideo(80, 7, "avc1.640028", 1920, 1080)),
                    dashAudios = listOf(dashAudio(30280)),
                ),
            )
            val slowRanking = CompletableDeferred<List<String>>()
            var rankings = 0
            coEvery { cdnSelector.rank(any()) } coAnswers {
                val urls = firstArg<List<String>>()
                if (++rankings == 1) withContext(NonCancellable) { slowRanking.await() }
                urls
            }
            coEvery {
                videoPlayRepository.getPlayData(
                    aid = 20L,
                    cid = 222L,
                    preferApiType = any(),
                )
            } returns
                PlayData(
                    dashVideos = listOf(dashVideo(32, 7, "avc1.64001F", 852, 480)),
                    dashAudios = listOf(dashAudio(30280)),
                )

            viewModel.updateMediaProfile(MediaProfileSettingAction.SetQuality(116))
            runCurrent()
            var playUrlCalls = 0
            every { mockPlayer.playUrl(any(), any()) } answers {
                playUrlCalls++
                null
            }
            viewModel.playNewVideo(VideoListItem(aid = 20, cid = 222L, title = "next"))
            awaitOnMain {
                viewModel.uiState.value.availableQuality
                    .containsKey(32)
            }
            slowRanking.complete(listOf("https://example.com/80-7.m4s"))
            // 新视频的加载在 IO 线程上：等它切回主线程。上一档若没被作废，这里数到的是拿旧地址的那一次
            awaitOnMain { playUrlCalls >= 1 }
            runCurrent()

            verify { mockPlayer.playUrl("https://example.com/32-7.m4s", "https://example.com/audio-30280.m4s") }
            verify(exactly = 0) { mockPlayer.playUrl("https://example.com/80-7.m4s", any()) }
        }

    @Test
    fun `updateMediaProfile reports failure when media urls cannot be resolved`() =
        runTest(testDispatcher) {
            // Given: playData 为空（首次加载失败 / 未加载），解析必然返回 null
            setVideoPlayer(mockPlayer)
            updateUiState { it.copy(playerState = PlayerState.Playing, isBuffering = false) }

            // When
            viewModel.updateMediaProfile(MediaProfileSettingAction.SetQuality(116))
            advanceUntilIdle()

            // Then: 不再静默无操作，而是给出可见错误
            val state = viewModel.uiState.value
            assertThat(state.playerState).isInstanceOf(PlayerState.Error::class.java)
            assertThat((state.playerState as PlayerState.Error).message)
                .isEqualTo("视频源解析失败，请稍后重试")
            assertThat(state.isBuffering).isFalse()
        }

    // ── detachPlayer test ─────────────────────────────────────

    @Test
    fun `detachPlayer releases player and sets videoPlayer to null`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)

            viewModel.detachPlayer()

            verify { mockPlayer.release() }
            assertThat(viewModel.videoPlayer).isNull()
        }

    @Test
    fun `detachPlayer does nothing when player is null`() =
        runTest(testDispatcher) {
            viewModel.detachPlayer()

            assertThat(viewModel.videoPlayer).isNull()
        }

    // ── session flag test ─────────────────────────────────────

    @Test
    fun `markSessionStarted flips isSessionStarted from false to true`() =
        runTest(testDispatcher) {
            assertThat(viewModel.isSessionStarted).isFalse()

            viewModel.markSessionStarted()

            assertThat(viewModel.isSessionStarted).isTrue()
        }

    // ── trySendHeartbeat test ─────────────────────────────────

    @Test
    fun `trySendHeartbeat does not update local history`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 5000L
            every { mockPlayer.duration } returns 60000L

            viewModel.trySendHeartbeat()

            verify(exactly = 0) { videoInfoRepository.updateHistory(any(), any()) }
        }

    // ── 解码回退 (#288) ───────────────────────────────────────

    private fun setPlayData(data: PlayData) {
        val field = PlayerViewModel::class.java.getDeclaredField("playData")
        field.isAccessible = true
        field.set(viewModel, data)
    }

    private fun setCdnCandidates(
        video: List<String>,
        audio: List<String>,
    ) {
        PlayerViewModel::class.java
            .getDeclaredField("videoCdnCandidates")
            .apply {
                isAccessible = true
                set(viewModel, video)
            }
        PlayerViewModel::class.java
            .getDeclaredField("audioCdnCandidates")
            .apply {
                isAccessible = true
                set(viewModel, audio)
            }
    }

    @Test
    fun `onError falls back to next CDN candidate when autoSelectCdn enabled`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { Prefs.autoSelectCdn } returns true
            every { mockPlayer.currentPosition } returns 5000L
            setCdnCandidates(
                video = listOf("https://cdn1.example/v.m4s", "https://cdn2.example/v.m4s"),
                audio = listOf("https://cdn1.example/a.m4s"),
            )
            // 正在看的时候线路报错：换线后要接着播。落下意图时播放器记了一次 start()，先清掉再验换线
            wantPlayback()
            clearMocks(mockPlayer, answers = false, recordedCalls = true)

            getVideoPlayerListener().onError(IOException("source error"))

            verify { mockPlayer.playUrl("https://cdn2.example/v.m4s", "https://cdn1.example/a.m4s") }
            verify { mockPlayer.prepare() }
            verify { mockPlayer.seekTo(5000L) }
            verify { mockPlayer.start() }
            // 重播统一由 replayMedia 进入缓冲态
            assertThat(viewModel.uiState.value.playerState).isNotInstanceOf(PlayerState.Error::class.java)
            assertThat(viewModel.uiState.value.isBuffering).isTrue()
        }

    @Test
    fun `onError sets error when no remaining CDN candidate`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { Prefs.autoSelectCdn } returns true
            setCdnCandidates(
                video = listOf("https://cdn1.example/v.m4s"),
                audio = emptyList(),
            )

            getVideoPlayerListener().onError(IOException("boom"))

            assertThat(viewModel.uiState.value.playerState).isInstanceOf(PlayerState.Error::class.java)
        }

    @Test
    fun `onError sets error for errors a CDN switch cannot fix`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            // 不是网络或源数据类错误：换地址解决不了，即使还有候选也直接进错误态
            setCdnCandidates(
                video = listOf("https://cdn1.example/v.m4s", "https://cdn2.example/v.m4s"),
                audio = emptyList(),
            )

            getVideoPlayerListener().onError(RuntimeException("boom"))

            verify(exactly = 0) { mockPlayer.playUrl(any(), any()) }
            assertThat(viewModel.uiState.value.playerState).isInstanceOf(PlayerState.Error::class.java)
        }

    @Test
    fun `onError CDN fallback toasts the line switch`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { Prefs.autoSelectCdn } returns true
            every { mockPlayer.currentPosition } returns 5000L
            setCdnCandidates(
                video = listOf("https://cdn1.example/v.m4s", "https://cdn2.example/v.m4s"),
                audio = listOf("https://cdn1.example/a.m4s"),
            )

            viewModel.uiEffect.test {
                getVideoPlayerListener().onError(IOException("source error"))
                advanceUntilIdle()

                val effect = awaitItem()
                assertThat(effect).isInstanceOf(PlayerUiEffect.ShowToast::class.java)
                assertThat((effect as PlayerUiEffect.ShowToast).message).contains("备用线路")
            }

            verify { mockPlayer.playUrl("https://cdn2.example/v.m4s", "https://cdn1.example/a.m4s") }
        }

    @Test
    fun `onError does not switch CDN for non network errors`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { Prefs.autoSelectCdn } returns true
            setCdnCandidates(
                video = listOf("https://cdn1.example/v.m4s", "https://cdn2.example/v.m4s"),
                audio = listOf("https://cdn1.example/a.m4s"),
            )

            // 解码 / 音频管线类错误换源地址不会改善，不应白白重播
            getVideoPlayerListener().onError(IllegalArgumentException("Buffer too small"))

            verify(exactly = 0) { mockPlayer.playUrl(any(), any()) }
            assertThat(viewModel.uiState.value.playerState).isInstanceOf(PlayerState.Error::class.java)
        }

    // ── 起播后持续 / 反复缓冲换线 (#339) ──────────────────────

    private val cdn1 = "https://cdn1.example/v.m4s"
    private val cdn2 = "https://cdn2.example/v.m4s"
    private val cdn3 = "https://cdn3.example/v.m4s"
    private val cdn4 = "https://cdn4.example/v.m4s"
    private val cdnAudio = "https://cdn1.example/a.m4s"

    /** 开启自动选源、给出候选 CDN，并处于「用户要播放」的意图下（播放器还没出过画面）。 */
    private fun preparePlaybackWithCdnCandidates(videoUrls: List<String>) {
        setVideoPlayer(mockPlayer)
        every { Prefs.autoSelectCdn } returns true
        every { mockPlayer.currentPosition } returns 5_000L
        setCdnCandidates(video = videoUrls, audio = listOf(cdnAudio))
        wantPlayback()
        // 准备阶段的调用（wantPlayback 触发的 start）不属于被测行为
        clearMocks(mockPlayer, answers = false, recordedCalls = true)
    }

    /** [preparePlaybackWithCdnCandidates] 之后让播放器回调过一次 onPlay（已经出过画面）。 */
    private fun startedPlaybackWithCdnCandidates(videoUrls: List<String>) {
        preparePlaybackWithCdnCandidates(videoUrls)
        getVideoPlayerListener().onPlay()
    }

    @Test
    fun `buffering before the first frame never switches CDN`() =
        runTest(testDispatcher) {
            preparePlaybackWithCdnCandidates(listOf(cdn1, cdn2))

            // 还没有 onPlay：这是起播阶段的缓冲，建连、拉首帧本来就慢
            getVideoPlayerListener().onBuffering()
            advanceTimeBy(PlayerConstants.BUFFERING_CDN_SWITCH_DELAY_MS * 2)

            verify(exactly = 0) { mockPlayer.playUrl(any(), any()) }
        }

    @Test
    fun `buffering that lasts too long switches to the next CDN at the current position`() =
        runTest(testDispatcher) {
            startedPlaybackWithCdnCandidates(listOf(cdn1, cdn2, cdn3))
            val listener = getVideoPlayerListener()

            listener.onBuffering()
            advanceTimeBy(PlayerConstants.BUFFERING_CDN_SWITCH_DELAY_MS - 1)
            // 还在等待时间内：不急着换线
            verify(exactly = 0) { mockPlayer.playUrl(any(), any()) }

            advanceTimeBy(1)
            runCurrent()

            verifyOrder {
                mockPlayer.playUrl(cdn2, cdnAudio)
                mockPlayer.prepare()
                mockPlayer.seekTo(5_000L)
                mockPlayer.start()
            }
            assertThat(viewModel.uiState.value.playerState).isNotInstanceOf(PlayerState.Error::class.java)
            assertThat(viewModel.uiState.value.isBuffering).isTrue()

            // 新线路起播阶段的缓冲同样不计入：不会再继续往下换
            listener.onBuffering()
            advanceTimeBy(PlayerConstants.BUFFERING_CDN_SWITCH_DELAY_MS * 2)
            verify(exactly = 0) { mockPlayer.playUrl(cdn3, any()) }
        }

    @Test
    fun `buffering that recovers in time does not switch CDN`() =
        runTest(testDispatcher) {
            startedPlaybackWithCdnCandidates(listOf(cdn1, cdn2))
            val listener = getVideoPlayerListener()

            listener.onBuffering()
            advanceTimeBy(PlayerConstants.BUFFERING_CDN_SWITCH_DELAY_MS / 2)
            listener.onPlay()
            advanceTimeBy(PlayerConstants.BUFFERING_CDN_SWITCH_DELAY_MS * 2)

            verify(exactly = 0) { mockPlayer.playUrl(any(), any()) }
        }

    @Test
    fun `frequent rebuffers switch CDN without waiting for the long buffering timeout`() =
        runTest(testDispatcher) {
            startedPlaybackWithCdnCandidates(listOf(cdn1, cdn2))
            val listener = getVideoPlayerListener()

            repeat(2) {
                listener.onBuffering()
                listener.onPlay()
                advanceTimeBy(5_000)
            }
            verify(exactly = 0) { mockPlayer.playUrl(any(), any()) }

            // 15 秒内第 3 次缓冲：每次都不长，但明显撑不起这个码率
            listener.onBuffering()

            verify { mockPlayer.playUrl(cdn2, cdnAudio) }
            verify { mockPlayer.seekTo(5_000L) }
        }

    @Test
    fun `rebuffers spread beyond the window do not switch CDN`() =
        runTest(testDispatcher) {
            startedPlaybackWithCdnCandidates(listOf(cdn1, cdn2))
            val listener = getVideoPlayerListener()

            repeat(3) {
                listener.onBuffering()
                listener.onPlay()
                // 间隔 16 秒：第 3 次缓冲时第 1 次的标记已经出了 30 秒窗口
                advanceTimeBy(16_000)
            }
            advanceTimeBy(PlayerConstants.BUFFERING_CDN_SWITCH_DELAY_MS)

            verify(exactly = 0) { mockPlayer.playUrl(any(), any()) }
        }

    @Test
    fun `buffering caused by seeking does not count towards a CDN switch`() =
        runTest(testDispatcher) {
            startedPlaybackWithCdnCandidates(listOf(cdn1, cdn2))
            val listener = getVideoPlayerListener()

            // 连续拖动几次进度，每次都重新缓冲
            repeat(5) {
                viewModel.seekToTime(30_000L * (it + 1))
                listener.onBuffering()
                listener.onPlay()
                advanceTimeBy(1_000)
            }
            advanceTimeBy(PlayerConstants.BUFFERING_CDN_SWITCH_DELAY_MS)

            verify(exactly = 0) { mockPlayer.playUrl(any(), any()) }
        }

    @Test
    fun `seek exemption expires so a real stall afterwards still counts`() =
        runTest(testDispatcher) {
            startedPlaybackWithCdnCandidates(listOf(cdn1, cdn2))
            val listener = getVideoPlayerListener()

            // 拖到已缓冲的位置：没有产生缓冲，标记在 3 秒后作废
            viewModel.seekToTime(60_000L)
            advanceTimeBy(PlayerConstants.SEEK_REBUFFER_GRACE_MS)
            runCurrent()

            repeat(PlayerConstants.REBUFFER_SWITCH_THRESHOLD) {
                listener.onBuffering()
                listener.onPlay()
                advanceTimeBy(1_000)
            }

            verify { mockPlayer.playUrl(cdn2, cdnAudio) }
        }

    @Test
    fun `pausing cancels the pending CDN switch`() =
        runTest(testDispatcher) {
            startedPlaybackWithCdnCandidates(listOf(cdn1, cdn2))
            val listener = getVideoPlayerListener()

            listener.onBuffering()
            viewModel.pausePlayback()
            advanceTimeBy(PlayerConstants.BUFFERING_CDN_SWITCH_DELAY_MS * 2)

            // 换线重播会 start()，用户暂停着的视频不能被它拉起来
            verify(exactly = 0) { mockPlayer.playUrl(any(), any()) }
            verify(exactly = 0) { mockPlayer.start() }
            assertThat(viewModel.uiState.value.playerState).isEqualTo(PlayerState.Paused)
        }

    @Test
    fun `resuming during the same buffering restarts the CDN switch timer`() =
        runTest(testDispatcher) {
            startedPlaybackWithCdnCandidates(listOf(cdn1, cdn2))
            val listener = getVideoPlayerListener()

            listener.onBuffering()
            advanceTimeBy(4_000)
            viewModel.pausePlayback()
            advanceTimeBy(4_000)
            viewModel.resumePlayback()
            // 播放器不会重发 onBuffering，暂停时取消的计时要从恢复这一刻重新算
            advanceTimeBy(PlayerConstants.BUFFERING_CDN_SWITCH_DELAY_MS - 1)
            verify(exactly = 0) { mockPlayer.playUrl(any(), any()) }

            advanceTimeBy(1)
            runCurrent()

            verify { mockPlayer.playUrl(cdn2, cdnAudio) }
        }

    @Test
    fun `buffering switches are limited per playback`() =
        runTest(testDispatcher) {
            startedPlaybackWithCdnCandidates(listOf(cdn1, cdn2, cdn3, cdn4))
            val listener = getVideoPlayerListener()

            repeat(PlayerConstants.MAX_BUFFERING_CDN_SWITCHES) {
                listener.onBuffering()
                advanceTimeBy(PlayerConstants.BUFFERING_CDN_SWITCH_DELAY_MS)
                runCurrent()
                // 新线路起播了，但之后又卡住
                listener.onPlay()
            }
            verify { mockPlayer.playUrl(cdn2, cdnAudio) }
            verify { mockPlayer.playUrl(cdn3, cdnAudio) }

            // 已经到上限：第 4 条候选留着给报错回退用，不再因为缓冲去试
            listener.onBuffering()
            advanceTimeBy(PlayerConstants.BUFFERING_CDN_SWITCH_DELAY_MS)
            runCurrent()
            verify(exactly = 0) { mockPlayer.playUrl(cdn4, any()) }
        }

    @Test
    fun `buffering switches CDN even when autoSelectCdn is disabled`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { Prefs.autoSelectCdn } returns false
            setCdnCandidates(video = listOf(cdn1, cdn2), audio = listOf(cdnAudio))
            val listener = getVideoPlayerListener()
            listener.onPlay()

            listener.onBuffering()
            advanceTimeBy(PlayerConstants.BUFFERING_CDN_SWITCH_DELAY_MS * 2)

            // 「自动选源」只管候选的先后顺序；线路卡住了就要换，不能让观众对着转圈直到报错
            verify(exactly = 1) { mockPlayer.playUrl(cdn2, cdnAudio) }
        }

    @Test
    fun `buffering does nothing when no CDN candidate is left`() =
        runTest(testDispatcher) {
            startedPlaybackWithCdnCandidates(listOf(cdn1))
            val listener = getVideoPlayerListener()

            repeat(PlayerConstants.REBUFFER_SWITCH_THRESHOLD) {
                listener.onBuffering()
                listener.onPlay()
            }
            listener.onBuffering()
            advanceTimeBy(PlayerConstants.BUFFERING_CDN_SWITCH_DELAY_MS)
            runCurrent()

            verify(exactly = 0) { mockPlayer.playUrl(any(), any()) }
        }

    @Test
    fun `starting another source drops the pending buffering switch`() =
        runTest(testDispatcher) {
            startedPlaybackWithCdnCandidates(listOf(cdn1, cdn2))
            getVideoPlayerListener().onBuffering()

            // 旧视频的计时还挂着，此时换了画质 / 换了集
            viewModel.executePlayback(PlayerViewModel.MediaUrls(cdn1, cdnAudio, videoEnhance = null))
            advanceTimeBy(PlayerConstants.BUFFERING_CDN_SWITCH_DELAY_MS * 2)

            // 只允许换源本身这一次 playUrl，不能再用旧候选去重播
            verify(exactly = 1) { mockPlayer.playUrl(any(), any()) }
        }

    @Test
    fun `buffering CDN switch toasts the line switch`() =
        runTest(testDispatcher) {
            startedPlaybackWithCdnCandidates(listOf(cdn1, cdn2))
            viewModel.uiEffect.test {
                getVideoPlayerListener().onBuffering()
                advanceTimeBy(PlayerConstants.BUFFERING_CDN_SWITCH_DELAY_MS)
                runCurrent()

                val effect = awaitItem()
                assertThat(effect).isInstanceOf(PlayerUiEffect.ShowToast::class.java)
                assertThat((effect as PlayerUiEffect.ShowToast).message).contains("缓冲")
            }
        }

    private fun dashVideo(
        quality: Int,
        codecId: Int,
        codecs: String,
        width: Int = 1920,
        height: Int = 1080,
    ) = DashVideo(
        quality = quality,
        baseUrl = "https://example.com/$quality-$codecId.m4s",
        bandwidth = 1_000_000,
        codecId = codecId,
        width = width,
        height = height,
        frameRate = "30",
        backUrl = emptyList(),
        codecs = codecs,
    )

    /** 构造音轨（codecId 对应 B 站音频 ID，如 30280 = 192K）。 */
    private fun dashAudio(codecId: Int) =
        DashAudio(
            baseUrl = "https://example.com/audio-$codecId.m4s",
            bandwidth = 192_000,
            codecId = codecId,
            backUrl = emptyList(),
        )

    @Test
    fun `onVideoDecodeUnsupported falls back to next decodable codec and toasts`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 1000L
            setPlayData(
                PlayData(
                    dashVideos =
                        listOf(
                            dashVideo(120, 7, "avc1.640034", 2160, 3840),
                            dashVideo(120, 12, "hev1.1.6.L153.90", 2160, 3840),
                        ),
                    dashAudios = emptyList(),
                ),
            )
            updateUiState {
                it.copy(
                    mediaProfileState =
                        MediaProfileState(
                            qualityId = 120,
                            videoCodec = VideoCodec.AVC,
                            audio = Audio.A192K,
                        ),
                )
            }
            every { videoCapabilityProvider.isDecodable(match { it.codec == VideoCodec.AVC }) } returns false
            every { videoCapabilityProvider.isDecodable(match { it.codec == VideoCodec.HEVC }) } returns true

            viewModel.uiEffect.test {
                getVideoPlayerListener().onVideoDecodeUnsupported()
                advanceUntilIdle()

                val effect = awaitItem()
                assertThat(effect).isInstanceOf(PlayerUiEffect.ShowToast::class.java)
                assertThat((effect as PlayerUiEffect.ShowToast).message).contains("HEVC/H.265")
            }

            assertThat(viewModel.uiState.value.mediaProfileState.videoCodec).isEqualTo(VideoCodec.HEVC)
            assertThat(viewModel.uiState.value.mediaProfileState.qualityId).isEqualTo(120)
            verify { mockPlayer.playUrl(any(), any()) }
        }

    @Test
    fun `onVideoDecodeUnsupported falls back to untried combo even if capability rejects all`() =
        runTest(testDispatcher) {
            // 能力判定认为全部不可解，但仍有未尝试组合 → 应兜底尝试而非直接报错
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 1000L
            setPlayData(
                PlayData(
                    dashVideos =
                        listOf(
                            dashVideo(120, 7, "avc1.640034", 2160, 3840),
                            dashVideo(80, 7, "avc1.640028"),
                        ),
                    dashAudios = emptyList(),
                ),
            )
            updateUiState {
                it.copy(
                    mediaProfileState =
                        MediaProfileState(qualityId = 120, videoCodec = VideoCodec.AVC, audio = Audio.A192K),
                )
            }
            every { videoCapabilityProvider.isDecodable(any()) } returns false

            viewModel.uiEffect.test {
                getVideoPlayerListener().onVideoDecodeUnsupported()
                advanceUntilIdle()
                awaitItem()
            }

            assertThat(viewModel.uiState.value.mediaProfileState.qualityId).isEqualTo(80)
            assertThat(viewModel.uiState.value.mediaProfileState.videoCodec).isEqualTo(VideoCodec.AVC)
            verify { mockPlayer.playUrl(any(), any()) }
        }

    @Test
    fun `playNewVideo resets media profile from prefs`() =
        runTest(testDispatcher) {
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } coAnswers {
                delay(Long.MAX_VALUE)
                error("unreachable")
            }
            updateUiState {
                it.copy(
                    mediaProfileState =
                        MediaProfileState(
                            qualityId = 120,
                            videoCodec = VideoCodec.HEVC,
                            audio = Audio.ADolbyAtoms,
                        ),
                )
            }

            viewModel.playNewVideo(VideoListItem(aid = 10, cid = 20, title = "New"))

            val profile = viewModel.uiState.value.mediaProfileState
            assertThat(profile.qualityId).isEqualTo(Resolution.R1080P.code)
            assertThat(profile.videoCodec).isEqualTo(VideoCodec.AVC)
            assertThat(profile.audio).isEqualTo(Audio.A192K)
        }

    @Test
    fun `init resets media profile from prefs`() {
        updateUiState {
            it.copy(
                mediaProfileState =
                    MediaProfileState(qualityId = 120, videoCodec = VideoCodec.HEVC, audio = Audio.ADolbyAtoms),
            )
        }

        viewModel.init(
            aid = 1L,
            cid = 2L,
            epid = null,
            title = "t",
            lastPlayed = 0,
            fromSeason = false,
            subType = 0,
            seasonId = 0,
            authorName = "",
        )

        val profile = viewModel.uiState.value.mediaProfileState
        assertThat(profile.qualityId).isEqualTo(Resolution.R1080P.code)
        assertThat(profile.videoCodec).isEqualTo(VideoCodec.AVC)
        assertThat(profile.audio).isEqualTo(Audio.A192K)
    }

    @Test
    fun `updateMediaProfile refreshes available codecs for new quality`() =
        runTest(testDispatcher) {
            setPlayData(
                PlayData(
                    dashVideos =
                        listOf(
                            dashVideo(116, 12, "hev1.1.6.L120.90"),
                            dashVideo(80, 7, "avc1.640028"),
                        ),
                    dashAudios = emptyList(),
                ),
            )

            viewModel.updateMediaProfile(MediaProfileSettingAction.SetQuality(116))

            assertThat(viewModel.uiState.value.availableVideoCodec).containsExactly(VideoCodec.HEVC)
        }

    @Test
    fun `updateMediaProfile resolves url by target codec`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 0L
            setPlayData(
                PlayData(
                    dashVideos =
                        listOf(
                            dashVideo(80, 7, "avc1.640028"),
                            dashVideo(80, 12, "hev1.1.6.L120.90"),
                        ),
                    dashAudios = emptyList(),
                ),
            )
            updateUiState {
                it.copy(
                    mediaProfileState =
                        MediaProfileState(qualityId = 80, videoCodec = VideoCodec.AVC, audio = Audio.A192K),
                )
            }

            viewModel.updateMediaProfile(MediaProfileSettingAction.SetVideoCodec(VideoCodec.HEVC))
            advanceUntilIdle()

            // baseUrl 形如 https://example.com/<quality>-<codecId>.m4s
            verify { mockPlayer.playUrl(match { it.contains("80-12") }, any()) }
        }

    @Test
    fun `onVideoDecodeUnsupported fails when no candidate left`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 1000L
            setPlayData(
                PlayData(
                    dashVideos = listOf(dashVideo(120, 7, "avc1.640034", 2160, 3840)),
                    dashAudios = emptyList(),
                ),
            )
            updateUiState {
                it.copy(
                    mediaProfileState =
                        MediaProfileState(qualityId = 120, videoCodec = VideoCodec.AVC, audio = Audio.A192K),
                )
            }
            every { videoCapabilityProvider.isDecodable(any()) } returns false

            getVideoPlayerListener().onVideoDecodeUnsupported()
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.playerState).isInstanceOf(PlayerState.Error::class.java)
        }

    // ── 音频解码回退 ─────────────────────────────────────────

    @Test
    fun `onAudioDecodeUnsupported falls back to AAC track and toasts`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 30_000L
            setPlayData(
                PlayData(
                    dashVideos = listOf(dashVideo(80, 7, "avc1.640028")),
                    dashAudios = listOf(dashAudio(30280), dashAudio(30232)),
                    dolby = dashAudio(30250),
                ),
            )
            updateUiState {
                it.copy(
                    mediaProfileState =
                        MediaProfileState(qualityId = 80, videoCodec = VideoCodec.AVC, audio = Audio.ADolbyAtoms),
                    availableAudio = listOf(Audio.A192K, Audio.A132K, Audio.ADolbyAtoms),
                )
            }

            viewModel.uiEffect.test {
                getVideoPlayerListener().onAudioDecodeUnsupported()
                advanceUntilIdle()

                val effect = awaitItem()
                assertThat(effect).isInstanceOf(PlayerUiEffect.ShowToast::class.java)
                assertThat((effect as PlayerUiEffect.ShowToast).message).contains("192K")
            }

            // 音轨状态同步到最低可用 AAC 档，并从出错位置续播
            assertThat(viewModel.uiState.value.mediaProfileState.audio).isEqualTo(Audio.A192K)
            assertThat(viewModel.uiState.value.isBuffering).isTrue()
            verify { mockPlayer.playUrl(any(), any()) }
            verify { mockPlayer.seekTo(30_000L) }
        }

    @Test
    fun `onAudioDecodeUnsupported skips already tried tracks`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 0L
            setPlayData(
                PlayData(
                    dashVideos = listOf(dashVideo(80, 7, "avc1.640028")),
                    dashAudios = listOf(dashAudio(30280), dashAudio(30232)),
                    dolby = dashAudio(30250),
                ),
            )
            updateUiState {
                it.copy(
                    mediaProfileState =
                        MediaProfileState(qualityId = 80, videoCodec = VideoCodec.AVC, audio = Audio.ADolbyAtoms),
                    availableAudio = listOf(Audio.A192K, Audio.A132K, Audio.ADolbyAtoms),
                )
            }

            // 第一次回退到 192K，第二次应继续降到 132K（不重复尝试 192K）
            getVideoPlayerListener().onAudioDecodeUnsupported()
            advanceUntilIdle()
            getVideoPlayerListener().onAudioDecodeUnsupported()
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.mediaProfileState.audio).isEqualTo(Audio.A132K)
        }

    @Test
    fun `onAudioDecodeUnsupported fails when no other audio available`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            setPlayData(
                PlayData(
                    dashVideos = listOf(dashVideo(80, 7, "avc1.640028")),
                    dashAudios = listOf(dashAudio(30280)),
                ),
            )
            updateUiState {
                it.copy(
                    mediaProfileState =
                        MediaProfileState(qualityId = 80, videoCodec = VideoCodec.AVC, audio = Audio.A192K),
                    availableAudio = listOf(Audio.A192K),
                )
            }

            getVideoPlayerListener().onAudioDecodeUnsupported()
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertThat(state.playerState).isInstanceOf(PlayerState.Error::class.java)
            assertThat((state.playerState as PlayerState.Error).message)
                .isEqualTo("音频解码失败，请在播放器菜单中切换音轨")
        }

    // ── 起播自动降档提示 ─────────────────────────────────────

    /**
     * 反射调用私有 suspend 方法 `loadPlaybackConfig`。
     *
     * Kotlin 的 suspend 方法编译后末尾多一个 [Continuation] 参数，这里手动补齐后
     * 把调用方协程的续体交进去，避免依赖额外反射库。
     */
    private suspend fun loadPlaybackConfigForTest(
        aid: Long,
        cid: Long,
    ) {
        suspendCoroutine<Any?> { continuation ->
            val method =
                PlayerViewModel::class.java.getDeclaredMethod(
                    "loadPlaybackConfig",
                    java.lang.Long.TYPE,
                    java.lang.Long.TYPE,
                    java.lang.Integer.TYPE,
                    Continuation::class.java,
                )
            method.isAccessible = true
            try {
                val result = method.invoke(viewModel, aid, cid, 0, continuation)
                // 未发生挂起时（如 mock 直接返回）不会回调续体，这里手动恢复，避免测试永久挂住
                if (result !== COROUTINE_SUSPENDED) continuation.resumeWith(Result.success(result))
            } catch (e: Throwable) {
                continuation.resumeWith(Result.failure(e))
            }
        }
    }

    @Test
    fun `decodeFallbackNotice reports quality downgrade only`() {
        val notice =
            decodeFallbackNotice(
                requestedQualityId = Resolution.R4K.code,
                selected = PlaybackCandidate(Resolution.R1080P.code, VideoCodec.AVC),
                preferredCodec = VideoCodec.AVC,
                targetQualityCodecs = listOf(VideoCodec.AVC),
            )

        assertThat(notice).isEqualTo("当前设备不支持 4K，已切换到 1080P")
    }

    @Test
    fun `decodeFallbackNotice reports codec downgrade only`() {
        val notice =
            decodeFallbackNotice(
                requestedQualityId = Resolution.R1080P.code,
                selected = PlaybackCandidate(Resolution.R1080P.code, VideoCodec.HEVC),
                preferredCodec = VideoCodec.AVC,
                targetQualityCodecs = listOf(VideoCodec.AVC, VideoCodec.HEVC),
            )

        assertThat(notice).isEqualTo("当前设备不支持 AVC/H.264，已切换到 HEVC/H.265")
    }

    @Test
    fun `decodeFallbackNotice reports both quality and codec downgrade`() {
        val notice =
            decodeFallbackNotice(
                requestedQualityId = Resolution.R4K.code,
                selected = PlaybackCandidate(Resolution.R1080P.code, VideoCodec.AVC),
                preferredCodec = VideoCodec.HEVC,
                targetQualityCodecs = listOf(VideoCodec.AVC, VideoCodec.HEVC),
            )

        assertThat(notice).isEqualTo("当前设备不支持 4K · HEVC/H.265，已切换到 1080P · AVC/H.264")
    }

    @Test
    fun `decodeFallbackNotice stays silent when preferred codec absent on server`() {
        // 偏好 HEVC 但该画质只有 AVC：服务端缺档，不算设备限制
        val notice =
            decodeFallbackNotice(
                requestedQualityId = Resolution.R1080P.code,
                selected = PlaybackCandidate(Resolution.R1080P.code, VideoCodec.AVC),
                preferredCodec = VideoCodec.HEVC,
                targetQualityCodecs = listOf(VideoCodec.AVC),
            )

        assertThat(notice).isNull()
    }

    @Test
    fun `decodeFallbackNotice stays silent when quality upgraded instead of lowered`() {
        // 目标 720P 但服务端只有更高画质：属于服务端缺档，不提示
        val notice =
            decodeFallbackNotice(
                requestedQualityId = Resolution.R720P.code,
                selected = PlaybackCandidate(Resolution.R1080P.code, VideoCodec.AVC),
                preferredCodec = VideoCodec.AVC,
                targetQualityCodecs = listOf(VideoCodec.AVC),
            )

        assertThat(notice).isNull()
    }

    @Test
    fun `decodeFallbackNotice stays silent when capability rejects every profile`() {
        // selected == null 表示能力判定无可用组合，交由运行时回退提示
        val notice =
            decodeFallbackNotice(
                requestedQualityId = Resolution.R4K.code,
                selected = null,
                preferredCodec = VideoCodec.AVC,
                targetQualityCodecs = listOf(VideoCodec.AVC),
            )

        assertThat(notice).isNull()
    }

    @Test
    fun `loadPlaybackConfig toasts when device cannot decode requested quality`() =
        runTest(testDispatcher) {
            every { Prefs.defaultQuality } returns Resolution.R4K
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } returns
                PlayData(
                    dashVideos =
                        listOf(
                            dashVideo(Resolution.R4K.code, 7, "avc1.640034", 2160, 3840),
                            dashVideo(Resolution.R1080P.code, 7, "avc1.640028"),
                        ),
                    dashAudios = emptyList(),
                )
            // 本机只能解到 1080P
            every { videoCapabilityProvider.isDecodable(match { it.height > 1080 }) } returns false

            viewModel.uiEffect.test {
                loadPlaybackConfigForTest(aid = 1L, cid = 2L)
                advanceUntilIdle()

                val effect = awaitItem()
                assertThat(effect).isInstanceOf(PlayerUiEffect.ShowToast::class.java)
                assertThat((effect as PlayerUiEffect.ShowToast).message)
                    .isEqualTo("当前设备不支持 4K，已切换到 1080P")
            }

            assertThat(viewModel.uiState.value.mediaProfileState.qualityId)
                .isEqualTo(Resolution.R1080P.code)
        }

    @Test
    fun `loadPlaybackConfig does not toast when server lacks requested quality and codec`() =
        runTest(testDispatcher) {
            every { Prefs.defaultQuality } returns Resolution.R4K
            every { Prefs.defaultVideoCodec } returns VideoCodec.HEVC
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } returns
                PlayData(
                    dashVideos = listOf(dashVideo(Resolution.R1080P.code, 7, "avc1.640028")),
                    dashAudios = emptyList(),
                )

            viewModel.uiEffect.test {
                loadPlaybackConfigForTest(aid = 1L, cid = 2L)
                advanceUntilIdle()

                expectNoEvents()
            }

            assertThat(viewModel.uiState.value.mediaProfileState.qualityId)
                .isEqualTo(Resolution.R1080P.code)
            assertThat(viewModel.uiState.value.mediaProfileState.videoCodec).isEqualTo(VideoCodec.AVC)
        }

    // ── loadVideoDetail cid tests ────────────────────────────

    private fun fakeVideoDetail(
        cid: Long,
        pages: List<VideoPage> = emptyList(),
    ): VideoDetail {
        val detail = mockk<VideoDetail>()
        every { detail.aid } returns 10L
        every { detail.cid } returns cid
        every { detail.title } returns "详情标题"
        every { detail.author } returns Author(mid = 42L, name = "UP", face = "face")
        // 普通视频：不重定向到番剧分集
        every { detail.redirectToEp } returns false
        every { detail.epid } returns null
        every { detail.pages } returns pages
        every { detail.viewPoints } returns emptyList()
        return detail
    }

    @Test
    fun `loadVideoDetail preserves clicked part cid`() =
        runPlayerTest {
            // 回归：点击指定分P进入播放器时，详情接口返回的默认分P cid（第一个分P）
            // 不得覆盖传入的 cid，否则播放的不是所选分P
            every { videoInfoRepository.videoDetail } returns MutableStateFlow(fakeVideoDetail(cid = 111L))
            initSession(aid = 10, cid = 333L)

            viewModel.loadVideoDetail(aid = 10)
            runCurrent()

            val state = viewModel.uiState.value
            assertThat(state.cid).isEqualTo(333L)
            assertThat(state.authorMid).isEqualTo(42L)
            viewModel.viewModelScope.cancel()
        }

    @Test
    fun `loadVideoDetail fills default cid when entry cid is zero`() =
        runPlayerTest {
            // 直进播放器（route.cid = 0）时用详情返回的默认分P补齐
            every { videoInfoRepository.videoDetail } returns MutableStateFlow(fakeVideoDetail(cid = 111L))
            initSession(aid = 10, cid = 0L)

            viewModel.loadVideoDetail(aid = 10)
            runCurrent()

            assertThat(viewModel.uiState.value.cid).isEqualTo(111L)
            viewModel.viewModelScope.cancel()
        }

    @Test
    fun `loadVideoDetail without cid adopts history cid and applies lastPlayed`() =
        runPlayerTest {
            // 与 BV 直进逻辑一致：未指定分P时采用历史分P并断点续播
            every { videoInfoRepository.videoDetail } returns MutableStateFlow(fakeVideoDetail(cid = 111L))
            every { videoInfoRepository.videoSharedState } returns
                MutableStateFlow(VideoSharedState(aid = 10, lastPlayedCid = 333L, lastPlayedTime = 120))
            initSession(aid = 10, cid = 0L)

            viewModel.loadVideoDetail(aid = 10)
            runCurrent()

            val state = viewModel.uiState.value
            assertThat(state.cid).isEqualTo(333L)
            assertThat(state.lastPlayed).isEqualTo(120)
            viewModel.viewModelScope.cancel()
        }

    @Test
    fun `loadVideoDetail with clicked cid ignores other part history`() =
        runPlayerTest {
            // 指定了分P（222）时不得被历史分P（333）覆盖，也不应用其进度
            every { videoInfoRepository.videoDetail } returns MutableStateFlow(fakeVideoDetail(cid = 111L))
            every { videoInfoRepository.videoSharedState } returns
                MutableStateFlow(VideoSharedState(aid = 10, lastPlayedCid = 333L, lastPlayedTime = 120))
            initSession(aid = 10, cid = 222L)

            viewModel.loadVideoDetail(aid = 10)
            runCurrent()

            val state = viewModel.uiState.value
            assertThat(state.cid).isEqualTo(222L)
            assertThat(state.lastPlayed).isEqualTo(0)
            viewModel.viewModelScope.cancel()
        }

    // ── 起播链路：取流不等详情 ─────────────────────────────────

    @Test
    fun `loadVideoDetail reuses a fresh detail instead of requesting it again`() =
        runPlayerTest {
            // 从详情页点「播放」：几秒前刚取过同一个视频的详情，不必再等一个网络往返
            every { videoInfoRepository.isDetailFresh(eq(10L), any()) } returns true
            every { videoInfoRepository.videoDetail } returns MutableStateFlow(fakeVideoDetail(cid = 111L))
            initSession(aid = 10, cid = 333L)

            viewModel.loadVideoDetail(aid = 10)
            runCurrent()

            coVerify(exactly = 0) { videoInfoRepository.loadVideoDetail(any(), any(), any()) }
            assertThat(viewModel.uiState.value.authorMid).isEqualTo(42L)
        }

    @Test
    fun `loadVideoDetail requests the detail again once it is no longer fresh`() =
        runPlayerTest {
            every { videoInfoRepository.isDetailFresh(eq(10L), any()) } returns false
            initSession(aid = 10, cid = 333L)

            viewModel.loadVideoDetail(aid = 10)
            runCurrent()

            coVerify(exactly = 1) { videoInfoRepository.loadVideoDetail(10L, BiliApiType.Web, "") }
        }

    @Test
    fun `loadVideoDetail ignores a detail and history left over from another video`() =
        runPlayerTest {
            // 新视频的详情没取到时，共享仓库里留着的是上一个视频的
            every { videoInfoRepository.videoDetail } returns MutableStateFlow(fakeVideoDetail(cid = 111L))
            every { videoInfoRepository.videoSharedState } returns
                MutableStateFlow(VideoSharedState(aid = 10L, lastPlayedCid = 333L, lastPlayedTime = 120))
            initSession(aid = 20L, cid = 0L)

            viewModel.loadVideoDetail(aid = 20L)
            runCurrent()

            val state = viewModel.uiState.value
            assertThat(state.cid).isEqualTo(0L)
            assertThat(state.lastPlayed).isEqualTo(0)
            // 作者仍是路由带来的那个（initSession 传的是 1），没被上一个视频的 UP（42）顶掉
            assertThat(state.authorMid).isEqualTo(1L)
        }

    @Test
    fun `loadVideoDetail drops its result when another video was switched to meanwhile`() =
        runPlayerTest {
            // 详情在路上时切走了：它的分集 ID 不能记到新视频上，也不能为它重取
            every { videoInfoRepository.videoDetail } returns
                MutableStateFlow(detailRedirectingToEpisode(epid = 5127858))
            initSession(aid = 10L, cid = 111L)
            coEvery { videoInfoRepository.loadVideoDetail(10L, any(), any()) } coAnswers {
                updateUiState { it.copy(aid = 20L, cid = 222L) }
            }

            viewModel.loadVideoDetail(aid = 10L, playbackAlreadyRequested = true)
            runCurrent()

            assertThat(viewModel.uiState.value.cid).isEqualTo(222L)
            assertThat(viewModel.uiState.value.epid).isNull()
            coVerify(exactly = 0) { videoPlayRepository.getPgcPlayData(any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun `loadVideoDetail does not request the stream on its own`() =
        runPlayerTest {
            setVideoPlayer(mockPlayer)
            every { videoInfoRepository.videoDetail } returns MutableStateFlow(fakeVideoDetail(cid = 111L))
            initSession(aid = 10L, cid = 0L)

            viewModel.loadVideoDetail(aid = 10L)
            runCurrent()

            assertThat(viewModel.uiState.value.cid).isEqualTo(111L)
            coVerify(exactly = 0) { videoPlayRepository.getPlayData(any(), any(), any()) }
        }

    @Test
    fun `loadVideoDetail requests the stream again when the detail supplies the missing part`() =
        runPlayerTest {
            // 列表项不带分 P（cid 为 0）时取流必然失败：详情回来补上分 P 后要重新取
            setVideoPlayer(mockPlayer)
            stubApiSpecificStreams()
            every { videoInfoRepository.videoDetail } returns MutableStateFlow(fakeVideoDetail(cid = 111L))
            var playUrlCalls = 0
            every { mockPlayer.playUrl(any(), any()) } answers {
                playUrlCalls++
                null
            }
            initSession(aid = 10L, cid = 0L)

            viewModel.loadVideoDetail(aid = 10L, playbackAlreadyRequested = true)
            // 重新取流跑在 IO 线程上：等它切回主线程、真正起了播
            awaitOnMain { playUrlCalls == 1 }

            coVerify(exactly = 1) {
                videoPlayRepository.getPlayData(
                    aid = 10L,
                    cid = 111L,
                    preferApiType = any(),
                )
            }
            verify { mockPlayer.playUrl("https://example.com/80-7.m4s", "https://example.com/audio-30280.m4s") }
        }

    @Test
    fun `history arriving before the first frame is applied when playback starts`() =
        runPlayerTest {
            setVideoPlayer(mockPlayer)
            initSession(aid = 10L, cid = 333L)
            currentDetailIs(fakeVideoDetail(cid = 111L))
            every { videoInfoRepository.videoSharedState } returns
                MutableStateFlow(VideoSharedState(aid = 10L, lastPlayedCid = 333L, lastPlayedTime = 300))

            viewModel.loadVideoDetail(aid = 10L)
            assertThat(viewModel.uiState.value.lastPlayed).isEqualTo(300)

            getVideoPlayerListener().onPlay()

            verify { mockPlayer.seekTo(300_000L) }
            assertThat(viewModel.uiState.value.lastPlayed).isEqualTo(0)
        }

    @Test
    fun `history arriving after the first frame still resumes playback`() =
        runPlayerTest {
            // 取流不等详情：历史进度可能在画面出来之后才到，不补的话这类视频永远从头播
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 2000L
            initSession(aid = 10L, cid = 333L)
            getVideoPlayerListener().onPlay()
            currentDetailIs(fakeVideoDetail(cid = 111L))
            every { videoInfoRepository.videoSharedState } returns
                MutableStateFlow(VideoSharedState(aid = 10L, lastPlayedCid = 333L, lastPlayedTime = 300))

            viewModel.loadVideoDetail(aid = 10L)
            runCurrent()

            verify { mockPlayer.seekTo(300_000L) }
            assertThat(viewModel.uiState.value.lastPlayed).isEqualTo(0)
            assertThat(viewModel.uiState.value.showBackToStart).isTrue()
        }

    @Test
    fun `history arriving long after the first frame does not jump back`() =
        runPlayerTest {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 30_000L
            initSession(aid = 10L, cid = 333L)
            getVideoPlayerListener().onPlay()
            currentDetailIs(fakeVideoDetail(cid = 111L))
            every { videoInfoRepository.videoSharedState } returns
                MutableStateFlow(VideoSharedState(aid = 10L, lastPlayedCid = 333L, lastPlayedTime = 300))

            viewModel.loadVideoDetail(aid = 10L)
            runCurrent()

            verify(exactly = 0) { mockPlayer.seekTo(any()) }
            assertThat(viewModel.uiState.value.lastPlayed).isEqualTo(0)
        }

    @Test
    fun `startVideoDetailLoad cancels the load still in flight`() =
        runPlayerTest {
            val firstLoad = CompletableDeferred<Unit>()
            coEvery { videoInfoRepository.loadVideoDetail(eq(10L), any(), any()) } coAnswers { firstLoad.await() }
            coEvery { videoInfoRepository.loadVideoDetail(eq(20L), any(), any()) } coAnswers { }

            val first = viewModel.startVideoDetailLoad(aid = 10L, playbackAlreadyRequested = true)
            runCurrent()
            val second = viewModel.startVideoDetailLoad(aid = 20L, playbackAlreadyRequested = true)
            runCurrent()

            assertThat(first.isCancelled).isTrue()
            assertThat(second.await().isSuccess).isTrue()
        }

    @Test
    fun `a failed detail load completes as a failed result instead of throwing`() =
        runPlayerTest {
            // 详情加载失败只影响历史进度与选集列表；等它的界面不能因此卡住
            initSession(aid = 10L, cid = 333L)
            coEvery { videoInfoRepository.loadVideoDetail(eq(10L), any(), any()) } throws IOException("timeout")

            val result = viewModel.startVideoDetailLoad(aid = 10L, playbackAlreadyRequested = true).await()

            assertThat(result.isFailure).isTrue()
        }

    @Test
    fun `loadVideoDetail applies lastPlayed when clicked cid equals history cid`() =
        runPlayerTest {
            every { videoInfoRepository.videoDetail } returns MutableStateFlow(fakeVideoDetail(cid = 111L))
            every { videoInfoRepository.videoSharedState } returns
                MutableStateFlow(VideoSharedState(aid = 10, lastPlayedCid = 222L, lastPlayedTime = 90))
            initSession(aid = 10, cid = 222L)

            viewModel.loadVideoDetail(aid = 10)
            runCurrent()

            val state = viewModel.uiState.value
            assertThat(state.cid).isEqualTo(222L)
            assertThat(state.lastPlayed).isEqualTo(90)
            viewModel.viewModelScope.cancel()
        }

    @Test
    fun `loadVideoDetail ignores history belonging to another aid`() =
        runPlayerTest {
            every { videoInfoRepository.videoDetail } returns MutableStateFlow(fakeVideoDetail(cid = 111L))
            every { videoInfoRepository.videoSharedState } returns
                MutableStateFlow(VideoSharedState(aid = 999, lastPlayedCid = 333L, lastPlayedTime = 120))
            initSession(aid = 10, cid = 0L)

            viewModel.loadVideoDetail(aid = 10)
            runCurrent()

            val state = viewModel.uiState.value
            assertThat(state.cid).isEqualTo(111L)
            assertThat(state.lastPlayed).isEqualTo(0)
            viewModel.viewModelScope.cancel()
        }

    // ── 智能修复流（qn=100）──────────────────────────────────────

    /** 智能修复流：只有 AVC，720P，qn 固定为 100。 */
    private val remasterTrack =
        DashVideo(
            quality = 100,
            baseUrl = "https://example.com/remaster-7.m4s",
            bandwidth = 1_500_000,
            codecId = 7,
            width = 1280,
            height = 720,
            frameRate = "30",
            backUrl = emptyList(),
            codecs = "avc1.64001F",
        )

    /** 一条 720P 修复流 + 一条 720P 普通流。 */
    private fun remasterPlayData() =
        PlayData(
            dashVideos = listOf(remasterTrack, dashVideo(64, 7, "avc1.64001F", 1280, 720)),
            dashAudios = listOf(dashAudio(30280)),
        )

    @Test
    fun `loadPlaybackConfig lists remaster in the quality menu without selecting it`() =
        runTest(testDispatcher) {
            every { Prefs.preferRemaster } returns false
            // 默认分辨率高于所有普通档位：修复流（qn=100）要是混进候选，会被当成「不超过默认值的最高档」选中
            every { Prefs.defaultQuality } returns Resolution.R1080PPlus
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } returns
                PlayData(
                    dashVideos = listOf(remasterTrack, dashVideo(80, 7, "avc1.64001F", 1920, 1080)),
                    dashAudios = listOf(dashAudio(30280)),
                )

            viewModel.uiEffect.test {
                loadPlaybackConfigForTest(aid = 1L, cid = 2L)
                advanceUntilIdle()

                // 没有降档，就不该提示「当前设备不支持 智能修复」
                expectNoEvents()
            }

            val state = viewModel.uiState.value
            // 修复流作为独立档位列出；用户没开「优先智能修复」时仍按默认分辨率选普通流
            assertThat(state.availableQuality.keys).containsExactly(100, 80)
            assertThat(state.availableQuality[100]).isEqualTo("智能修复")
            assertThat(state.mediaProfileState.qualityId).isEqualTo(80)
        }

    @Test
    fun `loadPlaybackConfig prefers the remaster stream when the user opted in`() =
        runTest(testDispatcher) {
            every { Prefs.preferRemaster } returns true
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } returns remasterPlayData()

            loadPlaybackConfigForTest(aid = 1L, cid = 2L)
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.mediaProfileState.qualityId).isEqualTo(100)
            assertThat(viewModel.uiState.value.availableVideoCodec).containsExactly(VideoCodec.AVC)
        }

    @Test
    fun `loadPlaybackConfig keeps the regular stream when remaster exceeds the default quality`() =
        runTest(testDispatcher) {
            every { Prefs.preferRemaster } returns true
            every { Prefs.defaultQuality } returns Resolution.R480P
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } returns remasterPlayData()

            loadPlaybackConfigForTest(aid = 1L, cid = 2L)
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.mediaProfileState.qualityId).isEqualTo(64)
        }

    @Test
    fun `loadPlaybackConfig does not fall back onto remaster when a regular quality is undecodable`() =
        runTest(testDispatcher) {
            // 回归：qn 100 落在 1080P 与 1080P+ 之间。默认 4K、1080P60 本机解不了时，
            // 「不高于目标的最高档」的下一档就是它——修复流不能被当成普通档位顶上去
            every { Prefs.defaultQuality } returns Resolution.R4K
            every { Prefs.preferRemaster } returns false
            every { videoCapabilityProvider.isDecodable(match { it.codec == VideoCodec.HEVC }) } returns false
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } returns
                PlayData(
                    dashVideos =
                        listOf(
                            remasterTrack,
                            dashVideo(116, 12, "hev1.1.6.L120.90"),
                            dashVideo(80, 7, "avc1.640028"),
                        ),
                    dashAudios = emptyList(),
                )

            loadPlaybackConfigForTest(aid = 1L, cid = 2L)
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.mediaProfileState.qualityId).isEqualTo(80)
        }

    @Test
    fun `updateMediaProfile switching to remaster plays its url with a codec it actually has`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 0L
            setPlayData(
                PlayData(
                    dashVideos = listOf(remasterTrack, dashVideo(80, 12, "hev1.1.6.L150.90")),
                    dashAudios = listOf(dashAudio(30280)),
                ),
            )
            updateUiState {
                it.copy(
                    mediaProfileState =
                        MediaProfileState(
                            qualityId = 80,
                            videoCodec = VideoCodec.HEVC,
                            audio = Audio.A192K,
                        ),
                )
            }

            viewModel.updateMediaProfile(MediaProfileSettingAction.SetQuality(100))
            advanceUntilIdle()

            // 修复流只有 AVC：编码跟着换，状态里不能记着一个实际没在播的 HEVC
            assertThat(viewModel.uiState.value.mediaProfileState.videoCodec).isEqualTo(VideoCodec.AVC)
            verify { mockPlayer.playUrl(match { it.contains("remaster-7") }, any()) }
        }

    @Test
    fun `updateMediaProfile never falls back from a regular quality onto the remaster stream`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 0L
            // 只有修复流，而用户选的是普通档位：解析必须失败，而不是按 qn 排序偷偷播修复流
            setPlayData(PlayData(dashVideos = listOf(remasterTrack), dashAudios = emptyList()))
            updateUiState {
                it.copy(
                    mediaProfileState =
                        MediaProfileState(
                            qualityId = 80,
                            videoCodec = VideoCodec.AVC,
                            audio = Audio.A192K,
                        ),
                )
            }

            viewModel.updateMediaProfile(MediaProfileSettingAction.SetQuality(64))
            advanceUntilIdle()

            verify(exactly = 0) { mockPlayer.playUrl(any(), any()) }
            assertThat(viewModel.uiState.value.playerState).isInstanceOf(PlayerState.Error::class.java)
        }

    @Test
    fun `onVideoDecodeUnsupported falls back from remaster to a regular quality`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 1000L
            setPlayData(remasterPlayData())
            updateUiState {
                it.copy(
                    mediaProfileState =
                        MediaProfileState(
                            qualityId = 100,
                            videoCodec = VideoCodec.AVC,
                            audio = Audio.A192K,
                        ),
                )
            }

            getVideoPlayerListener().onVideoDecodeUnsupported()
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.mediaProfileState.qualityId).isEqualTo(64)
            verify { mockPlayer.playUrl(match { it.contains("64-7") }, any()) }
        }

    // ── 端侧画质增强 ────────────────────────────────────────────

    /**
     * 等离开主线程的工作切回来。
     *
     * 首次加载已经换成测试调度器（见 [setUp]），它跑一步、切回主线程跑一步，都在 [runCurrent] 里完成：
     * 这里先跑一遍队列，条件通常当场成立。仍然在真实 IO 线程上的工作（如 [PlayerViewModel.detachPlayer]
     * 的收尾）才会走到轮询：隔一小会儿跑一遍主线程队列，直到 [done] 成立；超过 10 秒放弃，交给后面的断言报错。
     *
     * 等真实线程时 [done] 要写成后面断言的那件事（如 `playUrl` 已经调用），不要写它之前的中间状态：
     * IO 线程写完状态、把后半段排到主线程上，这两步之间有空隙，状态一成立就返回的话后半段可能还排在队列里
     * （AGENTS.md §11.5.18）。条件成立前后各跑一遍主线程队列，只是把这个窗口压到最小，关不掉。
     */
    private suspend fun TestScope.awaitOnMain(done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (true) {
            runCurrent()
            if (done()) break
            if (System.currentTimeMillis() >= deadline) return
            withContext(Dispatchers.Default) { delay(20) }
        }
        runCurrent()
    }

    /** 让 ViewModel 解析一次 [track] 的播放地址；增强配置就是在这一步下发给播放器的。 */
    private fun prepareEnhancePlayback(track: DashVideo) {
        setVideoPlayer(mockPlayer)
        every { mockPlayer.currentPosition } returns 0L
        setPlayData(PlayData(dashVideos = listOf(track), dashAudios = listOf(dashAudio(30280))))
        updateUiState {
            it.copy(
                mediaProfileState =
                    MediaProfileState(
                        qualityId = 116,
                        videoCodec = VideoCodec.AVC,
                        audio = Audio.A192K,
                    ),
            )
        }
        viewModel.updateMediaProfile(MediaProfileSettingAction.SetQuality(track.quality))
    }

    @Test
    fun `enhancement stays off by default`() =
        runTest(testDispatcher) {
            every { Prefs.videoEnhanceMode } returns VideoEnhanceMode.Off
            prepareEnhancePlayback(dashVideo(32, 7, "avc1.64001D", 854, 480))
            advanceUntilIdle()

            verify { mockPlayer.setVideoEnhance(null) }
        }

    @Test
    fun `auto mode enhances a low-resolution video and asks for upscaling only`() =
        runTest(testDispatcher) {
            every { Prefs.videoEnhanceMode } returns VideoEnhanceMode.Auto
            prepareEnhancePlayback(dashVideo(32, 7, "avc1.64001D", 854, 480))
            advanceUntilIdle()

            verify { mockPlayer.setVideoEnhance(match { it != null && it.requireUpscale }) }
        }

    @Test
    fun `always-on mode enhances without requiring upscaling`() =
        runTest(testDispatcher) {
            every { Prefs.videoEnhanceMode } returns VideoEnhanceMode.On
            prepareEnhancePlayback(dashVideo(80, 7, "avc1.640028", 1920, 1080))
            advanceUntilIdle()

            verify { mockPlayer.setVideoEnhance(match { it != null && !it.requireUpscale }) }
        }

    @Test
    fun `enhancement is never requested for 10-bit or Dolby Vision tracks`() =
        runTest(testDispatcher) {
            every { Prefs.videoEnhanceMode } returns VideoEnhanceMode.On
            prepareEnhancePlayback(dashVideo(64, 12, "hev1.2.4.L153.B0", 1280, 720))
            advanceUntilIdle()
            prepareEnhancePlayback(dashVideo(126, 0, "dvh1.05.01", 1920, 1080))
            advanceUntilIdle()

            verify(exactly = 2) { mockPlayer.setVideoEnhance(null) }
        }

    @Test
    fun `a GPU pipeline failure is reported to the user`() =
        runTest(testDispatcher) {
            viewModel.uiEffect.test {
                getVideoPlayerListener().onVideoEnhanceStateChanged(VideoEnhanceState.Failed)
                advanceUntilIdle()

                val effect = awaitItem()
                assertThat(effect).isInstanceOf(PlayerUiEffect.ShowToast::class.java)
                assertThat((effect as PlayerUiEffect.ShowToast).message).isEqualTo("画质增强在本机无法运行，已恢复为直接输出")
            }

            assertThat(viewModel.uiState.value.videoEnhanceState).isEqualTo(VideoEnhanceState.Failed)
        }

    @Test
    fun `enhancement turning active is silent`() =
        runTest(testDispatcher) {
            viewModel.uiEffect.test {
                getVideoPlayerListener().onVideoEnhanceStateChanged(VideoEnhanceState.Active)
                advanceUntilIdle()

                expectNoEvents()
            }

            assertThat(viewModel.uiState.value.videoEnhanceState).isEqualTo(VideoEnhanceState.Active)
        }

    @Test
    fun `enhancement options reach the player on the main thread when a video is first loaded`() =
        runTest(testDispatcher) {
            every { Prefs.videoEnhanceMode } returns VideoEnhanceMode.On
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 0L
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } returns
                PlayData(
                    dashVideos = listOf(dashVideo(32, 7, "avc1.64001D", 854, 480)),
                    dashAudios = listOf(dashAudio(30280)),
                )
            updateUiState { it.copy(aid = 1L, cid = 2L) }
            val callingThreads = mutableListOf<Thread>()
            every { mockPlayer.setVideoEnhance(any()) } answers {
                callingThreads += Thread.currentThread()
            }

            viewModel.loadVideoWithResources()
            awaitOnMain { callingThreads.isNotEmpty() }

            // 首次加载时地址解析跑在 IO 线程上，ExoPlayer 却只允许在主线程访问。
            // 测试里主线程的任务由测试调度器在当前线程执行，所以调用必须发生在测试线程上
            // （比对线程对象而不是线程名：协程调试信息会给同一个线程挂上不同的名字）
            assertWithMessage("playerState=${viewModel.uiState.value.playerState}")
                .that(callingThreads)
                .containsExactly(Thread.currentThread())
            verifyOrder {
                mockPlayer.setVideoEnhance(match { it != null })
                mockPlayer.playUrl(any(), any())
                mockPlayer.prepare()
            }
        }

    @Test
    fun `switching CDN keeps the enhancement options of the current track`() =
        runTest(testDispatcher) {
            every { Prefs.videoEnhanceMode } returns VideoEnhanceMode.On
            prepareEnhancePlayback(
                dashVideo(32, 7, "avc1.64001D", 854, 480).copy(backUrl = listOf("https://example.com/32-7-back.m4s")),
            )
            advanceUntilIdle()
            // 换线只在开启自动选源时才做；地址解析时它是关着的，所以候选保持原顺序
            every { Prefs.autoSelectCdn } returns true
            clearMocks(mockPlayer, answers = false, recordedCalls = true)

            getVideoPlayerListener().onError(IOException("source error"))
            advanceUntilIdle()

            verifyOrder {
                mockPlayer.setVideoEnhance(match { it != null })
                mockPlayer.playUrl("https://example.com/32-7-back.m4s", any())
            }
        }

    // ── 拉流请求头 ──────────────────────────────────────────────

    private val webMediaHeaders =
        mapOf(MediaRequestHeaders.REFERER_HEADER to PlayerConstants.WEB_REFERER)

    /** 用由 [signedBy] 签发的播放数据起播。 */
    private fun playWithUrlSignedBy(signedBy: BiliApiType) {
        setVideoPlayer(mockPlayer)
        every { mockPlayer.currentPosition } returns 0L
        setPlayData(
            PlayData(
                dashVideos = listOf(dashVideo(80, 7, "avc1.640028", 1920, 1080)),
                dashAudios = listOf(dashAudio(30280)),
                urlSignedBy = signedBy,
            ),
        )
        wantPlayback()

        viewModel.executePlayback(
            PlayerViewModel.MediaUrls("https://cdn.example/v.m4s", null, videoEnhance = null),
        )
    }

    @Test
    fun `web-signed urls are played with the bilibili referer`() =
        runTest(testDispatcher) {
            // App 接口模式下遇到 DRM 番剧会借用 Web 接口取流：设置是 App，地址却是 Web 签发的。
            // Web 签发的地址不带 Referer 会 403
            every { Prefs.apiType } returns DataApiType.App

            playWithUrlSignedBy(BiliApiType.Web)

            verify { mockPlayer.setHeader(webMediaHeaders) }
            verifyOrder {
                mockPlayer.setHeader(webMediaHeaders)
                mockPlayer.playUrl(any(), any())
            }
        }

    @Test
    fun `app-signed urls are played without a referer`() =
        runTest(testDispatcher) {
            // App 签发的地址带了 Referer 反而会 403
            every { Prefs.apiType } returns DataApiType.Web

            playWithUrlSignedBy(BiliApiType.App)

            verify { mockPlayer.setHeader(emptyMap()) }
        }

    @Test
    fun `media headers follow the preferred api before play data arrives`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 0L
            wantPlayback()
            val mediaUrls = PlayerViewModel.MediaUrls("https://cdn.example/v.m4s", null, videoEnhance = null)

            every { Prefs.apiType } returns DataApiType.Web
            viewModel.executePlayback(mediaUrls)
            verify { mockPlayer.setHeader(webMediaHeaders) }

            clearMocks(mockPlayer, answers = false, recordedCalls = true)
            every { Prefs.apiType } returns DataApiType.App
            viewModel.executePlayback(mediaUrls)
            verify { mockPlayer.setHeader(emptyMap()) }
        }

    @Test
    fun `replaying a stream re-applies the headers of its signer`() =
        runTest(testDispatcher) {
            // 切档会重新取流：换档后下发给播放器的请求头必须跟着当前地址的签发接口走
            every { Prefs.apiType } returns DataApiType.App
            prepareEnhancePlayback(dashVideo(32, 7, "avc1.64001D", 854, 480))
            advanceUntilIdle()

            verifyOrder {
                mockPlayer.setHeader(webMediaHeaders)
                mockPlayer.playUrl(any(), any())
            }
        }

    // ── 取流接口的选择 ──────────────────────────────────────────

    /** 让两个接口返回可区分的流：番剧接口给 1080P+，普通视频接口给 1080P。 */
    private fun stubApiSpecificStreams() {
        coEvery { videoPlayRepository.getPgcPlayData(any(), any(), any(), any(), any(), any()) } returns
            PlayData(
                dashVideos = listOf(dashVideo(112, 7, "avc1.640028", 1920, 1080)),
                dashAudios = listOf(dashAudio(30280)),
            )
        coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } returns
            PlayData(
                dashVideos = listOf(dashVideo(80, 7, "avc1.640028", 1920, 1080)),
                dashAudios = listOf(dashAudio(30280)),
            )
    }

    /** 加载一次 [epid] 对应的视频并等取流返回；番剧接口给 1080P+，普通视频接口给 1080P。 */
    private suspend fun TestScope.loadVideo(epid: Int?) {
        setVideoPlayer(mockPlayer)
        every { mockPlayer.currentPosition } returns 0L
        stubApiSpecificStreams()
        updateUiState { it.copy(aid = 1L, cid = 2L, epid = epid) }

        viewModel.loadVideoWithResources()
        awaitOnMain {
            viewModel.uiState.value.availableQuality
                .isNotEmpty()
        }
    }

    @Test
    fun `bangumi episodes get their streams from the pgc api`() =
        runTest(testDispatcher) {
            // 普通视频接口对 DRM 番剧不提供流（Web 返回 -404，App 只到 720P），必须走番剧接口
            loadVideo(epid = 469110)

            coVerify(exactly = 1) {
                videoPlayRepository.getPgcPlayData(
                    aid = 1L,
                    cid = 2L,
                    epid = 469110,
                    preferCodec = any(),
                    preferApiType = BiliApiType.Web,
                    requestRemaster = true,
                )
            }
            coVerify(exactly = 0) { videoPlayRepository.getPlayData(any(), any(), any()) }
        }

    @Test
    fun `ugc videos keep using the video api`() =
        runPlayerTest {
            loadVideo(epid = null)

            coVerify(exactly = 1) {
                videoPlayRepository.getPlayData(
                    aid = 1L,
                    cid = 2L,
                    preferApiType = BiliApiType.Web,
                )
            }
            coVerify(exactly = 0) { videoPlayRepository.getPgcPlayData(any(), any(), any(), any(), any(), any()) }
        }

    // ── 番剧分集的分集 ID ───────────────────────────────────────

    /** 一个重定向到番剧分集 [epid] 的视频详情（aid = 10）。 */
    private fun detailRedirectingToEpisode(epid: Int?): VideoDetail {
        val detail = fakeVideoDetail(cid = 111L)
        every { detail.aid } returns 10L
        every { detail.redirectToEp } returns true
        every { detail.epid } returns epid
        return detail
    }

    /**
     * 让仓库在 [gate] 完成之后才交出 [detail]（首帧出来之后详情才到的场景）。
     *
     * @param onArrive 详情交出的同时要做的其它事（如同时写入历史进度）
     */
    private fun detailArrivesAfter(
        gate: CompletableDeferred<Unit>,
        detail: VideoDetail,
        onArrive: () -> Unit = {},
    ) {
        val detailFlow = MutableStateFlow<VideoDetail?>(null)
        every { videoInfoRepository.videoDetail } returns detailFlow
        coEvery { videoInfoRepository.loadVideoDetail(eq(10L), any(), any()) } coAnswers {
            gate.await()
            detailFlow.value = detail
            onArrive()
        }
    }

    /** 让仓库里现成的视频详情是 [detail]。 */
    private fun currentDetailIs(detail: VideoDetail?) {
        every { videoInfoRepository.videoDetail } returns MutableStateFlow(detail)
    }

    /** 让仓库在 `loadVideoDetail` 返回之后才有 [detail]（播放器内切集时不等详情）。 */
    private fun detailArrivesWithLoad(detail: VideoDetail) {
        val detailFlow = MutableStateFlow<VideoDetail?>(null)
        every { videoInfoRepository.videoDetail } returns detailFlow
        coEvery { videoInfoRepository.loadVideoDetail(any(), any(), any()) } coAnswers {
            detailFlow.value = detail
        }
    }

    /**
     * 进会话、加载一次详情并返回播放状态里的分集 ID。
     *
     * [initSession] 会启动时钟、在线人数这类周期任务，断言失败时也必须取消 `viewModelScope`，
     * 否则 `runTest` 收尾时会沿着虚拟时间无限推进。
     */
    private suspend fun TestScope.epidAfterLoadingDetail(epidFromRoute: Int? = null): Int? {
        initSession(aid = 10, cid = 111L)
        epidFromRoute?.let { routeEpid -> updateUiState { it.copy(epid = routeEpid) } }
        return try {
            viewModel.loadVideoDetail(aid = 10)
            runCurrent()
            viewModel.uiState.value.epid
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `loadVideoDetail adopts the episode id of a detail redirecting to a bangumi episode`() =
        runTest(testDispatcher) {
            // 经视频详情页、搜索、历史打开的番剧分集，路由里没有分集 ID；详情的 redirect_url 里有。
            // 补上之后取流才会走番剧接口，否则 DRM 番剧在普通视频接口上拿不到流
            currentDetailIs(detailRedirectingToEpisode(epid = 5127858))

            assertThat(epidAfterLoadingDetail()).isEqualTo(5127858)
        }

    @Test
    fun `loadVideoDetail keeps the episode id given by the route`() =
        runTest(testDispatcher) {
            currentDetailIs(detailRedirectingToEpisode(epid = 5127858))

            assertThat(epidAfterLoadingDetail(epidFromRoute = 7)).isEqualTo(7)
        }

    @Test
    fun `loadVideoDetail leaves the episode id unset for a plain video`() =
        runTest(testDispatcher) {
            currentDetailIs(fakeVideoDetail(cid = 111L))

            assertThat(epidAfterLoadingDetail()).isNull()
        }

    @Test
    fun `loadVideoDetail ignores the episode id of a detail that does not redirect`() =
        runTest(testDispatcher) {
            // 分集 ID 只在详情确实重定向到番剧页时才算数
            val detail = fakeVideoDetail(cid = 111L)
            every { detail.epid } returns 5127858
            currentDetailIs(detail)

            assertThat(epidAfterLoadingDetail()).isNull()
        }

    @Test
    fun `playNewVideo refetches from the pgc api once the detail reveals a bangumi episode`() =
        runTest(testDispatcher) {
            // UGC 合集的列表项不带分集 ID：切过去时只能先按普通视频取流，详情回来才发现是番剧分集。
            // 不重新取的话 DRM 番剧在 Web 接口上直接报错，App 接口上只到 720P
            setVideoPlayer(mockPlayer)
            stubApiSpecificStreams()
            detailArrivesWithLoad(detailRedirectingToEpisode(epid = 5127858))

            viewModel.playNewVideo(VideoListItem(aid = 10, cid = 111L, title = "ep"))
            awaitOnMain {
                viewModel.uiState.value.availableQuality
                    .containsKey(112)
            }
            runCurrent()

            assertThat(viewModel.uiState.value.epid).isEqualTo(5127858)
            coVerify(exactly = 1) {
                videoPlayRepository.getPgcPlayData(
                    aid = 10L,
                    cid = 111L,
                    epid = 5127858,
                    preferCodec = any(),
                    preferApiType = BiliApiType.Web,
                    requestRemaster = true,
                )
            }
        }

    @Test
    fun `playNewVideo keeps the video api for a plain video`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            stubApiSpecificStreams()
            val detail = fakeVideoDetail(cid = 111L)
            every { detail.aid } returns 10L
            every { detail.epid } returns 5127858
            detailArrivesWithLoad(detail)

            viewModel.playNewVideo(VideoListItem(aid = 10, cid = 111L, title = "video"))
            awaitOnMain {
                viewModel.uiState.value.availableQuality
                    .isNotEmpty()
            }
            runCurrent()

            assertThat(viewModel.uiState.value.epid).isNull()
            coVerify(exactly = 1) {
                videoPlayRepository.getPlayData(
                    aid = 10L,
                    cid = 111L,
                    preferApiType = BiliApiType.Web,
                )
            }
            coVerify(exactly = 0) { videoPlayRepository.getPgcPlayData(any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun `playNewVideo fetches once when the list item already carries the episode id`() =
        runTest(testDispatcher) {
            // 番剧详情页填的播放列表自带分集 ID：取流一开始就走番剧接口，详情回来不必重来
            setVideoPlayer(mockPlayer)
            stubApiSpecificStreams()
            detailArrivesWithLoad(detailRedirectingToEpisode(epid = 5127858))

            viewModel.playNewVideo(VideoListItem(aid = 10, cid = 111L, epid = 5127858, title = "ep"))
            awaitOnMain {
                viewModel.uiState.value.availableQuality
                    .containsKey(112)
            }
            runCurrent()

            coVerify(exactly = 1) {
                videoPlayRepository.getPgcPlayData(
                    aid = 10L,
                    cid = 111L,
                    epid = 5127858,
                    preferCodec = any(),
                    preferApiType = BiliApiType.Web,
                    requestRemaster = true,
                )
            }
            coVerify(exactly = 0) { videoPlayRepository.getPlayData(any(), any(), any()) }
        }

    @Test
    fun `playNewVideo keeps the episode id when switching to another page of the same video`() =
        runPlayerTest {
            // 分 P 列表项不带分集 ID；番剧分集的各个分 P 共用同一个分集 ID，丢了就会退回普通视频接口
            setVideoPlayer(mockPlayer)
            stubApiSpecificStreams()
            initSession(aid = 10, cid = 111L)
            updateUiState { it.copy(epid = 5127858) }

            try {
                viewModel.playNewVideo(VideoListItem(aid = 10, cid = 222L, title = "P2"))
                awaitOnMain {
                    viewModel.uiState.value.availableQuality
                        .isNotEmpty()
                }

                coVerify(exactly = 1) {
                    videoPlayRepository.getPgcPlayData(
                        aid = 10L,
                        cid = 222L,
                        epid = 5127858,
                        preferCodec = any(),
                        preferApiType = BiliApiType.Web,
                        requestRemaster = true,
                    )
                }
                coVerify(exactly = 0) { videoPlayRepository.getPlayData(any(), any(), any()) }
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    @Test
    fun `playNewVideo refetch keeps a pause pressed while loading`() =
        runTest(testDispatcher) {
            // 补分集 ID 的重新取流用户看不到：加载期间按过暂停，重载之后不能自己播起来
            setVideoPlayer(mockPlayer)
            stubApiSpecificStreams()
            detailArrivesWithLoad(detailRedirectingToEpisode(epid = 5127858))

            viewModel.playNewVideo(VideoListItem(aid = 10, cid = 111L, title = "ep"))
            viewModel.pausePlayback()
            awaitOnMain {
                viewModel.uiState.value.availableQuality
                    .containsKey(112)
            }
            runCurrent()

            verify(exactly = 0) { mockPlayer.start() }
        }

    @Test
    fun `playNewVideo refetches from the current position once the episode id arrives after the first frame`() =
        runPlayerTest {
            setVideoPlayer(mockPlayer)
            stubApiSpecificStreams()
            every { mockPlayer.currentPosition } returns 45_000L
            var playUrlCalls = 0
            every { mockPlayer.playUrl(any(), any()) } answers {
                playUrlCalls++
                null
            }
            val detailGate = CompletableDeferred<Unit>()
            val detailFlow = MutableStateFlow<VideoDetail?>(null)
            every { videoInfoRepository.videoDetail } returns detailFlow
            coEvery { videoInfoRepository.loadVideoDetail(eq(10L), any(), any()) } coAnswers {
                detailGate.await()
                detailFlow.value = detailRedirectingToEpisode(epid = 5127858)
            }

            viewModel.playNewVideo(VideoListItem(aid = 10, cid = 111L, title = "ep"))
            awaitOnMain { playUrlCalls == 1 }
            // 第一路流已经出画面，详情才到：按番剧接口重取，从当前位置接着播
            getVideoPlayerListener().onPlay()
            detailGate.complete(Unit)
            runCurrent()
            awaitOnMain { playUrlCalls == 2 }

            coVerify(exactly = 1) {
                videoPlayRepository.getPgcPlayData(
                    aid = 10L,
                    cid = 111L,
                    epid = 5127858,
                    preferCodec = any(),
                    preferApiType = BiliApiType.Web,
                    requestRemaster = true,
                )
            }
            verify(exactly = 1) { mockPlayer.seekTo(45_000L) }
        }

    @Test
    fun `playNewVideo refetches from the start when the first stream never rendered`() =
        runPlayerTest {
            setVideoPlayer(mockPlayer)
            stubApiSpecificStreams()
            every { mockPlayer.currentPosition } returns 45_000L
            detailArrivesWithLoad(detailRedirectingToEpisode(epid = 5127858))

            viewModel.playNewVideo(VideoListItem(aid = 10, cid = 111L, title = "ep"))
            awaitOnMain {
                viewModel.uiState.value.availableQuality
                    .containsKey(112)
            }

            verify(exactly = 0) { mockPlayer.seekTo(any()) }
        }

    @Test
    fun `playNewVideo refetches to the history position once the episode id arrives after the first frame`() =
        runPlayerTest {
            // 首帧出来后详情才到，带着历史进度：重取要续到历史位置，
            // 不能先按迟到续播跳过去、再把位置用掉
            setVideoPlayer(mockPlayer)
            stubApiSpecificStreams()
            every { mockPlayer.currentPosition } returns 5000L
            var playUrlCalls = 0
            every { mockPlayer.playUrl(any(), any()) } answers {
                playUrlCalls++
                null
            }
            val shared = MutableStateFlow<VideoSharedState?>(null)
            every { videoInfoRepository.videoSharedState } returns shared
            // 按发生的顺序记下播放器调用：续播必须发生在换到新地址之后，跳在旧流上不算数
            val calls = mutableListOf<String>()
            every { mockPlayer.playUrl(any(), any()) } answers {
                calls.add("playUrl")
                null
            }
            every { mockPlayer.seekTo(any()) } answers {
                calls.add("seek:${firstArg<Long>()}")
                null
            }
            val detailGate = CompletableDeferred<Unit>()
            detailArrivesAfter(detailGate, detailRedirectingToEpisode(epid = 5127858)) {
                shared.value = VideoSharedState(aid = 10L, lastPlayedCid = 111L, lastPlayedTime = 300)
            }

            viewModel.playNewVideo(VideoListItem(aid = 10, cid = 111L, title = "ep"))
            awaitOnMain { calls.count { it == "playUrl" } == 1 }
            getVideoPlayerListener().onPlay()
            detailGate.complete(Unit)
            runCurrent()
            awaitOnMain { calls.count { it == "playUrl" } == 2 }

            assertThat(calls).containsExactly("playUrl", "playUrl", "seek:300000").inOrder()
        }

    @Test
    fun `playNewVideo does not rewind a playback of less than a second when the episode id arrives late`() =
        runPlayerTest {
            setVideoPlayer(mockPlayer)
            stubApiSpecificStreams()
            every { mockPlayer.currentPosition } returns 999L
            var playUrlCalls = 0
            every { mockPlayer.playUrl(any(), any()) } answers {
                playUrlCalls++
                null
            }
            val detailGate = CompletableDeferred<Unit>()
            detailArrivesAfter(detailGate, detailRedirectingToEpisode(epid = 5127858))

            viewModel.playNewVideo(VideoListItem(aid = 10, cid = 111L, title = "ep"))
            awaitOnMain { playUrlCalls == 1 }
            getVideoPlayerListener().onPlay()
            detailGate.complete(Unit)
            runCurrent()
            awaitOnMain { playUrlCalls == 2 }

            // 一两秒不值得弹「回到开头」，从头播即可
            verify(exactly = 0) { mockPlayer.seekTo(any()) }
            assertThat(viewModel.uiState.value.showBackToStart).isFalse()
        }

    @Test
    fun `playNewVideo starts the refetched stream after the first request failed`() =
        runPlayerTest {
            // DRM 番剧在普通视频接口上直接报错。按番剧接口重取之后要自己播起来：
            // 上一次的失败不是用户按的暂停
            setVideoPlayer(mockPlayer)
            stubApiSpecificStreams()
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } throws IOException("boom")
            val detailGate = CompletableDeferred<Unit>()
            detailArrivesAfter(detailGate, detailRedirectingToEpisode(epid = 5127858))

            viewModel.playNewVideo(VideoListItem(aid = 10, cid = 111L, title = "ep"))
            awaitOnMain { viewModel.uiState.value.playerState is PlayerState.Error }
            detailGate.complete(Unit)
            runCurrent()
            awaitOnMain {
                viewModel.uiState.value.availableQuality
                    .containsKey(112)
            }

            verify(exactly = 1) { mockPlayer.start() }
            assertThat(viewModel.uiState.value.playerState).isNotInstanceOf(PlayerState.Error::class.java)
        }

    @Test
    fun `playNewVideo does not refetch for a video switched away from`() =
        runTest(testDispatcher) {
            // 连续切换时上一个视频的详情才回来：既不能把它的分集 ID 记到当前视频上，也不能为它重新取流
            setVideoPlayer(mockPlayer)
            stubApiSpecificStreams()
            val second = fakeVideoDetail(cid = 222L)
            every { second.aid } returns 20L
            val firstDetail = CompletableDeferred<Unit>()
            val detailFlow = MutableStateFlow<VideoDetail?>(null)
            every { videoInfoRepository.videoDetail } returns detailFlow
            coEvery { videoInfoRepository.loadVideoDetail(eq(10L), any(), any()) } coAnswers {
                firstDetail.await()
                detailFlow.value = detailRedirectingToEpisode(epid = 5127858)
            }
            coEvery { videoInfoRepository.loadVideoDetail(eq(20L), any(), any()) } coAnswers {
                detailFlow.value = second
            }

            viewModel.playNewVideo(VideoListItem(aid = 10, cid = 111L, title = "first"))
            viewModel.playNewVideo(VideoListItem(aid = 20, cid = 222L, title = "second"))
            awaitOnMain {
                viewModel.uiState.value.availableQuality
                    .isNotEmpty()
            }
            runCurrent()

            firstDetail.complete(Unit)
            runCurrent()

            assertThat(viewModel.uiState.value.epid).isNull()
            coVerify(exactly = 0) { videoPlayRepository.getPgcPlayData(any(), any(), any(), any(), any(), any()) }
        }

    // ── ensureVideoList（直进播放兜底分集列表）────────────────────

    private val seededVideoList = MutableStateFlow<List<VideoListItem>>(emptyList())

    /** 让 repository 的 videoList 真实可写，便于断言兜底写入结果。 */
    private fun stubWritableVideoList() {
        seededVideoList.value = emptyList()
        every { videoInfoRepository.videoList } returns seededVideoList
        every { videoInfoRepository.updateVideoList(any()) } answers {
            seededVideoList.value = firstArg()
        }
    }

    @Test
    fun `loadVideoDetail seeds video list for direct play`() =
        runPlayerTest {
            // 回归：不经过详情页直进播放时列表为空，方向键上的分集面板空白
            stubWritableVideoList()
            every { videoInfoRepository.videoDetail } returns MutableStateFlow(fakeVideoDetail(cid = 111L))
            initSession(aid = 10, cid = 0L)

            viewModel.loadVideoDetail(aid = 10)
            runCurrent()

            val list = seededVideoList.value
            assertThat(list).hasSize(1)
            assertThat(list[0].aid).isEqualTo(10L)
            assertThat(list[0].cid).isEqualTo(111L)
            assertThat(list[0].title).isEqualTo("详情标题")
        }

    @Test
    fun `loadVideoDetail seeds video list with detail pages for multi part video`() =
        runPlayerTest {
            stubWritableVideoList()
            val pages =
                listOf(
                    VideoPage(cid = 111L, index = 1, title = "P1", duration = 60, dimension = Dimension(1920, 1080)),
                    VideoPage(cid = 222L, index = 2, title = "P2", duration = 60, dimension = Dimension(1920, 1080)),
                )
            every { videoInfoRepository.videoDetail } returns
                MutableStateFlow(fakeVideoDetail(cid = 111L, pages = pages))
            initSession(aid = 10, cid = 0L)

            viewModel.loadVideoDetail(aid = 10)
            runCurrent()

            val list = seededVideoList.value
            assertThat(list).hasSize(1)
            assertThat(list[0].ugcPages).hasSize(2)
        }

    @Test
    fun `loadVideoDetail keeps existing list prepared by detail page`() =
        runPlayerTest {
            // 详情页已写入的合集/单视频列表不得被兜底覆盖
            val prepared =
                listOf(
                    VideoListItem(aid = 10, cid = 111, title = "合集第一集"),
                    VideoListItem(aid = 20, cid = 222, title = "合集第二集"),
                )
            seededVideoList.value = prepared
            every { videoInfoRepository.videoList } returns seededVideoList
            every { videoInfoRepository.videoDetail } returns MutableStateFlow(fakeVideoDetail(cid = 111L))
            initSession(aid = 10, cid = 111L)

            viewModel.loadVideoDetail(aid = 10)
            runCurrent()

            assertThat(seededVideoList.value).isEqualTo(prepared)
            verify(exactly = 0) { videoInfoRepository.updateVideoList(any()) }
        }

    @Test
    fun `loadVideoDetail seeds video list even when detail load failed`() =
        runPlayerTest {
            // 详情失败时也要有单项兜底，保证选集入口存在
            stubWritableVideoList()
            every { videoInfoRepository.videoDetail } returns MutableStateFlow(null)
            initSession(aid = 10, cid = 222L)

            viewModel.loadVideoDetail(aid = 10)
            runCurrent()

            val list = seededVideoList.value
            assertThat(list).hasSize(1)
            assertThat(list[0].cid).isEqualTo(222L)
            assertThat(list[0].title).isEqualTo("Video")
        }

    // ── 番剧分集的选集列表 ───────────────────────────────────────

    /** 葫芦兄弟的合集稿件：它的 aid 与第 1 集相同，稿件的第 n 个分 P 就是第 n 集。 */
    private val collectionAid = 2425770L

    /** 葫芦兄弟整季分集（ss2514），cid 从 3684209 起逐集加一。 */
    private fun gourdBrothersEpisodes(): List<VideoListItem> =
        (1..13).map { index ->
            VideoListItem(
                aid = if (index == 1) collectionAid else 719288134L + index,
                cid = 3684208L + index,
                epid = 62779 + index,
                seasonId = 2514,
                title = "$index 第${index}集",
            )
        }

    @Test
    fun `loadVideoDetail replaces the playlist with the whole season once the episode id is known`() =
        runPlayerTest {
            // 历史里按稿件记录的番剧分集只带着 aid 进来，选集列表里本来只有它自己
            currentDetailIs(detailRedirectingToEpisode(epid = 62780))
            coEvery { videoInfoRepository.getPgcEpisodes(62780, BiliApiType.Web) } returns gourdBrothersEpisodes()

            try {
                initSession(aid = 10, cid = 111L)
                viewModel.loadVideoDetail(aid = 10)
                runCurrent()

                verify(exactly = 1) { videoInfoRepository.updateVideoList(gourdBrothersEpisodes()) }
                coVerify(exactly = 1) { videoInfoRepository.getPgcEpisodes(62780, BiliApiType.Web) }
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    @Test
    fun `loadVideoDetail keeps the season list filled by the bangumi detail page`() =
        runPlayerTest {
            // 从番剧详情页进来时列表已经是整季分集，不必再取一次
            every { videoInfoRepository.videoList } returns MutableStateFlow(gourdBrothersEpisodes())
            currentDetailIs(detailRedirectingToEpisode(epid = 62780))

            try {
                initSession(aid = collectionAid, cid = 3684209L)
                viewModel.loadVideoDetail(aid = collectionAid)
                runCurrent()

                coVerify(exactly = 0) { videoInfoRepository.getPgcEpisodes(any(), any()) }
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    @Test
    fun `loadVideoDetail does not fetch a season for a plain video`() =
        runPlayerTest {
            currentDetailIs(fakeVideoDetail(cid = 111L))

            try {
                initSession(aid = 10, cid = 111L)
                viewModel.loadVideoDetail(aid = 10)
                runCurrent()

                coVerify(exactly = 0) { videoInfoRepository.getPgcEpisodes(any(), any()) }
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    @Test
    fun `a season that cannot be loaded leaves the playlist alone`() =
        runPlayerTest {
            // 取不到整季分集只影响选集列表：不能拿空列表把当前这一集也挤出去
            currentDetailIs(detailRedirectingToEpisode(epid = 62780))
            coEvery { videoInfoRepository.getPgcEpisodes(62780, BiliApiType.Web) } returns null

            try {
                initSession(aid = 10, cid = 111L)
                viewModel.loadVideoDetail(aid = 10)
                runCurrent()

                verify(exactly = 0) {
                    videoInfoRepository.updateVideoList(
                        match<List<VideoListItem>> { list -> list.any { it.seasonId != null } },
                    )
                }
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    @Test
    fun `a season list that outlives a switch to another video is discarded`() =
        runPlayerTest {
            // 取消之后仍然会返回的慢响应：取消拦不住它，只能靠「还是不是当前视频」的核对挡住
            setVideoPlayer(mockPlayer)
            stubApiSpecificStreams()
            val detailFlow = MutableStateFlow<VideoDetail?>(detailRedirectingToEpisode(epid = 62780))
            every { videoInfoRepository.videoDetail } returns detailFlow
            coEvery { videoInfoRepository.loadVideoDetail(eq(20L), any(), any()) } coAnswers {
                val plain = fakeVideoDetail(cid = 222L)
                every { plain.aid } returns 20L
                detailFlow.value = plain
            }
            var seasonResponse: Continuation<List<VideoListItem>?>? = null
            coEvery { videoInfoRepository.getPgcEpisodes(62780, BiliApiType.Web) } coAnswers {
                suspendCoroutine { continuation -> seasonResponse = continuation }
            }

            try {
                initSession(aid = 10, cid = 111L)
                viewModel.loadVideoDetail(aid = 10)
                runCurrent()

                viewModel.playNewVideo(VideoListItem(aid = 20, cid = 222L, title = "另一个视频"))
                awaitOnMain {
                    viewModel.uiState.value.availableQuality
                        .isNotEmpty()
                }
                runCurrent()
                assertThat(viewModel.uiState.value.aid).isEqualTo(20L)

                seasonResponse!!.resume(gourdBrothersEpisodes())
                runCurrent()

                verify(exactly = 0) {
                    videoInfoRepository.updateVideoList(
                        match<List<VideoListItem>> { list -> list.any { it.seasonId != null } },
                    )
                }
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    @Test
    fun `a season list that arrives late for the video still playing is applied`() =
        runPlayerTest {
            // 上一条的对照：同样的慢响应，没有切视频时必须写进播放列表，否则上一条的「没有写入」什么也证明不了
            setVideoPlayer(mockPlayer)
            stubApiSpecificStreams()
            currentDetailIs(detailRedirectingToEpisode(epid = 62780))
            var seasonResponse: Continuation<List<VideoListItem>?>? = null
            coEvery { videoInfoRepository.getPgcEpisodes(62780, BiliApiType.Web) } coAnswers {
                suspendCoroutine { continuation -> seasonResponse = continuation }
            }

            try {
                initSession(aid = 10, cid = 111L)
                viewModel.loadVideoDetail(aid = 10)
                runCurrent()

                seasonResponse!!.resume(gourdBrothersEpisodes())
                runCurrent()

                verify(exactly = 1) { videoInfoRepository.updateVideoList(gourdBrothersEpisodes()) }
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    @Test
    fun `playNewVideo fetches the season once the detail reveals a bangumi episode`() =
        runTest(testDispatcher) {
            // 列表项不带分集 ID 的番剧分集：详情回来才知道身份，选集列表要到那时才能补
            setVideoPlayer(mockPlayer)
            stubApiSpecificStreams()
            detailArrivesWithLoad(detailRedirectingToEpisode(epid = 62780))
            coEvery { videoInfoRepository.getPgcEpisodes(62780, BiliApiType.Web) } returns gourdBrothersEpisodes()

            try {
                viewModel.playNewVideo(VideoListItem(aid = 10, cid = 111L, title = "ep"))
                awaitOnMain {
                    viewModel.uiState.value.availableQuality
                        .containsKey(112)
                }
                runCurrent()

                verify(exactly = 1) { videoInfoRepository.updateVideoList(gourdBrothersEpisodes()) }
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    @Test
    fun `a season already being fetched is not requested again when the detail arrives`() {
        // 列表项自带分集 ID：切过去就开始取整季分集，详情回来时还会再触发一次。
        // 同一次请求还在路上，不能取消它再发一次。
        //
        // 生产环境 viewModelScope 基于 Dispatchers.Main.immediate：playNewVideo 里 launch 出的协程会内联
        // 执行到第一个挂起点，请求在详情返回之前就已经发出。StandardTestDispatcher 下它只会排队，
        // 详情回来时被取消的那次根本没发出请求，次数不变，测不到去重（§11.5.10）
        val mainDispatcher = FakeAndroidMainDispatcher()
        Dispatchers.setMain(mainDispatcher)
        setVideoPlayer(mockPlayer)
        every { mockPlayer.currentPosition } returns 0L
        stubApiSpecificStreams()
        val detailFlow = MutableStateFlow<VideoDetail?>(null)
        every { videoInfoRepository.videoDetail } returns detailFlow
        val detailGate = CompletableDeferred<Unit>()
        coEvery { videoInfoRepository.loadVideoDetail(eq(10L), any(), any()) } coAnswers {
            detailGate.await()
            detailFlow.value = detailRedirectingToEpisode(epid = 62780)
        }
        val response = CompletableDeferred<List<VideoListItem>>()
        coEvery { videoInfoRepository.getPgcEpisodes(62780, BiliApiType.Web) } coAnswers { response.await() }

        try {
            mainDispatcher.runOnMain {
                viewModel.playNewVideo(VideoListItem(aid = 10, cid = 111L, epid = 62780, title = "ep"))
            }
            // 详情还没回来，取整季分集的请求已经发出去了
            coVerify(exactly = 1) { videoInfoRepository.getPgcEpisodes(62780, BiliApiType.Web) }

            // When: 详情返回，协程经消息队列恢复，再次触发取整季分集
            detailGate.complete(Unit)
            mainDispatcher.runUntilIdle()

            // Then: 没有取消在途的请求重发
            coVerify(exactly = 1) { videoInfoRepository.getPgcEpisodes(62780, BiliApiType.Web) }

            response.complete(gourdBrothersEpisodes())
            mainDispatcher.runUntilIdle()

            verify(exactly = 1) { videoInfoRepository.updateVideoList(gourdBrothersEpisodes()) }
            // 等真实 IO 线程上的取流跑完，免得它落到用例结束之后
            runBlocking {
                val deadline = System.currentTimeMillis() + 10_000
                while (!streamResolved() && System.currentTimeMillis() < deadline) {
                    delay(20)
                }
            }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    /** 取流结果是否已经回到 UI 状态上。 */
    private fun streamResolved(): Boolean =
        viewModel.uiState.value.availableQuality
            .isNotEmpty()

    @Test
    fun `switching to another page of the same video fetches the season again`() =
        runPlayerTest {
            // 合集稿件被补上了分 P：整季分集还在路上时用户换到另一个分 P，上一个请求被取消，
            // 换完必须重新取，否则这一集的选集列表只剩分 P
            setVideoPlayer(mockPlayer)
            stubApiSpecificStreams()
            currentDetailIs(detailRedirectingToEpisode(epid = 62780))
            val response = CompletableDeferred<List<VideoListItem>>()
            coEvery { videoInfoRepository.getPgcEpisodes(62780, BiliApiType.Web) } coAnswers { response.await() }

            try {
                initSession(aid = 10, cid = 111L)
                viewModel.loadVideoDetail(aid = 10)
                runCurrent()

                viewModel.playNewVideo(VideoListItem(aid = 10, cid = 222L, title = "P2"))
                awaitOnMain {
                    viewModel.uiState.value.availableQuality
                        .isNotEmpty()
                }
                runCurrent()

                coVerify(exactly = 2) { videoInfoRepository.getPgcEpisodes(62780, BiliApiType.Web) }

                response.complete(gourdBrothersEpisodes())
                runCurrent()

                verify(exactly = 1) { videoInfoRepository.updateVideoList(gourdBrothersEpisodes()) }
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    // ── 上下集的定位 ─────────────────────────────────────────────

    /** 播放列表与当前播放项就位，取流走番剧接口；断言失败时由调用方取消 `viewModelScope`。 */
    private fun playingFrom(
        playlist: List<VideoListItem>,
        aid: Long,
        cid: Long,
        epid: Int? = 62780,
    ) {
        every { videoInfoRepository.videoList } returns MutableStateFlow(playlist)
        setVideoPlayer(mockPlayer)
        every { mockPlayer.currentPosition } returns 0L
        stubApiSpecificStreams()
        updateUiState { it.copy(aid = aid, cid = cid, epid = epid) }
    }

    @Test
    fun `play next of a collection upload follows the episode being played`() =
        runTest(testDispatcher) {
            // 葫芦兄弟的合集稿件与第 1 集共用 aid，第 3 集是它的 P3：
            // 只按 aid 找会停在第 1 集上，第 3 集播完自动连播会接回第 2 集
            val episodes = gourdBrothersEpisodes()
            playingFrom(episodes, aid = collectionAid, cid = 3684211L)

            try {
                viewModel.playNextNow()
                awaitOnMain {
                    viewModel.uiState.value.availableQuality
                        .isNotEmpty()
                }

                assertThat(viewModel.uiState.value.cid).isEqualTo(3684212L)
                assertThat(viewModel.uiState.value.epid).isEqualTo(62783)
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    @Test
    fun `play previous of a collection upload follows the episode being played`() =
        runTest(testDispatcher) {
            val episodes = gourdBrothersEpisodes()
            playingFrom(episodes, aid = collectionAid, cid = 3684211L)

            try {
                viewModel.playPreviousNow()
                awaitOnMain {
                    viewModel.uiState.value.availableQuality
                        .isNotEmpty()
                }

                assertThat(viewModel.uiState.value.cid).isEqualTo(3684210L)
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    @Test
    fun `play next of a bangumi episode moves to the following episode`() =
        runTest(testDispatcher) {
            // 每集独立 aid 的番剧：这是原本就正常的情况，改定位方式不能把它带坏
            val episodes = gourdBrothersEpisodes()
            playingFrom(episodes, aid = episodes[2].aid, cid = 3684211L, epid = 62782)

            try {
                viewModel.playNextNow()
                awaitOnMain {
                    viewModel.uiState.value.availableQuality
                        .isNotEmpty()
                }

                assertThat(viewModel.uiState.value.cid).isEqualTo(3684212L)
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    @Test
    fun `play next of a multi-page video still moves to its next page`() =
        runTest(testDispatcher) {
            val pages =
                (1L..3L).map { index ->
                    VideoPage(
                        cid = 100L + index,
                        index = index.toInt(),
                        title = "P$index",
                        duration = 60,
                        dimension = Dimension(1920, 1080),
                    )
                }
            playingFrom(
                playlist = listOf(VideoListItem(aid = 7L, cid = 101L, title = "多P视频", ugcPages = pages)),
                aid = 7L,
                cid = 102L,
                epid = null,
            )

            try {
                viewModel.playNextNow()
                awaitOnMain {
                    viewModel.uiState.value.availableQuality
                        .isNotEmpty()
                }

                assertThat(viewModel.uiState.value.cid).isEqualTo(103L)
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    @Test
    fun `play next locates the video by its id while its cid is still unknown`() =
        runTest(testDispatcher) {
            // 直进播放器后 cid 要等详情回来才有（此时为 0）；列表里 cid 同为 0 的其他视频不能被当成当前视频
            playingFrom(
                playlist =
                    listOf(
                        VideoListItem(aid = 999L, cid = 0L, title = "相关视频"),
                        VideoListItem(aid = 100L, cid = 200L, title = "当前视频"),
                        VideoListItem(aid = 300L, cid = 400L, title = "下一个"),
                    ),
                aid = 100L,
                cid = 0L,
                epid = null,
            )

            try {
                viewModel.playNextNow()
                awaitOnMain {
                    viewModel.uiState.value.availableQuality
                        .isNotEmpty()
                }

                assertThat(viewModel.uiState.value.cid).isEqualTo(400L)
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    /** 一个三 P 的视频，视频自身的 cid 就是 P1 的 cid；[pages] 可以换成别的分 P 列表来构造不一致的数据。 */
    private fun threePageVideo(
        aid: Long = 7L,
        cid: Long = 101L,
        pages: List<VideoPage> =
            (1L..3L).map { index ->
                VideoPage(
                    cid = 100L + index,
                    index = index.toInt(),
                    title = "P$index",
                    duration = 60,
                    dimension = Dimension(1920, 1080),
                )
            },
    ) = VideoListItem(aid = aid, cid = cid, title = "多P视频", ugcPages = pages)

    /** 前面一个三 P 的视频（aid 6，P1 的 cid 是 600）。 */
    private fun earlierThreePageVideo() =
        VideoListItem(
            aid = 6L,
            cid = 600L,
            title = "前一个多P视频",
            ugcPages =
                (0L..2L).map { index ->
                    VideoPage(
                        cid = 600L + index,
                        index = index.toInt() + 1,
                        title = "P${index + 1}",
                        duration = 60,
                        dimension = Dimension(1920, 1080),
                    )
                },
        )

    /** 播放列表里排在后面的一个单 P 视频（aid 8，cid 800）。 */
    private fun followingVideo() = VideoListItem(aid = 8L, cid = 800L, title = "下一个视频")

    private suspend fun TestScope.playNextAndWait() {
        viewModel.playNextNow()
        awaitOnMain {
            viewModel.uiState.value.availableQuality
                .isNotEmpty()
        }
    }

    private suspend fun TestScope.playPreviousAndWait() {
        viewModel.playPreviousNow()
        awaitOnMain {
            viewModel.uiState.value.availableQuality
                .isNotEmpty()
        }
    }

    @Test
    fun `play next of the first page moves to the second page`() =
        runTest(testDispatcher) {
            // P1 的 cid 既是视频自身的 cid，也在分 P 列表里：要认成分 P，下一个才是 P2
            playingFrom(playlist = listOf(threePageVideo(), followingVideo()), aid = 7L, cid = 101L, epid = null)

            try {
                playNextAndWait()

                assertThat(viewModel.uiState.value.aid).isEqualTo(7L)
                assertThat(viewModel.uiState.value.cid).isEqualTo(102L)
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    @Test
    fun `play next of the last page moves to the following video`() =
        runTest(testDispatcher) {
            playingFrom(playlist = listOf(threePageVideo(), followingVideo()), aid = 7L, cid = 103L, epid = null)

            try {
                playNextAndWait()

                assertThat(viewModel.uiState.value.aid).isEqualTo(8L)
                assertThat(viewModel.uiState.value.cid).isEqualTo(800L)
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    @Test
    fun `play previous of the first page moves to the last page of the earlier video`() =
        runTest(testDispatcher) {
            playingFrom(playlist = listOf(earlierThreePageVideo(), threePageVideo()), aid = 7L, cid = 101L, epid = null)

            try {
                playPreviousAndWait()

                assertThat(viewModel.uiState.value.aid).isEqualTo(6L)
                assertThat(viewModel.uiState.value.cid).isEqualTo(602L)
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    @Test
    fun `play next of a video whose page list does not contain the playing cid moves to the following video`() =
        runTest(testDispatcher) {
            // 播的是视频本身、它的分 P 列表里却没有这个 cid（数据不一致）：下一个是列表里的后一项，不是第一个分 P
            val video = threePageVideo(pages = emptyList())
            playingFrom(listOf(video, followingVideo()), aid = 7L, cid = 101L, epid = null)

            try {
                playNextAndWait()

                assertThat(viewModel.uiState.value.aid).isEqualTo(8L)
                assertThat(viewModel.uiState.value.cid).isEqualTo(800L)
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    @Test
    fun `play next of a video whose cid is still unknown moves to the following video`() =
        runTest(testDispatcher) {
            // cid 要等详情回来才有：此时按 aid 认出当前项，但它播的是不是哪个分 P 还不知道，不能替它跳进分 P
            playingFrom(listOf(threePageVideo(), followingVideo()), aid = 7L, cid = 0L, epid = null)

            try {
                playNextAndWait()

                assertThat(viewModel.uiState.value.aid).isEqualTo(8L)
                assertThat(viewModel.uiState.value.cid).isEqualTo(800L)
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    @Test
    fun `play previous of the first video in the playlist does nothing`() =
        runTest(testDispatcher) {
            playingFrom(playlist = listOf(threePageVideo(), followingVideo()), aid = 7L, cid = 101L, epid = null)

            try {
                viewModel.playPreviousNow()
                testScheduler.runCurrent()

                // 列表前面没有视频，当前也不是第二个分 P：没有可退的，停在原地
                assertThat(viewModel.uiState.value.aid).isEqualTo(7L)
                assertThat(viewModel.uiState.value.cid).isEqualTo(101L)
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    @Test
    fun `play previous of a video after a single-page video moves to that video`() =
        runTest(testDispatcher) {
            playingFrom(
                playlist = listOf(VideoListItem(aid = 6L, cid = 600L, title = "单P视频"), threePageVideo()),
                aid = 7L,
                cid = 101L,
                epid = null,
            )

            try {
                playPreviousAndWait()

                assertThat(viewModel.uiState.value.aid).isEqualTo(6L)
                assertThat(viewModel.uiState.value.cid).isEqualTo(600L)
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    @Test
    fun `play next of a video that is not in the playlist stays where it is`() =
        runTest(testDispatcher) {
            // 列表里是别的视频（被迟到的整季分集替换过）：不能把列表的第一项当成「当前项」，
            // 否则「下一个」会跳到列表的第二项上，所以这里要放两个
            playingFrom(
                playlist = listOf(VideoListItem(aid = 6L, cid = 600L, title = "别的视频"), followingVideo()),
                aid = 7L,
                cid = 101L,
                epid = null,
            )

            try {
                viewModel.playNextNow()
                testScheduler.runCurrent()

                assertThat(viewModel.uiState.value.aid).isEqualTo(7L)
                assertThat(viewModel.uiState.value.cid).isEqualTo(101L)
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    // ── 可恢复性：换线兜底、重试、首帧之后才加载的非关键数据 ───────

    @Test
    fun `CDN fallback moves on to the next audio candidate too`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 1000L
            setCdnCandidates(
                video = listOf("https://cdn1.example/v.m4s", "https://cdn2.example/v.m4s"),
                audio = listOf("https://cdn1.example/a.m4s", "https://cdn2.example/a.m4s"),
            )

            // 出错的可能是音频那一路：音频不跟着换，就永远换不掉坏的那个节点
            getVideoPlayerListener().onError(IOException("audio source error"))

            verify { mockPlayer.playUrl("https://cdn2.example/v.m4s", "https://cdn2.example/a.m4s") }
        }

    @Test
    fun `CDN fallback stays on the last audio candidate when there are fewer audio candidates`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 1000L
            setCdnCandidates(
                video =
                    listOf(
                        "https://cdn1.example/v.m4s",
                        "https://cdn2.example/v.m4s",
                        "https://cdn3.example/v.m4s",
                    ),
                audio = listOf("https://cdn1.example/a.m4s"),
            )
            val listener = getVideoPlayerListener()

            repeat(2) { listener.onError(IOException("source error")) }

            verify { mockPlayer.playUrl("https://cdn2.example/v.m4s", "https://cdn1.example/a.m4s") }
            verify { mockPlayer.playUrl("https://cdn3.example/v.m4s", "https://cdn1.example/a.m4s") }
        }

    @Test
    fun `onError falls back to the next CDN candidate even when autoSelectCdn is disabled`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { Prefs.autoSelectCdn } returns false
            every { mockPlayer.currentPosition } returns 1000L
            setCdnCandidates(
                video = listOf("https://cdn1.example/v.m4s", "https://cdn2.example/v.m4s"),
                audio = emptyList(),
            )

            // 备用地址是取流接口一直会给的；默认关着「自动选源」时线路出错，以前直接报错，
            // 现在和开着一样换线。哪些错误算「换线可能有用」见 PlaybackErrorsTest
            getVideoPlayerListener().onError(IOException("source error"))

            verify { mockPlayer.playUrl("https://cdn2.example/v.m4s", null) }
            assertThat(viewModel.uiState.value.playerState).isNotInstanceOf(PlayerState.Error::class.java)
        }

    @Test
    fun `retryPlayback reloads the source and resumes where playback failed`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            // 出错后播放器的位置已经不可靠；进度条记着出错时的位置
            every { mockPlayer.currentPosition } returns 0L
            setSeekerTime(120_000L)
            // 播放器里装的就是这个视频，它的进度才是有效的续播点
            setLoadedVideo(aid = 1L, cid = 2L)
            stubApiSpecificStreams()
            updateUiState { it.copy(aid = 1L, cid = 2L, playerState = PlayerState.Error("线路异常")) }

            viewModel.retryPlayback()
            awaitOnMain {
                viewModel.uiState.value.availableQuality
                    .isNotEmpty()
            }

            // 重新取地址并起播，从出错的位置续播（UiState 以秒保存，播放器用毫秒）
            coVerify(exactly = 1) {
                videoPlayRepository.getPlayData(aid = 1L, cid = 2L, preferApiType = any())
            }
            verify { mockPlayer.prepare() }
            verify { mockPlayer.seekTo(120_000L) }
            verify { mockPlayer.start() }
            // 错误框要收起，换成缓冲态：画面在重新加载，不能还挂着上一次的错误
            assertThat(viewModel.uiState.value.playerState).isEqualTo(PlayerState.Ready)
            assertThat(viewModel.uiState.value.isBuffering).isTrue()
        }

    @Test
    fun `retryPlayback starts from the beginning when nothing was played`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 0L
            stubApiSpecificStreams()
            updateUiState { it.copy(aid = 1L, cid = 2L, playerState = PlayerState.Error("风控")) }

            viewModel.retryPlayback()
            awaitOnMain {
                viewModel.uiState.value.availableQuality
                    .isNotEmpty()
            }

            verify(exactly = 0) { mockPlayer.seekTo(any()) }
            verify { mockPlayer.start() }
        }

    @Test
    fun `leaving while the next video is still loading leaves its history untouched`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            // 上一个视频刚播完：播放器的位置不小于总时长，按「已看完」（-1）上报
            every { mockPlayer.currentPosition } returns 600_000L
            every { mockPlayer.duration } returns 600_000L
            markLoadedVideo(5L, 200L)
            updateUiState { it.copy(aid = 5L, cid = 200L) }
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } coAnswers {
                delay(Long.MAX_VALUE)
                error("unreachable")
            }

            // 自动连播切到下一集，地址还没回来就退出了
            viewModel.playNewVideo(VideoListItem(aid = 6, cid = 300, title = "下一集"))
            testScheduler.runCurrent()
            viewModel.detachPlayer()

            // 上一个视频照常上报；下一集没播过，不能被旧视频的位置记成「已看完」
            verify(exactly = 1) { videoInfoRepository.updateHistory(-1, 200L) }
            verify(exactly = 0) { videoInfoRepository.updateHistory(any(), eq(300L)) }
        }

    @Test
    fun `onPlayerPageInactive syncs progress before pausing`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 95_000L
            every { mockPlayer.duration } returns 600_000L
            markLoadedVideo(5L, 200L)
            updateUiState { it.copy(aid = 5L, cid = 200L, playerState = PlayerState.Playing) }

            viewModel.onPlayerPageInactive()
            testScheduler.runCurrent()

            // 页面被盖住后可能不再回来：离开时的位置立刻记下，不等 15 秒一次的心跳
            verify(exactly = 1) { videoInfoRepository.updateHistory(95, 200L) }
            assertThat(viewModel.uiState.value.playerState).isEqualTo(PlayerState.Paused)
        }

    @Test
    fun `video shot and pages wait for the first frame`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 0L
            stubApiSpecificStreams()
            updateUiState { it.copy(aid = 1L, cid = 2L) }

            viewModel.loadVideoWithResources()
            awaitOnMain {
                viewModel.uiState.value.availableQuality
                    .isNotEmpty()
            }

            // 地址已经解析完、画面还没出来：缩略图（雪碧图）和分 P 不该和首帧抢带宽
            coVerify(exactly = 0) { videoPlayRepository.getVideoShot(any(), any(), any()) }
            coVerify(exactly = 0) { videoInfoRepository.updateUgcPages(any(), any()) }

            getVideoPlayerListener().onPlay()
            testScheduler.runCurrent()

            coVerify(exactly = 1) { videoPlayRepository.getVideoShot(aid = 1L, cid = 2L, preferApiType = any()) }
            // 补分 P 时带上当前视频：队列进行中只补它附近的那几项
            coVerify(exactly = 1) { videoInfoRepository.updateUgcPages(any(), eq(1L)) }

            // 换画质、换线会再次经过 onPlay：同一个视频不重复加载
            getVideoPlayerListener().onPlay()
            testScheduler.runCurrent()

            coVerify(exactly = 1) { videoPlayRepository.getVideoShot(aid = 1L, cid = 2L, preferApiType = any()) }
            coVerify(exactly = 1) { videoInfoRepository.updateUgcPages(any(), any()) }
        }

    /** 标记播放器里装着的是哪个视频（aid 与 cid），见 PlayerViewModel.loadedVideo。 */
    private fun markLoadedVideo(
        aid: Long,
        cid: Long,
    ) {
        PlayerViewModel::class.java
            .getDeclaredField("loadedVideo")
            .apply {
                isAccessible = true
                set(viewModel, aid to cid)
            }
    }

    /** 直接改写进度条记录的当前位置（毫秒）。 */
    private fun setSeekerTime(timeMs: Long) {
        val field = PlayerViewModel::class.java.getDeclaredField("_seekerState")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val state = field.get(viewModel) as MutableStateFlow<SeekerState>
        state.value = state.value.copy(currentTime = timeMs)
    }

    /** 直接改写进度条记录的总时长（毫秒）。 */
    private fun setSeekerDuration(durationMs: Long) {
        val field = PlayerViewModel::class.java.getDeclaredField("_seekerState")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val state = field.get(viewModel) as MutableStateFlow<SeekerState>
        state.value = state.value.copy(totalDuration = durationMs)
    }

    /** 直接改写「播放器当前装载的视频」。 */
    private fun setLoadedVideo(
        aid: Long,
        cid: Long,
    ) {
        val field = PlayerViewModel::class.java.getDeclaredField("loadedVideo")
        field.isAccessible = true
        field.set(viewModel, aid to cid)
    }

    // ── 回退与重试沿用播放意图 ────────────────────────────────

    @Test
    fun `onError CDN fallback keeps the video paused when the user paused before the error`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 5000L
            setCdnCandidates(
                video = listOf("https://cdn1.example/v.m4s", "https://cdn2.example/v.m4s"),
                audio = listOf("https://cdn1.example/a.m4s"),
            )

            // Given: 用户先暂停了，之后线路报错
            viewModel.pausePlayback()

            // When
            getVideoPlayerListener().onError(IOException("source error"))

            // Then: 线照样换，但不能把用户暂停的视频拉起来
            verify { mockPlayer.playUrl("https://cdn2.example/v.m4s", "https://cdn1.example/a.m4s") }
            verify { mockPlayer.prepare() }
            verify(exactly = 0) { mockPlayer.start() }
            assertThat(viewModel.wantsPlayback).isFalse()
            assertThat(viewModel.uiState.value.playerState).isEqualTo(PlayerState.Paused)
        }

    @Test
    fun `decode fallback is dropped when the user switches episode while it resolves urls`() =
        runPlayerTest {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 1000L
            every { Prefs.autoSelectCdn } returns true
            setPlayData(
                PlayData(
                    dashVideos =
                        listOf(
                            dashVideo(120, 7, "avc1.640034", 2160, 3840),
                            dashVideo(120, 12, "hev1.1.6.L153.90", 2160, 3840),
                        ),
                    dashAudios = emptyList(),
                ),
            )
            updateUiState {
                it.copy(
                    aid = 1L,
                    cid = 11L,
                    mediaProfileState =
                        MediaProfileState(
                            qualityId = 120,
                            videoCodec = VideoCodec.AVC,
                            audio = Audio.A192K,
                        ),
                )
            }
            every { videoCapabilityProvider.isDecodable(match { it.codec == VideoCodec.AVC }) } returns false
            every { videoCapabilityProvider.isDecodable(match { it.codec == VideoCodec.HEVC }) } returns true
            // Given: 回退解析新地址要等测速，卡在这一步
            val ranking = CompletableDeferred<List<String>>()
            coEvery { cdnSelector.rank(any()) } coAnswers { ranking.await() }
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } coAnswers {
                delay(Long.MAX_VALUE)
                error("unreachable")
            }

            getVideoPlayerListener().onVideoDecodeUnsupported()
            runCurrent()

            // When: 用户切到了第二集，回退这才解析完
            viewModel.playNewVideo(VideoListItem(aid = 2L, cid = 22L, title = "第二集"))
            runCurrent()
            ranking.complete(listOf("https://cdn.example/v.m4s"))
            advanceUntilIdle()

            // Then: 旧视频的地址不能拿出来重播，否则刚切过去的新视频被顶掉
            verify(exactly = 0) { mockPlayer.playUrl(any(), any()) }
        }

    @Test
    fun `quality change keeps a paused video paused`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 42_000L
            setPlayData(
                PlayData(
                    dashVideos = listOf(dashVideo(120, 7, "avc1.640034", 2160, 3840)),
                    dashAudios = listOf(dashAudio(30280)),
                ),
            )
            // Given: 暂停着打开菜单换画质
            viewModel.pausePlayback()

            // When
            viewModel.updateMediaProfile(MediaProfileSettingAction.SetQuality(120))
            advanceUntilIdle()

            // Then: 换完还停在暂停
            verify { mockPlayer.playUrl(any(), any()) }
            verify(exactly = 0) { mockPlayer.start() }
            assertThat(viewModel.uiState.value.playerState).isEqualTo(PlayerState.Paused)
        }

    @Test
    fun `retry after a failed episode switch does not resume from the previous episode`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 300_000L
            setLoadedVideo(aid = 1L, cid = 11L)
            setSeekerTime(300_000L)
            // Given: 已经切到第二集，新地址还没解析出来就失败了
            updateUiState { it.copy(aid = 2L, cid = 22L) }
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } coAnswers {
                delay(Long.MAX_VALUE)
                error("unreachable")
            }

            // When
            viewModel.retryPlayback()
            runCurrent()

            // Then: 5 分钟是上一集的进度，不能当成第二集的续播点
            assertThat(viewModel.uiState.value.lastPlayed).isEqualTo(0)
        }

    @Test
    fun `retry keeps the position when the player holds the current video`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.currentPosition } returns 300_000L
            setLoadedVideo(aid = 1L, cid = 11L)
            setSeekerTime(290_000L)
            updateUiState { it.copy(aid = 1L, cid = 11L) }
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } coAnswers {
                delay(Long.MAX_VALUE)
                error("unreachable")
            }

            viewModel.retryPlayback()
            runCurrent()

            // 历史接口和 UiState 以秒保存进度
            assertThat(viewModel.uiState.value.lastPlayed).isEqualTo(300)
        }

    @Test
    fun `play key after the video ended replays from the start`() =
        runTest(testDispatcher) {
            setVideoPlayer(mockPlayer)
            every { mockPlayer.isPlaying } returns false
            // Given: 播放结束（ActionAfterPlay.Pause，或取消连播之后）
            getVideoPlayerListener().onEnd()
            assertThat(viewModel.uiState.value.playerState).isEqualTo(PlayerState.Ended)

            // When
            viewModel.togglePlayPause()

            // Then: 播完的播放器停在末尾，要先回到开头才播得动
            verifyOrder {
                mockPlayer.seekTo(0)
                mockPlayer.start()
            }
            assertThat(viewModel.wantsPlayback).isTrue()
        }

    @Test
    fun `playNewVideo resets the seeker so left right cannot seek on the previous timeline`() =
        runTest(testDispatcher) {
            setSeekerTime(300_000L)
            setSeekerDuration(600_000L)
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } coAnswers {
                delay(Long.MAX_VALUE)
                error("unreachable")
            }

            viewModel.playNewVideo(VideoListItem(aid = 2L, cid = 22L, title = "第二集"))
            runCurrent()

            assertThat(viewModel.seekerState.value.currentTime).isEqualTo(0L)
            assertThat(viewModel.seekerState.value.totalDuration).isEqualTo(0L)
        }

    // ── HDR 画质开关 ─────────────────────────────────────────────

    /** HDR 真彩（qn=125，HEVC）+ 1080P（qn=80，AVC）两条流。 */
    private fun hdrPlayData() =
        PlayData(
            dashVideos =
                listOf(
                    dashVideo(125, 12, "hev1.1.6.L120.90"),
                    dashVideo(80, 7, "avc1.640028"),
                ),
            dashAudios = listOf(dashAudio(30280)),
        )

    @Test
    fun `loadPlaybackConfig keeps hdr qualities when the user left hdr on`() =
        runTest(testDispatcher) {
            every { Prefs.hdrQualityEnabled } returns true
            // 默认分辨率 8K：不高于它的最高档就是 HDR（qn=125），和用户反馈的现象一致
            every { Prefs.defaultQuality } returns Resolution.R8K
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } returns hdrPlayData()

            loadPlaybackConfigForTest(aid = 1L, cid = 2L)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertThat(state.availableQuality.keys).containsExactly(125, 80)
            assertThat(state.mediaProfileState.qualityId).isEqualTo(125)
            assertThat(state.mediaProfileState.videoCodec).isEqualTo(VideoCodec.HEVC)
        }

    @Test
    fun `loadPlaybackConfig drops hdr qualities and picks the best sdr when hdr is off`() =
        runTest(testDispatcher) {
            every { Prefs.hdrQualityEnabled } returns false
            every { Prefs.defaultQuality } returns Resolution.R8K
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } returns hdrPlayData()

            loadPlaybackConfigForTest(aid = 1L, cid = 2L)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            // HDR 档不进分辨率列表；默认画质落到默认分辨率下最好的 SDR 档
            assertThat(state.availableQuality.keys).containsExactly(80)
            assertThat(state.mediaProfileState.qualityId).isEqualTo(80)
            assertThat(state.mediaProfileState.videoCodec).isEqualTo(VideoCodec.AVC)
        }

    @Test
    fun `loadPlaybackConfig drops dolby vision along with hdr when hdr is off`() =
        runTest(testDispatcher) {
            every { Prefs.hdrQualityEnabled } returns false
            every { Prefs.defaultQuality } returns Resolution.R8K
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } returns
                PlayData(
                    dashVideos =
                        listOf(
                            dashVideo(126, 12, "dvhe.05.01"),
                            dashVideo(116, 12, "hev1.1.6.L120.90"),
                            dashVideo(80, 7, "avc1.640028"),
                        ),
                    dashAudios = listOf(dashAudio(30280)),
                )

            loadPlaybackConfigForTest(aid = 1L, cid = 2L)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertThat(state.availableQuality.keys).containsExactly(116, 80)
            assertThat(state.mediaProfileState.qualityId).isEqualTo(116)
        }

    @Test
    fun `loadPlaybackConfig with hdr off does not announce a decode fallback`() =
        runTest(testDispatcher) {
            // 用户自己关的 HDR 不是设备降档，不该弹「当前设备不支持 HDR」之类的提示
            every { Prefs.hdrQualityEnabled } returns false
            every { Prefs.defaultQuality } returns Resolution.R8K
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } returns hdrPlayData()

            viewModel.uiEffect.test {
                loadPlaybackConfigForTest(aid = 1L, cid = 2L)
                advanceUntilIdle()

                expectNoEvents()
            }
        }

    // ── 章节与跳过片头 / 片尾 ─────────────────────────────────

    /** 片头 0–90 秒、片尾 1430–1480 秒，总时长按 10 分钟算。 */
    private fun introAndOutro() =
        SkipRanges(
            intro = SkipRange(startMs = 0L, endMs = 90_000L),
            outro = SkipRange(startMs = 1_430_000L, endMs = 1_480_000L),
        )

    private fun chapters() =
        listOf(
            VideoViewPoint(type = 2, from = 0f, to = 27f, content = "开场"),
            VideoViewPoint(type = 2, from = 27f, to = 63f, content = "正片"),
        )

    /** 播放器报出的位置与时长；进度轮询每 [PlayerConstants.SEEKER_UPDATE_INTERVAL_MS] 读一次。 */
    private fun playerReports(
        positionMs: Long,
        durationMs: Long = 600_000L,
    ) {
        every { mockPlayer.currentPosition } returns positionMs
        every { mockPlayer.duration } returns durationMs
        every { mockPlayer.bufferedPercentage } returns 0
    }

    /**
     * 像真播放器一样记住 seek：跳过片头后再轮询到的位置就是片头结束处。
     *
     * @return 当前位置（毫秒），用例可以随时改它来模拟播放推进
     */
    private fun playerReportsLive(initialPositionMs: Long): MutableStateFlow<Long> {
        val position = MutableStateFlow(initialPositionMs)
        every { mockPlayer.currentPosition } answers { position.value }
        every { mockPlayer.duration } returns 600_000L
        every { mockPlayer.bufferedPercentage } returns 0
        every { mockPlayer.seekTo(any()) } answers { position.value = firstArg() }
        return position
    }

    /** 启动进度轮询（onReady）并走过一拍，让 ViewModel 读到播放器位置。 */
    private fun TestScope.tickSeeker() {
        getVideoPlayerListener().onReady()
        advanceTimeBy(PlayerConstants.SEEKER_UPDATE_INTERVAL_MS)
        runCurrent()
    }

    /** 再走一拍。 */
    private fun TestScope.tickSeekerAgain() {
        advanceTimeBy(PlayerConstants.SEEKER_UPDATE_INTERVAL_MS)
        runCurrent()
    }

    @Test
    fun `loadVideoDetail copies chapters from the detail`() =
        runPlayerTest {
            val detail = fakeVideoDetail(cid = 111L)
            every { detail.viewPoints } returns chapters()
            every { videoInfoRepository.videoDetail } returns MutableStateFlow(detail)
            updateUiState { it.copy(aid = 10L) }

            viewModel.loadVideoDetail(aid = 10)

            assertThat(viewModel.uiState.value.viewPoints).isEqualTo(chapters())
        }

    @Test
    fun `pgc episode loads skip ranges after the detail reveals its episode id`() =
        runPlayerTest {
            currentDetailIs(detailRedirectingToEpisode(epid = 62780))
            coEvery { videoInfoRepository.getPgcEpisodes(62780, BiliApiType.Web) } returns gourdBrothersEpisodes()
            coEvery { videoInfoRepository.getPgcSkipRanges(62780, 0) } returns introAndOutro()

            initSession(aid = 10, cid = 111L)
            viewModel.loadVideoDetail(aid = 10)
            runCurrent()

            assertThat(viewModel.uiState.value.skipRanges).isEqualTo(introAndOutro())
        }

    @Test
    fun `skip ranges that arrive after switching to another video are discarded`() =
        runPlayerTest {
            currentDetailIs(detailRedirectingToEpisode(epid = 1))
            val pending = CompletableDeferred<SkipRanges>()
            coEvery { videoInfoRepository.getPgcSkipRanges(1, 0) } coAnswers { pending.await() }
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } coAnswers {
                delay(Long.MAX_VALUE)
                error("unreachable")
            }
            initSession(aid = 10, cid = 111L)
            viewModel.loadVideoDetail(aid = 10)
            runCurrent()
            coVerify(exactly = 1) { videoInfoRepository.getPgcSkipRanges(1, 0) }

            // 切到一部普通视频：上一集的范围还在路上
            viewModel.playNewVideo(VideoListItem(aid = 20L, cid = 222L, title = "other"))
            pending.complete(introAndOutro())
            runCurrent()

            assertThat(viewModel.uiState.value.skipRanges).isEqualTo(SkipRanges.EMPTY)
        }

    @Test
    fun `entering the intro range seeks to its end and tips`() =
        runPlayerTest {
            setVideoPlayer(mockPlayer)
            playerReportsLive(initialPositionMs = 30_000L)
            updateUiState { it.copy(aid = 100L, cid = 200L, epid = 300, skipRanges = introAndOutro()) }

            tickSeeker()

            verify(exactly = 1) { mockPlayer.seekTo(90_000L) }
            // 进度条立刻跟到片头结束处，不会先画出片头里的位置
            assertThat(viewModel.seekerState.value.currentTime).isEqualTo(90_000L)
            assertThat(viewModel.uiState.value.shortcutTipText).isEqualTo("已跳过片头")
        }

    @Test
    fun `the intro is skipped only once per episode`() =
        runPlayerTest {
            setVideoPlayer(mockPlayer)
            // 播放器还没来得及跳过去，下一拍报的仍是片头里的位置
            playerReports(positionMs = 30_000L)
            updateUiState { it.copy(aid = 100L, cid = 200L, epid = 300, skipRanges = introAndOutro()) }

            tickSeeker()
            tickSeekerAgain()
            tickSeekerAgain()

            verify(exactly = 1) { mockPlayer.seekTo(90_000L) }
        }

    @Test
    fun `entering the outro range seeks to its end`() =
        runPlayerTest {
            setVideoPlayer(mockPlayer)
            playerReports(positionMs = 1_450_000L, durationMs = 1_480_000L)
            updateUiState { it.copy(aid = 100L, cid = 200L, epid = 300, skipRanges = introAndOutro()) }

            tickSeeker()

            verify(exactly = 1) { mockPlayer.seekTo(1_480_000L) }
            assertThat(viewModel.uiState.value.shortcutTipText).isEqualTo("已跳过片尾")
        }

    @Test
    fun `disabling skip intro in settings keeps playing through the intro`() =
        runPlayerTest {
            setVideoPlayer(mockPlayer)
            every { Prefs.skipIntro } returns false
            playerReports(positionMs = 30_000L)
            updateUiState { it.copy(aid = 100L, cid = 200L, epid = 300, skipRanges = introAndOutro()) }

            tickSeeker()

            verify(exactly = 0) { mockPlayer.seekTo(any()) }
            assertThat(viewModel.uiState.value.shortcutTipText).isNull()
        }

    @Test
    fun `seeking back into the intro by the user disables the auto skip for this episode`() =
        runPlayerTest {
            setVideoPlayer(mockPlayer)
            playerReports(positionMs = 30_000L)
            updateUiState { it.copy(aid = 100L, cid = 200L, epid = 300, skipRanges = introAndOutro()) }

            // 观众自己拖回片头里：这是明确的意图
            viewModel.seekToTime(10_000L)
            tickSeeker()

            verify(exactly = 1) { mockPlayer.seekTo(10_000L) }
            verify(exactly = 0) { mockPlayer.seekTo(90_000L) }
        }

    @Test
    fun `seeking into the body keeps the outro skip`() =
        runPlayerTest {
            setVideoPlayer(mockPlayer)
            playerReports(positionMs = 1_450_000L, durationMs = 1_480_000L)
            updateUiState { it.copy(aid = 100L, cid = 200L, epid = 300, skipRanges = introAndOutro()) }

            // 从片尾拖回正文：对片尾没有表达意见，之后播到片尾照样跳
            viewModel.seekToTime(600_000L)
            playerReports(positionMs = 600_000L, durationMs = 1_480_000L)
            tickSeeker()
            verify(exactly = 0) { mockPlayer.seekTo(1_480_000L) }

            playerReports(positionMs = 1_450_000L, durationMs = 1_480_000L)
            tickSeekerAgain()
            verify(exactly = 1) { mockPlayer.seekTo(1_480_000L) }
        }

    @Test
    fun `skip flags survive reloading the ranges of the same episode`() =
        runPlayerTest {
            setVideoPlayer(mockPlayer)
            playerReports(positionMs = 30_000L)
            updateUiState { it.copy(aid = 10L, cid = 111L, epid = 62780, skipRanges = introAndOutro()) }
            viewModel.seekToTime(10_000L)
            currentDetailIs(detailRedirectingToEpisode(epid = 62780))
            coEvery { videoInfoRepository.getPgcSkipRanges(62780, 0) } returns introAndOutro()

            // 同一集的详情又加载了一次（范围重取）：用户刚才的意图不能被重置
            viewModel.loadVideoDetail(aid = 10)
            runCurrent()
            assertThat(viewModel.uiState.value.skipRanges).isEqualTo(introAndOutro())
            tickSeeker()

            verify(exactly = 1) { mockPlayer.seekTo(10_000L) }
            verify(exactly = 0) { mockPlayer.seekTo(90_000L) }
        }

    @Test
    fun `playNewVideo resets chapters and skip ranges`() =
        runPlayerTest {
            coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } coAnswers {
                delay(Long.MAX_VALUE)
                error("unreachable")
            }
            updateUiState {
                it.copy(aid = 100L, cid = 200L, epid = 300, viewPoints = chapters(), skipRanges = introAndOutro())
            }

            viewModel.playNewVideo(VideoListItem(aid = 101L, cid = 201L, title = "next"))

            assertThat(viewModel.uiState.value.viewPoints).isEmpty()
            assertThat(viewModel.uiState.value.skipRanges).isEqualTo(SkipRanges.EMPTY)
        }

    // ── 定时关闭 ─────────────────────────────────────────────

    /** 让定时关闭按虚拟时钟计时。 */
    private fun TestScope.useVirtualClockForSleepTimer() {
        viewModel.now = { testScheduler.currentTime }
    }

    @Test
    fun `countdown publishes the remaining time every second and pauses at expiry`() =
        runPlayerTest {
            useVirtualClockForSleepTimer()
            setVideoPlayer(mockPlayer)
            wantPlayback()

            viewModel.uiEffect.test {
                viewModel.setSleepTimer(SleepTimerOption.M15)

                // 档位同时写回设置，作为下次打开播放器的默认值
                verify { Prefs.sleepTimerMinutes = 15 }
                assertThat(viewModel.sleepTimer.value)
                    .isEqualTo(SleepTimerState.Countdown(SleepTimerOption.M15, 900_000L))

                advanceTimeBy(1_000L)
                runCurrent()
                assertThat(viewModel.sleepTimer.value)
                    .isEqualTo(SleepTimerState.Countdown(SleepTimerOption.M15, 899_000L))

                // 走完剩下的时间：到点暂停、提示一句、状态归零
                advanceTimeBy(899_000L)
                runCurrent()
                assertThat(viewModel.sleepTimer.value).isEqualTo(SleepTimerState.Off)
                verify(exactly = 1) { mockPlayer.pause() }
                assertThat(expectMostRecentItem())
                    .isEqualTo(PlayerUiEffect.ShowToast("定时关闭时间到，已暂停播放"))
            }
        }

    @Test
    fun `countdown keeps running while paused and only tips at expiry`() =
        runPlayerTest {
            useVirtualClockForSleepTimer()
            setVideoPlayer(mockPlayer)
            viewModel.setSleepTimer(SleepTimerOption.M15)
            advanceTimeBy(600_000L)
            runCurrent()

            // 暂停中的播放器没有可停的东西：到点不调 pause，只提示
            advanceTimeBy(300_000L)
            runCurrent()
            assertThat(viewModel.sleepTimer.value).isEqualTo(SleepTimerState.Off)
            verify(exactly = 0) { mockPlayer.pause() }
        }

    @Test
    fun `expiry while paused tips without pausing`() =
        runPlayerTest {
            useVirtualClockForSleepTimer()
            setVideoPlayer(mockPlayer)

            viewModel.uiEffect.test {
                viewModel.setSleepTimer(SleepTimerOption.M30)
                advanceTimeBy(1_800_000L)
                runCurrent()

                verify(exactly = 0) { mockPlayer.pause() }
                assertThat(expectMostRecentItem()).isEqualTo(PlayerUiEffect.ShowToast("定时关闭时间到"))
                assertThat(viewModel.sleepTimer.value).isEqualTo(SleepTimerState.Off)
            }
        }

    @Test
    fun `turning the timer off cancels a running countdown`() =
        runPlayerTest {
            useVirtualClockForSleepTimer()
            setVideoPlayer(mockPlayer)
            wantPlayback()
            viewModel.setSleepTimer(SleepTimerOption.M15)
            advanceTimeBy(5_000L)
            runCurrent()

            viewModel.setSleepTimer(SleepTimerOption.OFF)
            verify { Prefs.sleepTimerMinutes = 0 }
            assertThat(viewModel.sleepTimer.value).isEqualTo(SleepTimerState.Off)

            advanceTimeBy(20 * 60_000L)
            runCurrent()
            verify(exactly = 0) { mockPlayer.pause() }
        }

    @Test
    fun `choosing another duration restarts the countdown from full`() =
        runPlayerTest {
            useVirtualClockForSleepTimer()
            setVideoPlayer(mockPlayer)
            viewModel.setSleepTimer(SleepTimerOption.M15)
            advanceTimeBy(10 * 60_000L)
            runCurrent()
            assertThat(viewModel.sleepTimer.value)
                .isEqualTo(SleepTimerState.Countdown(SleepTimerOption.M15, 300_000L))

            viewModel.setSleepTimer(SleepTimerOption.M60)
            assertThat(viewModel.sleepTimer.value)
                .isEqualTo(SleepTimerState.Countdown(SleepTimerOption.M60, 3_600_000L))
            verify { Prefs.sleepTimerMinutes = 60 }
        }

    @Test
    fun `end of episode stops looping and auto play next`() =
        runPlayerTest {
            setVideoPlayer(mockPlayer)
            every { Prefs.actionAfterPlay } returns ActionAfterPlay.PlayNext
            updateUiState { it.copy(aid = 100L, cid = 200L, isLooping = true) }
            viewModel.setSleepTimer(SleepTimerOption.END_OF_EPISODE)
            assertThat(viewModel.sleepTimer.value).isEqualTo(SleepTimerState.EndOfEpisode)
            verify { Prefs.sleepTimerMinutes = -1 }

            viewModel.uiEffect.test {
                viewModel.onPlaybackEnded()
                runCurrent()

                // 循环会 seek 回开头、连播会起倒计时：两者都不该发生
                verify(exactly = 0) { mockPlayer.seekTo(any()) }
                assertThat(viewModel.uiState.value.showSkipToNextEp).isFalse()
                assertThat(viewModel.sleepTimer.value).isEqualTo(SleepTimerState.Off)
                assertThat(expectMostRecentItem()).isEqualTo(PlayerUiEffect.ShowToast("定时关闭：本集播放结束，不再连播"))
            }
        }

    @Test
    fun `end of episode applies once`() =
        runPlayerTest {
            setVideoPlayer(mockPlayer)
            every { Prefs.actionAfterPlay } returns ActionAfterPlay.Exit
            viewModel.setSleepTimer(SleepTimerOption.END_OF_EPISODE)

            viewModel.uiEffect.test {
                viewModel.onPlaybackEnded()
                runCurrent()
                expectMostRecentItem()

                // 第二次播完是普通结束：按「播放结束动作」退出
                viewModel.onPlaybackEnded()
                runCurrent()
                assertThat(expectMostRecentItem()).isEqualTo(PlayerUiEffect.FinishActivity)
            }
        }

    @Test
    fun `init starts the timer saved in settings`() {
        every { Prefs.sleepTimerMinutes } returns 30

        viewModel.init(
            aid = 100L,
            cid = 200L,
            epid = null,
            title = "Video",
            lastPlayed = 0,
            fromSeason = false,
            subType = 0,
            seasonId = 0,
            authorName = "",
        )

        val state = viewModel.sleepTimer.value
        assertThat(state).isInstanceOf(SleepTimerState.Countdown::class.java)
        assertThat((state as SleepTimerState.Countdown).option).isEqualTo(SleepTimerOption.M30)
        runCatching { viewModel.viewModelScope.cancel() }
    }

    @Test
    fun `init without a saved timer leaves the timer off`() {
        every { Prefs.sleepTimerMinutes } returns 0

        viewModel.init(
            aid = 100L,
            cid = 200L,
            epid = null,
            title = "Video",
            lastPlayed = 0,
            fromSeason = false,
            subType = 0,
            seasonId = 0,
            authorName = "",
        )

        assertThat(viewModel.sleepTimer.value).isEqualTo(SleepTimerState.Off)
        runCatching { viewModel.viewModelScope.cancel() }
    }

    // ── 倍速记忆 ─────────────────────────────────────────────

    @Test
    fun `selecting a preset speed in the menu remembers it as the default`() =
        runPlayerTest {
            setVideoPlayer(mockPlayer)

            viewModel.selectPlaySpeed(1.5f)

            assertThat(viewModel.uiState.value.playSpeed).isEqualTo(1.5f)
            verify { mockPlayer.speed = 1.5f }
            verify { Prefs.defaultPlaySpeed = PlaySpeed.X1_5 }
        }

    @Test
    fun `a temporary speed such as long press is applied but not remembered`() =
        runPlayerTest {
            setVideoPlayer(mockPlayer)

            viewModel.selectPlaySpeed(1.25f)
            viewModel.selectPlaySpeed(3f)

            assertThat(viewModel.uiState.value.playSpeed).isEqualTo(3f)
            // 只有预设的 1.25x 被记住；3x 不是档位
            verify(exactly = 1) { Prefs.defaultPlaySpeed = any() }
            verify(exactly = 1) { Prefs.defaultPlaySpeed = PlaySpeed.X1_25 }
        }

    // ── 投屏指令与回报（CastCommandBus）────────────────────────────

    /** 走一遍 init（投屏桥接在那里挂上）并装上播放器。 */
    private fun TestScope.startPlayerWithCast() {
        viewModel.init(
            aid = 100L,
            cid = 200L,
            epid = null,
            title = "Test Video",
            lastPlayed = 0,
            fromSeason = false,
            subType = 0,
            seasonId = 0,
            authorName = "TestUP",
        )
        setVideoPlayer(mockPlayer)
        runCurrent()
    }

    @Test
    fun `cast pause and resume drive the player like the remote`() =
        runPlayerTest {
            startPlayerWithCast()

            castBus.emit(CastCommand.Pause)
            runCurrent()

            verify(exactly = 1) { mockPlayer.pause() }
            assertThat(viewModel.wantsPlayback).isFalse()

            castBus.emit(CastCommand.Resume)
            runCurrent()

            verify(exactly = 1) { mockPlayer.start() }
            assertThat(viewModel.wantsPlayback).isTrue()
        }

    @Test
    fun `cast seek moves to the given seconds`() =
        runPlayerTest {
            startPlayerWithCast()

            castBus.emit(CastCommand.Seek(positionSec = 90L))
            runCurrent()

            verify(exactly = 1) { mockPlayer.seekTo(90_000L) }
            assertThat(viewModel.seekerState.value.currentTime).isEqualTo(90_000L)
        }

    @Test
    fun `cast stop closes the player page and play commands are left to navigation`() =
        runPlayerTest {
            startPlayerWithCast()

            viewModel.uiEffect.test {
                castBus.emit(CastCommand.Stop)
                runCurrent()
                assertThat(awaitItem()).isEqualTo(PlayerUiEffect.FinishActivity)
            }

            castBus.emit(CastCommand.PlayVideo(aid = 1L, cid = 2L, epid = 0))
            castBus.emit(CastCommand.PlayLive(roomId = 3L))
            castBus.emit(CastCommand.SetDanmaku(open = true))
            runCurrent()

            verify(exactly = 0) { mockPlayer.pause() }
            verify(exactly = 0) { mockPlayer.seekTo(any()) }
        }

    @Test
    fun `player state changes are reported to the phone once per change`() =
        runPlayerTest {
            castBus.reports.test {
                startPlayerWithCast()
                assertThat(awaitItem()).isEqualTo(CastReport.PlayState(CastPlayState.Loading))

                getVideoPlayerListener().onPlay()
                runCurrent()
                assertThat(awaitItem()).isEqualTo(CastReport.PlayState(CastPlayState.Playing))

                viewModel.pausePlayback()
                runCurrent()
                assertThat(awaitItem()).isEqualTo(CastReport.PlayState(CastPlayState.Paused))

                // 同一个状态不再重复报
                viewModel.pausePlayback()
                runCurrent()
                expectNoEvents()
            }
        }

    @Test
    fun `progress is reported in whole seconds while a phone is listening`() =
        runPlayerTest {
            startPlayerWithCast()
            playerReports(positionMs = 30_400L, durationMs = 600_000L)
            getVideoPlayerListener().onReady()

            castBus.reports.test {
                advanceTimeBy(PlayerConstants.SEEKER_UPDATE_INTERVAL_MS)
                runCurrent()
                assertThat(awaitItem()).isEqualTo(CastReport.Progress(durationSec = 600L, positionSec = 30L))

                // 同一秒内的下一拍不重复报
                advanceTimeBy(PlayerConstants.SEEKER_UPDATE_INTERVAL_MS)
                runCurrent()
                expectNoEvents()

                playerReports(positionMs = 31_000L, durationMs = 600_000L)
                advanceTimeBy(PlayerConstants.SEEKER_UPDATE_INTERVAL_MS)
                runCurrent()
                assertThat(awaitItem()).isEqualTo(CastReport.Progress(durationSec = 600L, positionSec = 31L))
            }
        }

    // ── 「播放全部」的队列 ───────────────────────────────────────────

    @Test
    fun `a play queue keeps going even when the action after play is pause`() =
        runPlayerTest {
            // 点了「播放全部」就是要一路播下去，不看全局的「播放结束动作」
            every { Prefs.actionAfterPlay } returns ActionAfterPlay.Pause
            playQueue.value = PlayQueue(title = "收藏夹", order = PlayQueueOrder.Sequential)
            playingFrom(
                playlist = listOf(VideoListItem(aid = 1L, cid = 100L, title = "current"), followingVideo()),
                aid = 1L,
                cid = 100L,
                epid = null,
            )

            viewModel.checkAndPlayNext()
            runCurrent()

            // 和「播放下一集」一样：倒计时里先把下一项的地址取回来
            coVerify(exactly = 1) {
                videoPlayRepository.getPlayData(aid = 8L, cid = 800L, preferApiType = any())
            }
            coVerify(exactly = 1) { videoInfoRepository.extendPlayQueue(1L) }
        }

    @Test
    fun `a play queue leaves the player once its last video has been played`() =
        runPlayerTest {
            every { Prefs.actionAfterPlay } returns ActionAfterPlay.Pause
            playQueue.value = PlayQueue(title = "稍后再看", order = PlayQueueOrder.Reverse)
            playingFrom(
                playlist = listOf(VideoListItem(aid = 1L, cid = 100L, title = "only one")),
                aid = 1L,
                cid = 100L,
                epid = null,
            )

            viewModel.uiEffect.test {
                viewModel.checkAndPlayNext()
                runCurrent()

                // 不看「播放结束动作：暂停」，队列播完就退出播放器
                assertThat(awaitItem()).isEqualTo(PlayerUiEffect.FinishActivity)
            }
        }

    @Test
    fun `the next page of a play queue is added before the queue counts as finished`() =
        runPlayerTest {
            every { Prefs.actionAfterPlay } returns ActionAfterPlay.Pause
            playQueue.value = PlayQueue(title = "收藏夹", order = PlayQueueOrder.Sequential)
            val playlist = MutableStateFlow(listOf(VideoListItem(aid = 1L, cid = 100L, title = "current")))
            playingFrom(playlist = playlist.value, aid = 1L, cid = 100L, epid = null)
            // 播得比补页快：找后一项的时候下一页才补进来
            every { videoInfoRepository.videoList } returns playlist
            coEvery { videoInfoRepository.extendPlayQueue(1L) } coAnswers {
                playlist.value = playlist.value + followingVideo()
                true
            }

            viewModel.checkAndPlayNext()
            runCurrent()

            coVerify(exactly = 1) { videoInfoRepository.extendPlayQueue(1L) }
            coVerify(exactly = 1) {
                videoPlayRepository.getPlayData(aid = 8L, cid = 800L, preferApiType = any())
            }
        }

    @Test
    fun `a bangumi episode inside a play queue does not bring in its season`() =
        runPlayerTest {
            // 平时会取整季分集替换播放列表；队列进行中选集列表就是队列，换了队列就接不回收藏夹的下一项
            playQueue.value = PlayQueue(title = "稍后再看", order = PlayQueueOrder.Sequential)
            every { videoInfoRepository.videoList } returns
                MutableStateFlow(listOf(VideoListItem(aid = 10, cid = 111L, title = "第 3 集", epid = 62780)))
            currentDetailIs(detailRedirectingToEpisode(epid = 62780))

            initSession(aid = 10, cid = 111L)
            viewModel.loadVideoDetail(aid = 10)
            runCurrent()

            coVerify(exactly = 0) { videoInfoRepository.getPgcEpisodes(any(), any()) }
        }

    @Test
    fun `without a play queue a bangumi episode still brings in its season`() =
        runPlayerTest {
            // 对照：没有队列时原来补整季分集的行为不变
            every { videoInfoRepository.videoList } returns
                MutableStateFlow(listOf(VideoListItem(aid = 10, cid = 111L, title = "第 3 集", epid = 62780)))
            currentDetailIs(detailRedirectingToEpisode(epid = 62780))
            coEvery { videoInfoRepository.getPgcEpisodes(62780, BiliApiType.Web) } returns null

            initSession(aid = 10, cid = 111L)
            viewModel.loadVideoDetail(aid = 10)
            runCurrent()

            coVerify(exactly = 1) { videoInfoRepository.getPgcEpisodes(62780, BiliApiType.Web) }
        }

    // ── 空降助手（跳过恰饭片段） ───────────────────────────────

    /** 打开空降助手：[mode] 决定跳过方式，[mask] 决定处理哪些类别。 */
    private fun enableSponsorBlock(
        mode: SponsorBlockMode,
        mask: Int = SponsorCategory.DEFAULT_MASK,
    ) {
        every { Prefs.sponsorBlockMode } returns mode
        every { Prefs.sponsorBlockCategoryMask } returns mask
    }

    /** 一个分段；提交时视频长 10 分钟，与 [playerReports] 的默认时长一致。 */
    private fun sponsorSegment(
        id: String,
        startMs: Long,
        endMs: Long,
        category: SponsorCategory = SponsorCategory.Sponsor,
        videoDurationMs: Long = 600_000L,
    ) = SponsorSegment(
        id = id,
        category = category,
        startMs = startMs,
        endMs = endMs,
        videoDurationMs = videoDurationMs,
    )

    /** 让取流一直挂着：用例只关心空降助手，不等播放真的起来。 */
    private fun hangStreamLoading() {
        coEvery { videoPlayRepository.getPlayData(any(), any(), any()) } coAnswers {
            delay(Long.MAX_VALUE)
            error("unreachable")
        }
    }

    /** 社区节点对分 P [cid] 的应答由 [answer] 给出；别的分 P 一律回答没有分段。 */
    private fun nodeAnswersFor(
        cid: Long,
        answer: suspend () -> List<SponsorSegment>,
    ) {
        coEvery {
            videoInfoRepository.getSponsorSegments(bvid = any(), cid = any(), categories = any(), server = any())
        } coAnswers {
            if (secondArg<Long>() == cid) answer() else emptyList()
        }
    }

    /** 播放位置在分段里，播放器记住 seek。 */
    private fun playingInsideSegment(): MutableStateFlow<Long> {
        setVideoPlayer(mockPlayer)
        return playerReportsLive(initialPositionMs = 30_000L)
    }

    /** 装上播放器并报出位置；总时长 10 分钟。 */
    private fun playingAt(positionMs: Long) {
        setVideoPlayer(mockPlayer)
        playerReports(positionMs = positionMs)
    }

    /**
     * 走过一拍，并确认轮询真的读到了播放器的位置。
     * 没装播放器时轮询什么都不做，「不跳」就成了假通过。
     */
    private fun TestScope.tickAndExpectPosition(positionMs: Long) {
        tickSeeker()
        assertThat(viewModel.seekerState.value.currentTime).isEqualTo(positionMs)
    }

    @Test
    fun `sponsor segments are asked for once per video part`() =
        runPlayerTest {
            enableSponsorBlock(SponsorBlockMode.Auto)
            hangStreamLoading()
            nodeAnswersFor(111L) { listOf(sponsorSegment("a", 20_000L, 40_000L)) }

            initSession(aid = 10, cid = 111L)
            viewModel.loadVideoWithResources()
            runCurrent()
            // 重试、换画质都会重新经过加载入口：不能再去问节点一次
            viewModel.loadVideoWithResources()
            runCurrent()

            coVerify(exactly = 1) {
                videoInfoRepository.getSponsorSegments(
                    bvid = 10L.toBv(),
                    cid = 111L,
                    categories = SponsorCategory.fromMask(SponsorCategory.DEFAULT_MASK),
                    server = SponsorBlockServer.Primary,
                )
            }
            assertThat(
                viewModel.uiState.value.sponsorSegments
                    .map { it.id },
            ).containsExactly("a")
        }

    @Test
    fun `sponsor segments are asked for once the detail reveals the part`() =
        runPlayerTest {
            // 首页直进时路由不带分 P 号：等详情补上之后才能问，问的是补上的那个分 P
            enableSponsorBlock(SponsorBlockMode.Auto)
            hangStreamLoading()
            nodeAnswersFor(111L) { emptyList() }
            every { videoInfoRepository.videoDetail } returns MutableStateFlow(fakeVideoDetail(cid = 111L))

            initSession(aid = 10, cid = 0L)
            viewModel.loadVideoWithResources()
            runCurrent()
            coVerify(exactly = 0) { videoInfoRepository.getSponsorSegments(any(), any(), any(), any()) }

            viewModel.loadVideoDetail(aid = 10)
            runCurrent()

            coVerify(exactly = 1) { videoInfoRepository.getSponsorSegments(10L.toBv(), 111L, any(), any()) }
        }

    @Test
    fun `a disabled sponsor block never asks the node`() =
        runPlayerTest {
            hangStreamLoading()

            initSession(aid = 10, cid = 111L)
            viewModel.loadVideoWithResources()
            every { videoInfoRepository.videoDetail } returns MutableStateFlow(fakeVideoDetail(cid = 111L))
            viewModel.loadVideoDetail(aid = 10)
            runCurrent()

            coVerify(exactly = 0) { videoInfoRepository.getSponsorSegments(any(), any(), any(), any()) }
        }

    @Test
    fun `no category is requested when every category is switched off`() =
        runPlayerTest {
            // 仓库看到空集就不会去问节点（见 SponsorBlockRepositoryTest）
            enableSponsorBlock(SponsorBlockMode.Auto, mask = 0)
            hangStreamLoading()

            initSession(aid = 10, cid = 111L)
            viewModel.loadVideoWithResources()
            runCurrent()

            coVerify(exactly = 1) {
                videoInfoRepository.getSponsorSegments(10L.toBv(), 111L, emptySet(), SponsorBlockServer.Primary)
            }
        }

    @Test
    fun `auto mode skips a sponsor segment once and tips`() =
        runPlayerTest {
            enableSponsorBlock(SponsorBlockMode.Auto)
            // 播放器还没来得及跳过去，之后几拍报的仍是分段里的位置
            playingAt(30_000L)
            updateUiState {
                it.copy(aid = 100L, cid = 200L, sponsorSegments = listOf(sponsorSegment("a", 20_000L, 40_000L)))
            }

            tickSeeker()
            tickSeekerAgain()
            tickSeekerAgain()

            verify(exactly = 1) { mockPlayer.seekTo(40_000L) }
            assertThat(viewModel.uiState.value.shortcutTipText).isEqualTo("已跳过恰饭/赞助广告")
            assertThat(viewModel.uiState.value.sponsorSkipPrompt).isNull()
        }

    @Test
    fun `manual mode only prompts until the viewer confirms`() =
        runPlayerTest {
            enableSponsorBlock(SponsorBlockMode.Manual)
            val position = playingInsideSegment()
            val segment = sponsorSegment("a", 20_000L, 40_000L)
            updateUiState { it.copy(aid = 100L, cid = 200L, sponsorSegments = listOf(segment)) }

            tickSeeker()
            tickSeekerAgain()

            verify(exactly = 0) { mockPlayer.seekTo(any()) }
            assertThat(viewModel.uiState.value.sponsorSkipPrompt).isEqualTo(segment)
            assertThat(viewModel.uiState.value.shortcutTipText).isNull()

            // 确认键：跳到分段终点，提示收起；再按不会重复 seek
            viewModel.skipSponsorSegment()
            assertThat(position.value).isEqualTo(40_000L)
            assertThat(viewModel.uiState.value.sponsorSkipPrompt).isNull()
            assertThat(viewModel.uiState.value.shortcutTipText).isEqualTo("已跳过恰饭/赞助广告")
            viewModel.skipSponsorSegment()
            tickSeekerAgain()

            verify(exactly = 1) { mockPlayer.seekTo(40_000L) }
        }

    @Test
    fun `manual prompt follows the position and clears outside the segments`() =
        runPlayerTest {
            enableSponsorBlock(SponsorBlockMode.Manual)
            playingAt(10_000L)
            updateUiState {
                it.copy(
                    aid = 100L,
                    cid = 200L,
                    sponsorSegments =
                        listOf(
                            sponsorSegment("a", 20_000L, 40_000L),
                            sponsorSegment("b", 60_000L, 70_000L, category = SponsorCategory.SelfPromo),
                        ),
                )
            }

            tickAndExpectPosition(10_000L)
            assertThat(viewModel.uiState.value.sponsorSkipPrompt).isNull()

            playerReports(positionMs = 30_000L)
            tickSeekerAgain()
            assertThat(
                viewModel.uiState.value.sponsorSkipPrompt
                    ?.id,
            ).isEqualTo("a")

            playerReports(positionMs = 65_000L)
            tickSeekerAgain()
            assertThat(
                viewModel.uiState.value.sponsorSkipPrompt
                    ?.id,
            ).isEqualTo("b")

            playerReports(positionMs = 80_000L)
            tickSeekerAgain()
            assertThat(viewModel.uiState.value.sponsorSkipPrompt).isNull()

            verify(exactly = 0) { mockPlayer.seekTo(any()) }
        }

    @Test
    fun `skipping a segment without a prompt does nothing`() =
        runPlayerTest {
            enableSponsorBlock(SponsorBlockMode.Auto)
            playingAt(10_000L)
            updateUiState {
                it.copy(
                    aid = 100L,
                    cid = 200L,
                    sponsorSegments = listOf(sponsorSegment("a", 20_000L, 40_000L)),
                )
            }

            viewModel.skipSponsorSegment()

            verify(exactly = 0) { mockPlayer.seekTo(any()) }
        }

    @Test
    fun `seeking into a sponsor segment by the viewer disables skipping it`() =
        runPlayerTest {
            enableSponsorBlock(SponsorBlockMode.Auto)
            playingAt(10_000L)
            updateUiState {
                it.copy(
                    aid = 100L,
                    cid = 200L,
                    sponsorSegments = listOf(sponsorSegment("a", 20_000L, 40_000L)),
                )
            }

            // 观众自己拖进了恰饭片段：这是明确的意图，这一段不再跳
            viewModel.seekToTime(30_000L)
            playerReports(positionMs = 30_000L)
            tickAndExpectPosition(30_000L)

            verify(exactly = 1) { mockPlayer.seekTo(30_000L) }
            verify(exactly = 0) { mockPlayer.seekTo(40_000L) }
        }

    @Test
    fun `back to start keeps a sponsor segment at the beginning`() =
        runPlayerTest {
            enableSponsorBlock(SponsorBlockMode.Auto)
            playingAt(300_000L)
            updateUiState {
                it.copy(
                    aid = 100L,
                    cid = 200L,
                    sponsorSegments = listOf(sponsorSegment("a", 0L, 10_000L)),
                )
            }

            viewModel.backToStart()
            playerReports(positionMs = 0L)
            tickAndExpectPosition(0L)

            verify(exactly = 1) { mockPlayer.seekTo(0L) }
            verify(exactly = 0) { mockPlayer.seekTo(10_000L) }
        }

    @Test
    fun `segments recorded for another cut of the video are not skipped`() =
        runPlayerTest {
            enableSponsorBlock(SponsorBlockMode.Auto)
            playingAt(30_000L)
            // 提交这一段时视频长 5 分钟，现在是 10 分钟：起止已经对不上
            val stale = sponsorSegment("a", 20_000L, 40_000L, videoDurationMs = 300_000L)
            updateUiState { it.copy(aid = 100L, cid = 200L, sponsorSegments = listOf(stale)) }

            tickAndExpectPosition(30_000L)

            verify(exactly = 0) { mockPlayer.seekTo(any()) }
        }

    @Test
    fun `a category switched off while playing is no longer skipped`() =
        runPlayerTest {
            enableSponsorBlock(SponsorBlockMode.Auto, mask = SponsorCategory.Intro.mask)
            playingAt(30_000L)
            updateUiState {
                it.copy(
                    aid = 100L,
                    cid = 200L,
                    sponsorSegments =
                        listOf(
                            sponsorSegment("ad", 20_000L, 40_000L),
                            sponsorSegment("intro", 50_000L, 60_000L, category = SponsorCategory.Intro),
                        ),
                )
            }

            tickAndExpectPosition(30_000L)
            verify(exactly = 0) { mockPlayer.seekTo(any()) }

            playerReports(positionMs = 55_000L)
            tickSeekerAgain()
            verify(exactly = 1) { mockPlayer.seekTo(60_000L) }
            assertThat(viewModel.uiState.value.shortcutTipText).isEqualTo("已跳过片头")
        }

    @Test
    fun `turning sponsor block off while playing stops skipping and clears the prompt`() =
        runPlayerTest {
            enableSponsorBlock(SponsorBlockMode.Manual)
            playingAt(30_000L)
            updateUiState {
                it.copy(
                    aid = 100L,
                    cid = 200L,
                    sponsorSegments = listOf(sponsorSegment("a", 20_000L, 40_000L)),
                )
            }
            tickAndExpectPosition(30_000L)
            assertThat(viewModel.uiState.value.sponsorSkipPrompt).isNotNull()

            every { Prefs.sponsorBlockMode } returns SponsorBlockMode.Off
            tickSeekerAgain()

            assertThat(viewModel.uiState.value.sponsorSkipPrompt).isNull()
            verify(exactly = 0) { mockPlayer.seekTo(any()) }
        }

    @Test
    fun `switching to auto while a prompt is showing skips right away`() =
        runPlayerTest {
            enableSponsorBlock(SponsorBlockMode.Manual)
            playingInsideSegment()
            updateUiState {
                it.copy(
                    aid = 100L,
                    cid = 200L,
                    sponsorSegments = listOf(sponsorSegment("a", 20_000L, 40_000L)),
                )
            }
            tickSeeker()

            every { Prefs.sponsorBlockMode } returns SponsorBlockMode.Auto
            tickSeekerAgain()

            verify(exactly = 1) { mockPlayer.seekTo(40_000L) }
            assertThat(viewModel.uiState.value.sponsorSkipPrompt).isNull()
        }

    @Test
    fun `a segment inside the last second of the video is not skipped backwards`() =
        runPlayerTest {
            enableSponsorBlock(SponsorBlockMode.Auto)
            // 落点要离末尾留一秒，算下来反而早于当前位置：这时只记为处理过，不往回跳
            playingAt(599_600L)
            updateUiState {
                it.copy(
                    aid = 100L,
                    cid = 200L,
                    sponsorSegments = listOf(sponsorSegment("a", 599_500L, 599_900L)),
                )
            }

            tickAndExpectPosition(599_600L)
            tickSeekerAgain()

            verify(exactly = 0) { mockPlayer.seekTo(any()) }
        }

    @Test
    fun `an outro sponsor segment lands one second before the end`() =
        runPlayerTest {
            enableSponsorBlock(SponsorBlockMode.Auto)
            playingAt(590_000L)
            updateUiState {
                it.copy(
                    aid = 100L,
                    cid = 200L,
                    sponsorSegments = listOf(sponsorSegment("a", 585_000L, 600_000L)),
                )
            }

            tickSeeker()

            verify(exactly = 1) { mockPlayer.seekTo(599_000L) }
        }

    @Test
    fun `the intro skip wins when a sponsor segment lies inside the intro`() =
        runPlayerTest {
            enableSponsorBlock(SponsorBlockMode.Auto)
            playingAt(30_000L)
            updateUiState {
                it.copy(
                    aid = 100L,
                    cid = 200L,
                    epid = 300,
                    skipRanges = introAndOutro(),
                    sponsorSegments = listOf(sponsorSegment("a", 30_000L, 45_000L)),
                )
            }

            tickSeeker()

            // 播放器还报着旧位置（仍在恰饭分段里）：落点在片头终点之前，不能往回跳
            tickSeekerAgain()
            verify(exactly = 0) { mockPlayer.seekTo(45_000L) }
            verify(exactly = 1) { mockPlayer.seekTo(90_000L) }
        }

    @Test
    fun `after an auto skip a later segment is still skipped and a stale position cannot jump back`() =
        runPlayerTest {
            enableSponsorBlock(SponsorBlockMode.Auto)
            // 播放器记住 seek，位置跟着走
            val position = playingInsideSegment()
            updateUiState {
                it.copy(
                    aid = 100L,
                    cid = 200L,
                    sponsorSegments =
                        listOf(
                            sponsorSegment("a", 20_000L, 40_000L),
                            sponsorSegment("b", 60_000L, 70_000L),
                            sponsorSegment("c", 10_000L, 15_000L),
                        ),
                )
            }

            tickSeeker()
            assertThat(position.value).isEqualTo(40_000L)
            // 进度条立刻跟到分段终点，不会先画出分段里的位置
            assertThat(viewModel.seekerState.value.currentTime).isEqualTo(40_000L)

            position.value = 65_000L
            tickSeekerAgain()
            assertThat(position.value).isEqualTo(70_000L)

            verify(exactly = 1) { mockPlayer.seekTo(40_000L) }
            verify(exactly = 1) { mockPlayer.seekTo(70_000L) }
            verify(exactly = 0) { mockPlayer.seekTo(15_000L) }
        }

    @Test
    fun `a viewer seek lets auto skip jump again`() =
        runPlayerTest {
            enableSponsorBlock(SponsorBlockMode.Auto)
            val position = playingInsideSegment()
            updateUiState {
                it.copy(
                    aid = 100L,
                    cid = 200L,
                    sponsorSegments =
                        listOf(sponsorSegment("a", 20_000L, 40_000L), sponsorSegment("c", 10_000L, 15_000L)),
                )
            }
            tickSeeker()
            verify(exactly = 1) { mockPlayer.seekTo(40_000L) }

            // 观众拖回开头：之后再播到前面的分段照常跳
            viewModel.seekToTime(0L)
            position.value = 12_000L
            tickSeekerAgain()

            verify(exactly = 1) { mockPlayer.seekTo(15_000L) }
        }

    @Test
    fun `looping back to the start skips the segments again`() =
        runPlayerTest {
            enableSponsorBlock(SponsorBlockMode.Auto)
            val position = playingInsideSegment()
            position.value = 5_000L
            updateUiState {
                it.copy(
                    aid = 100L,
                    cid = 200L,
                    sponsorSegments =
                        listOf(sponsorSegment("a", 0L, 10_000L), sponsorSegment("b", 20_000L, 40_000L)),
                )
            }

            tickSeeker()
            assertThat(position.value).isEqualTo(10_000L)
            position.value = 25_000L
            tickSeekerAgain()
            assertThat(position.value).isEqualTo(40_000L)

            // 循环播放从头再来：上一遍跳过的这一遍照常跳
            position.value = 0L
            tickSeekerAgain()

            assertThat(position.value).isEqualTo(10_000L)
            verify(exactly = 2) { mockPlayer.seekTo(10_000L) }
            verify(exactly = 1) { mockPlayer.seekTo(40_000L) }
        }

    @Test
    fun `a small backwards jitter does not undo the handled segments`() =
        runPlayerTest {
            enableSponsorBlock(SponsorBlockMode.Auto)
            val position = playingInsideSegment()
            updateUiState {
                it.copy(aid = 100L, cid = 200L, sponsorSegments = listOf(sponsorSegment("a", 20_000L, 40_000L)))
            }

            tickSeeker()
            assertThat(position.value).isEqualTo(40_000L)

            // 播放器报的位置偶尔往回抖一两秒（换线重播、续播点的误差）：不算重播，不能再跳一次
            position.value = 38_000L
            tickSeekerAgain()

            verify(exactly = 1) { mockPlayer.seekTo(40_000L) }
        }

    @Test
    fun `sponsor segments that arrive after switching to another video are discarded`() =
        runPlayerTest {
            enableSponsorBlock(SponsorBlockMode.Auto)
            hangStreamLoading()
            val pending = CompletableDeferred<List<SponsorSegment>>()
            nodeAnswersFor(111L) { pending.await() }

            initSession(aid = 10, cid = 111L)
            viewModel.loadVideoWithResources()
            runCurrent()
            coVerify(exactly = 1) { videoInfoRepository.getSponsorSegments(10L.toBv(), 111L, any(), any()) }

            // 切到另一个视频：上一个视频的分段还在路上
            viewModel.playNewVideo(VideoListItem(aid = 20L, cid = 222L, title = "other"))
            runCurrent()
            coVerify(exactly = 1) { videoInfoRepository.getSponsorSegments(20L.toBv(), 222L, any(), any()) }
            pending.complete(listOf(sponsorSegment("a", 20_000L, 40_000L)))
            runCurrent()

            assertThat(viewModel.uiState.value.sponsorSegments).isEmpty()
        }

    @Test
    fun `sponsor segments are asked for again when the viewer comes back to a video`() =
        runPlayerTest {
            enableSponsorBlock(SponsorBlockMode.Auto)
            hangStreamLoading()
            nodeAnswersFor(111L) { listOf(sponsorSegment("a", 20_000L, 40_000L)) }

            initSession(aid = 10, cid = 111L)
            viewModel.loadVideoWithResources()
            runCurrent()
            viewModel.playNewVideo(VideoListItem(aid = 20L, cid = 222L, title = "other"))
            runCurrent()
            // 又切回原来的视频：按「重新播一次」算，重新问一次
            viewModel.playNewVideo(VideoListItem(aid = 10L, cid = 111L, title = "back"))
            runCurrent()

            coVerify(exactly = 2) { videoInfoRepository.getSponsorSegments(10L.toBv(), 111L, any(), any()) }
            assertThat(
                viewModel.uiState.value.sponsorSegments
                    .map { it.id },
            ).containsExactly("a")
        }

    @Test
    fun `a node without segments changes nothing`() =
        runPlayerTest {
            enableSponsorBlock(SponsorBlockMode.Auto)
            hangStreamLoading()
            playingAt(30_000L)
            nodeAnswersFor(111L) { emptyList() }

            initSession(aid = 10, cid = 111L)
            viewModel.loadVideoWithResources()
            runCurrent()
            tickAndExpectPosition(30_000L)

            assertThat(viewModel.uiState.value.sponsorSegments).isEmpty()
            assertThat(viewModel.uiState.value.sponsorSkipPrompt).isNull()
            verify(exactly = 0) { mockPlayer.seekTo(any()) }
        }

    @Test
    fun `playNewVideo resets sponsor segments and the prompt`() =
        runPlayerTest {
            hangStreamLoading()
            val segment = sponsorSegment("a", 20_000L, 40_000L)
            updateUiState {
                it.copy(aid = 100L, cid = 200L, sponsorSegments = listOf(segment), sponsorSkipPrompt = segment)
            }

            viewModel.playNewVideo(VideoListItem(aid = 101L, cid = 201L, title = "next"))

            assertThat(viewModel.uiState.value.sponsorSegments).isEmpty()
            assertThat(viewModel.uiState.value.sponsorSkipPrompt).isNull()
        }
}
