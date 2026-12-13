package dev.frost819.newbv.app.viewmodel.live

import androidx.compose.runtime.MutableState
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.viewModelScope
import androidx.media3.common.PlaybackException
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.data.danmaku.DanmakuFilterRepository
import dev.frost819.newbv.app.ui.state.live.LivePlayerState
import dev.frost819.newbv.app.ui.state.live.LivePlayerUiState
import dev.frost819.newbv.app.util.VideoCapabilityProvider
import dev.frost819.newbv.biliapi.http.BiliLiveHttpApi
import dev.frost819.newbv.biliapi.http.entity.BiliResponse
import dev.frost819.newbv.biliapi.http.entity.live.RoomInfoData
import dev.frost819.newbv.biliapi.http.entity.live.RoomInitData
import dev.frost819.newbv.biliapi.repositories.LivePlayInfo
import dev.frost819.newbv.biliapi.repositories.LivePlayLine
import dev.frost819.newbv.biliapi.repositories.LiveQuality
import dev.frost819.newbv.biliapi.repositories.LiveRepository
import dev.frost819.newbv.biliapi.websocket.LiveDataWebSocket
import dev.frost819.newbv.data.datastore.Prefs
import dev.frost819.newbv.player.AbstractVideoPlayer
import dev.frost819.newbv.player.VideoPlayerListener
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.io.IOException

/**
 * [LivePlayerViewModel] 断流恢复与播放意图的单元测试。
 *
 * 验证：断流后按退避间隔自动重新进房、次数用完才报错、稳定播放后次数清零；
 * 加载期间按过暂停的话流就绪后不自己播起来；房间信息不挡在起播前面；画质跨直播间记住。
 *
 * 整轮加载会连弹幕 WebSocket，这里把连接换成空流，不碰网络。
 * Prefs 初始化一次（换画质要写偏好），每个用例前 clear。
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LivePlayerRecoveryTest {
    private lateinit var testDispatcher: TestDispatcher

    private lateinit var liveRepository: LiveRepository
    private lateinit var viewModel: LivePlayerViewModel
    private lateinit var mockPlayer: AbstractVideoPlayer

    companion object {
        /** 测试房间的真实房间号。 */
        private const val ROOM = 123

        private lateinit var testDataStore: DataStore<Preferences>

        @JvmStatic
        @BeforeAll
        fun initPrefs() {
            Prefs.resetForTesting()
            val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
            val file = File.createTempFile("test_live_recovery", ".preferences_pb")
            file.deleteOnExit()
            testDataStore = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
            Prefs.init(testDataStore)
        }
    }

    @BeforeEach
    fun setUp() {
        // 每个用例一个新的调度器：上一个用例没收尾的延时任务不会漏进来
        testDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(testDispatcher)
        runBlocking { Prefs.clear() }
        liveRepository = mockk(relaxed = true)
        mockPlayer = mockk(relaxed = true)
        every { mockPlayer.isPlaying } returns false
        viewModel =
            LivePlayerViewModel(
                liveRepository,
                mockk(relaxed = true),
                mockk<VideoCapabilityProvider>(relaxed = true),
                mockk<DanmakuFilterRepository>(relaxed = true),
            )
        setVideoPlayer(mockPlayer)
        stubLiveRoom()
    }

    @AfterEach
    fun tearDown() {
        runCatching { viewModel.viewModelScope.cancel() }
        unmockkAll()
        Dispatchers.resetMain()
    }

    // ── 断流自动恢复 ────────────────────────────────────────

    @Test
    fun `a network error reconnects after a moment instead of failing`() =
        runTest(testDispatcher) {
            // Given: 正在播放，连接被掐断
            playingLine("url-1")

            // When
            listener().onError(IOException("connection reset"))
            runCurrent()

            // Then: 先不报错，转圈提示正在重连
            assertThat(state().playerState).isEqualTo(LivePlayerState.Loading)
            assertThat(state().isBuffering).isTrue()
            assertThat(state().reconnectAttempt).isEqualTo(1)
            verify(exactly = 0) { mockPlayer.playUrl(any()) }

            // When: 退避间隔过了
            advanceTimeBy(999)
            runCurrent()
            verify(exactly = 0) { mockPlayer.playUrl(any()) }
            advanceTimeBy(1)
            runCurrent()

            // Then: 重新进房、用新地址起播
            verify(exactly = 1) { mockPlayer.playUrl("url-reconnected") }
            assertThat(state().reconnectAttempt).isEqualTo(0)
        }

    @Test
    fun `a stream that keeps dropping gives up after the last attempt`() =
        runTest(testDispatcher) {
            // Given: 怎么重连都拿不到流
            playingLine("url-1")
            coEvery { liveRepository.getLivePlayInfo(ROOM, any()) } returns playInfo()

            // When: 第一次断流
            listener().onError(IOException("reset"))
            runCurrent()

            // Then: 1 秒后重连（第 1 次），失败；再等 2 秒重连（第 2 次），失败；再等 4 秒重连（第 3 次），失败
            advanceTimeBy(1_000)
            runCurrent()
            assertThat(state().reconnectAttempt).isEqualTo(2)
            assertThat(state().playerState).isEqualTo(LivePlayerState.Loading)
            advanceTimeBy(2_000)
            runCurrent()
            assertThat(state().reconnectAttempt).isEqualTo(3)
            assertThat(state().playerState).isEqualTo(LivePlayerState.Loading)
            coVerify(exactly = 2) { liveRepository.getLivePlayInfo(ROOM, any()) }

            // When: 最后一次也失败
            advanceTimeBy(4_000)
            runCurrent()

            // Then: 才报错，并且把重试按钮交还给用户
            coVerify(exactly = 3) { liveRepository.getLivePlayInfo(ROOM, any()) }
            assertThat(state().playerState).isEqualTo(LivePlayerState.Error("连接中断，请检查网络或切换线路"))
            assertThat(state().isBuffering).isFalse()
            assertThat(state().reconnectAttempt).isEqualTo(0)
        }

    @Test
    fun `the retry budget comes back once the stream has played stably`() =
        runTest(testDispatcher) {
            // Given: 断过一次，重连成功
            playingLine("url-1")
            listener().onError(IOException("reset"))
            advanceTimeBy(1_000)
            runCurrent()
            verify(exactly = 1) { mockPlayer.playUrl("url-reconnected") }

            // When: 稳定播放超过半分钟后又断，这次怎么都连不上
            advanceTimeBy(30_000)
            runCurrent()
            coEvery { liveRepository.getLivePlayInfo(ROOM, any()) } returns playInfo()
            listener().onError(IOException("reset"))
            runCurrent()

            // Then: 又是满满三次机会——从第 1 次数起、间隔从头算（1 秒、2 秒、4 秒），
            // 而不是接着上次的次数、隔 2 秒才重连
            assertThat(state().reconnectAttempt).isEqualTo(1)
            advanceTimeBy(999)
            runCurrent()
            assertThat(state().reconnectAttempt).isEqualTo(1)
            advanceTimeBy(1)
            runCurrent()
            assertThat(state().reconnectAttempt).isEqualTo(2)
            advanceTimeBy(2_000)
            runCurrent()
            assertThat(state().reconnectAttempt).isEqualTo(3)
            assertThat(state().playerState).isEqualTo(LivePlayerState.Loading)
            advanceTimeBy(4_000)
            runCurrent()
            assertThat(state().playerState)
                .isEqualTo(LivePlayerState.Error("连接中断，请检查网络或切换线路"))
        }

    @Test
    fun `a stream that drops before it is stable is not retried forever`() =
        runTest(testDispatcher) {
            // Given: 断过一次、重连成功，但还没稳定半分钟
            playingLine("url-1")
            listener().onError(IOException("reset"))
            advanceTimeBy(1_000)
            runCurrent()

            // When: 立刻又断，而且怎么都连不上
            coEvery { liveRepository.getLivePlayInfo(ROOM, any()) } returns playInfo()
            listener().onError(IOException("reset"))
            runCurrent()
            advanceTimeBy(2_000)
            runCurrent()
            advanceTimeBy(4_000)
            runCurrent()

            // Then: 接着上次的次数算，两次之后放弃——间隔是 2 秒、4 秒，再往后等也不会重连
            coVerify(exactly = 3) { liveRepository.getLivePlayInfo(ROOM, any()) }
            assertThat(state().playerState)
                .isEqualTo(LivePlayerState.Error("连接中断，请检查网络或切换线路"))
            advanceTimeBy(60_000)
            runCurrent()
            coVerify(exactly = 3) { liveRepository.getLivePlayInfo(ROOM, any()) }
        }

    @Test
    fun `decode errors are not retried`() =
        runTest(testDispatcher) {
            // Given: 换地址也救不了的错（解码失败）
            playingLine("url-1")

            // When
            listener().onError(IllegalStateException("decoder init failed"))
            advanceUntilIdle()

            // Then: 直接进错误态
            assertThat(state().playerState).isEqualTo(LivePlayerState.Error("播放失败，请稍后重试"))
            assertThat(state().reconnectAttempt).isEqualTo(0)
            coVerify(exactly = 0) { liveRepository.getLivePlayInfo(ROOM, any()) }
        }

    @Test
    fun `falling behind the live window after a long pause is retried`() {
        // HLS 直播暂停太久，播放器报落后于直播窗口：这个错误码不在网络类里，但重新进房就能回到窗口内
        assertThat(isRecoverableLiveError(PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW, isNetworkError = false))
            .isTrue()
        assertThat(isRecoverableLiveError(null, isNetworkError = true)).isTrue()
        // 解码、音频管线的错误换地址没用
        assertThat(
            isRecoverableLiveError(PlaybackException.ERROR_CODE_DECODING_FAILED, isNetworkError = false),
        ).isFalse()
        assertThat(
            isRecoverableLiveError(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED, isNetworkError = false),
        ).isFalse()
    }

    @Test
    fun `the stream ending reconnects`() =
        runTest(testDispatcher) {
            // 直播流不会正常播完：不是被掐了连接，就是主播下播了，都该重新进一次房
            playingLine("url-1")

            listener().onEnd()
            runCurrent()
            assertThat(state().playerState).isEqualTo(LivePlayerState.Loading)
            assertThat(state().reconnectAttempt).isEqualTo(1)

            advanceTimeBy(1_000)
            runCurrent()
            verify(exactly = 1) { mockPlayer.playUrl("url-reconnected") }
        }

    @Test
    fun `giving up on a stream that ended says the stream ended`() =
        runTest(testDispatcher) {
            // Given: 重连时发现主播已经下播
            playingLine("url-1")
            coEvery { liveRepository.getLivePlayInfo(ROOM, any()) } returns playInfo()
            coEvery { liveRepository.getRoomInit(any()) } returns roomInit(liveStatus = 0)

            // When
            listener().onEnd()
            runCurrent()
            advanceTimeBy(1_000)
            runCurrent()

            // Then: 直接说明原因，不再一遍遍重连——下播了就不必再去要流地址
            assertThat(state().playerState).isEqualTo(LivePlayerState.Error("主播暂时离开了，稍后再来看看"))
            coVerify(exactly = 0) { liveRepository.getLivePlayInfo(ROOM, any()) }
        }

    @Test
    fun `leaving the room cancels a pending reconnect`() =
        runTest(testDispatcher) {
            playingLine("url-1")
            listener().onError(IOException("reset"))
            runCurrent()

            viewModel.detachPlayer()
            advanceUntilIdle()

            coVerify(exactly = 0) { liveRepository.getLivePlayInfo(ROOM, any()) }
        }

    @Test
    fun `a manual line change starts the retry budget over`() =
        runTest(testDispatcher) {
            // Given: 已经连着失败了两次
            playingLine("url-1")
            coEvery { liveRepository.getLivePlayInfo(ROOM, any()) } returns playInfo()
            listener().onError(IOException("reset"))
            runCurrent()
            advanceTimeBy(1_000)
            runCurrent()
            advanceTimeBy(2_000)
            runCurrent()
            assertThat(state().reconnectAttempt).isEqualTo(3)

            // When: 用户自己换了一条线路
            coEvery { liveRepository.getLivePlayInfo(ROOM, any()) } returns playInfo("url-2")
            viewModel.changeLine(2)
            runCurrent()

            // Then: 计数清零；之后再断流又是从头三次机会
            assertThat(state().reconnectAttempt).isEqualTo(0)
            coEvery { liveRepository.getLivePlayInfo(ROOM, any()) } returns playInfo()
            listener().onError(IOException("reset"))
            runCurrent()
            advanceTimeBy(1_000)
            runCurrent()
            advanceTimeBy(2_000)
            runCurrent()
            assertThat(state().playerState).isEqualTo(LivePlayerState.Loading)
            advanceTimeBy(4_000)
            runCurrent()
            assertThat(state().playerState)
                .isEqualTo(LivePlayerState.Error("连接中断，请检查网络或切换线路"))
        }

    // ── 播放意图 ────────────────────────────────────────────

    @Test
    fun `pausing during the load keeps the stream paused once it is ready`() =
        runTest(testDispatcher) {
            // Given: 正在播第 2 条线路，换线时流地址迟迟不回来
            playingLine("url-1")
            val slowPlayInfo = CompletableDeferred<LivePlayInfo>()
            coEvery { liveRepository.getLivePlayInfo(ROOM, any()) } coAnswers
                { withContext(NonCancellable) { slowPlayInfo.await() } }
            viewModel.changeLine(2)
            runCurrent()

            // When: 加载期间用户按了暂停
            viewModel.togglePlayPause()
            verify(exactly = 1) { mockPlayer.pause() }

            // And: 流地址到了
            slowPlayInfo.complete(playInfo("url-slow"))
            runCurrent()

            // Then: 载入流，但不自己播起来
            verify(exactly = 1) { mockPlayer.playUrl("url-slow") }
            verify(exactly = 0) { mockPlayer.start() }
            listener().onReady()
            assertThat(state().playerState).isEqualTo(LivePlayerState.Paused)
            assertThat(state().isBuffering).isFalse()

            // When: 用户再按播放
            viewModel.togglePlayPause()

            // Then
            verify(exactly = 1) { mockPlayer.start() }
        }

    @Test
    fun `a reconnect while paused does not start playback either`() =
        runTest(testDispatcher) {
            // Given: 暂停着，连接被掐断
            playingLine("url-1")
            viewModel.togglePlayPause()

            // When
            listener().onError(IOException("reset"))
            advanceTimeBy(1_000)
            runCurrent()

            // Then: 重连照做，起播不做
            verify(exactly = 1) { mockPlayer.playUrl("url-reconnected") }
            verify(exactly = 0) { mockPlayer.start() }
        }

    @Test
    fun `pressing pause while buffering pauses instead of resuming`() =
        runTest(testDispatcher) {
            // Given: 重新缓冲中——此时 player.isPlaying 是 false，但用户要的是播放
            playingLine("url-1")
            every { mockPlayer.isPlaying } returns false
            updateUiState { it.copy(playerState = LivePlayerState.Playing, isBuffering = true) }

            // When
            viewModel.togglePlayPause()

            // Then
            verify(exactly = 1) { mockPlayer.pause() }
            verify(exactly = 0) { mockPlayer.start() }
            assertThat(state().playerState).isEqualTo(LivePlayerState.Paused)

            // 再按一次才是继续
            viewModel.togglePlayPause()
            verify(exactly = 1) { mockPlayer.start() }
        }

    @Test
    fun `play on the error screen re-enters the room`() =
        runTest(testDispatcher) {
            // Given: 已经放弃重连，停在错误页
            updateUiState {
                it.copy(roomId = ROOM.toLong(), playerState = LivePlayerState.Error("连接中断，请检查网络或切换线路"))
            }

            // When: 按了播放（媒体键或信息栏上的按钮，而不是去按重试）
            viewModel.togglePlayPause()
            advanceUntilIdle()

            // Then: 重新进房并起播
            coVerify(exactly = 1) { liveRepository.getRoomInit(ROOM) }
            verify(exactly = 1) { mockPlayer.playUrl("url-1") }
            verify(exactly = 1) { mockPlayer.start() }
        }

    // ── 进房 ────────────────────────────────────────────────

    @Test
    fun `room info does not hold up the stream`() =
        runTest(testDispatcher) {
            // Given: 房间信息迟迟不回来
            val slowRoomInfo = CompletableDeferred<RoomInfoData>()
            coEvery { liveRepository.getRoomInfo(ROOM) } coAnswers
                { withContext(NonCancellable) { slowRoomInfo.await() } }

            // When: 进房
            viewModel.init(roomId = ROOM.toLong(), title = "进房时的标题", cover = "")
            viewModel.loadLive(roomId = ROOM.toLong())
            runCurrent()

            // Then: 流已经起播，房间信息还在路上
            verify(exactly = 1) { mockPlayer.playUrl("url-1") }
            assertThat(state().playerState).isEqualTo(LivePlayerState.Loading)
            assertThat(state().title).isEqualTo("进房时的标题")

            // When: 房间信息到了
            slowRoomInfo.complete(roomInfo(title = "直播间的标题"))
            runCurrent()

            // Then
            assertThat(state().title).isEqualTo("直播间的标题")
        }

    @Test
    fun `room info from the load that was replaced is dropped`() =
        runTest(testDispatcher) {
            // Given: 第一次进房的房间信息迟迟不回来
            val staleRoomInfo = CompletableDeferred<RoomInfoData>()
            val freshRoomInfo = CompletableDeferred<RoomInfoData>()
            coEvery { liveRepository.getRoomInfo(ROOM) } coAnswers
                { withContext(NonCancellable) { staleRoomInfo.await() } }
            viewModel.init(roomId = ROOM.toLong(), title = "进房时的标题", cover = "")
            viewModel.loadLive(roomId = ROOM.toLong())
            runCurrent()

            // And: 用户刷新了，新一轮的房间信息另发了一个请求
            coEvery { liveRepository.getRoomInfo(ROOM) } coAnswers
                { withContext(NonCancellable) { freshRoomInfo.await() } }
            viewModel.refresh()
            runCurrent()

            // When: 上一轮的房间信息这时候才到
            staleRoomInfo.complete(roomInfo(title = "上一轮的标题"))
            runCurrent()

            // Then: 被丢弃，不能盖在刷新后的页面上
            assertThat(state().title).isEqualTo("进房时的标题")

            // When: 这一轮的房间信息到了
            freshRoomInfo.complete(roomInfo(title = "这一轮的标题"))
            runCurrent()

            // Then
            assertThat(state().title).isEqualTo("这一轮的标题")
        }

    @Test
    fun `room info failing does not stop the stream`() =
        runTest(testDispatcher) {
            // Given
            coEvery { liveRepository.getRoomInfo(ROOM) } throws IOException("timeout")

            // When
            viewModel.init(roomId = ROOM.toLong(), title = "进房时的标题", cover = "")
            viewModel.loadLive(roomId = ROOM.toLong())
            advanceUntilIdle()

            // Then: 照常起播，标题用进房时带进来的
            verify(exactly = 1) { mockPlayer.playUrl("url-1") }
            assertThat(state().playerState).isEqualTo(LivePlayerState.Loading)
            assertThat(state().title).isEqualTo("进房时的标题")
        }

    @Test
    fun `an offline room says so instead of failing to get the stream`() =
        runTest(testDispatcher) {
            // Given: 主播没开播（拿不到流地址）
            coEvery { liveRepository.getRoomInit(any()) } returns roomInit(liveStatus = 0)
            coEvery { liveRepository.getLivePlayInfo(ROOM, any()) } returns playInfo()

            // When
            viewModel.init(roomId = ROOM.toLong(), title = "", cover = "")
            viewModel.loadLive(roomId = ROOM.toLong())
            advanceUntilIdle()

            // Then
            assertThat(state().playerState).isEqualTo(LivePlayerState.Error("主播暂时离开了，稍后再来看看"))
        }

    @Test
    fun `no stream message tells apart closed hidden and password rooms`() {
        assertThat(noStreamMessage(roomInit(liveStatus = 0))).isEqualTo("主播暂时离开了，稍后再来看看")
        assertThat(noStreamMessage(roomInit(isLocked = true))).isEqualTo("直播间已被封禁")
        assertThat(noStreamMessage(roomInit(isHidden = true))).isEqualTo("直播间已被隐藏")
        assertThat(
            noStreamMessage(roomInit(encrypted = true, pwdVerified = false)),
        ).isEqualTo("直播间需要房主密码，暂不支持观看")
        // 密码已经验证过的加密房间是正常房间
        assertThat(
            noStreamMessage(roomInit(encrypted = true, pwdVerified = true, liveStatus = 0)),
        ).isEqualTo("主播暂时离开了，稍后再来看看")
        // 在播却拿不到流：原样说拿不到
        assertThat(noStreamMessage(roomInit(liveStatus = 1))).isEqualTo("获取直播流地址失败")
    }

    // ── 画质记忆 ────────────────────────────────────────────

    @Test
    fun `the quality picked in a room is remembered`() =
        runTest(testDispatcher) {
            // When
            viewModel.changeQuality(40_000)
            advanceUntilIdle()

            // Then
            assertThat(Prefs.liveQuality).isEqualTo(40_000)
        }

    @Test
    fun `a new room starts with the remembered quality`() =
        runTest(testDispatcher) {
            // Given: 上次在别的直播间选了蓝光
            Prefs.liveQuality = 40_000

            // When
            viewModel.init(roomId = ROOM.toLong(), title = "", cover = "")
            viewModel.loadLive(roomId = ROOM.toLong())
            advanceUntilIdle()

            // Then
            coVerify(exactly = 1) { liveRepository.getLivePlayInfo(ROOM, 40_000) }
        }

    @Test
    fun `the quality picked in this room wins over the remembered one`() =
        runTest(testDispatcher) {
            // Given
            Prefs.liveQuality = 40_000
            updateUiState { it.copy(realRoomId = ROOM, currentQuality = 10_000, playerState = LivePlayerState.Playing) }

            // When: 刷新
            viewModel.init(roomId = ROOM.toLong(), title = "", cover = "")
            viewModel.refresh()
            advanceUntilIdle()

            // Then
            coVerify(exactly = 1) { liveRepository.getLivePlayInfo(ROOM, 10_000) }
        }

    // ── Helpers ──────────────────────────────────────────────

    /** 让整轮加载走得通：房间在播、有一条线路、弹幕连接是空流。 */
    private fun stubLiveRoom() {
        coEvery { liveRepository.getRoomInit(any()) } returns roomInit()
        coEvery { liveRepository.getRoomInfo(ROOM) } returns roomInfo()
        coEvery { liveRepository.getAnchorCard(any()) } returns mockk(relaxed = true)
        coEvery { liveRepository.getLivePlayInfo(ROOM, any()) } returns playInfo("url-1")
        mockkObject(LiveDataWebSocket)
        every { LiveDataWebSocket.connectLiveEvent(any()) } returns emptyFlow()
        mockkObject(BiliLiveHttpApi)
        coEvery { BiliLiveHttpApi.getLiveDanmuHistory(any()) } returns
            BiliResponse(code = 0, message = "ok", data = null)
    }

    /** 把播放器放到「正在播 [line]」的位置上；之后的重新进房拿到的是另一条地址，便于区分。 */
    private fun playingLine(line: String) {
        updateUiState {
            it.copy(
                realRoomId = ROOM,
                currentQuality = 10_000,
                // 当前线路是第 2 条：重新进房后拿到的就是另一个地址，和最初的不混
                currentLine = 2,
                playerState = LivePlayerState.Playing,
                isBuffering = false,
            )
        }
        coEvery { liveRepository.getLivePlayInfo(ROOM, any()) } returns playInfo(line, "url-reconnected")
    }

    private fun roomInit(
        liveStatus: Int = 1,
        isLocked: Boolean = false,
        isHidden: Boolean = false,
        encrypted: Boolean = false,
        pwdVerified: Boolean = false,
    ): RoomInitData =
        mockk(relaxed = true) {
            every { this@mockk.roomId } returns ROOM
            every { this@mockk.liveStatus } returns liveStatus
            every { this@mockk.isLocked } returns isLocked
            every { this@mockk.isHidden } returns isHidden
            every { this@mockk.encrypted } returns encrypted
            every { this@mockk.pwdVerified } returns pwdVerified
        }

    private fun roomInfo(title: String = ""): RoomInfoData =
        mockk(relaxed = true) {
            every { this@mockk.title } returns title
        }

    /** 构造流信息：给定地址各算一条线路。不给地址就是拿不到流。 */
    private fun playInfo(vararg urls: String): LivePlayInfo =
        LivePlayInfo(
            currentQn = 100,
            qualities = listOf(LiveQuality(100, "原画")),
            lines = urls.mapIndexed { index, url -> LivePlayLine(order = index + 1, url = url) },
        )

    private fun listener(): VideoPlayerListener {
        val field = LivePlayerViewModel::class.java.getDeclaredField("videoPlayerListener")
        field.isAccessible = true
        return field.get(viewModel) as VideoPlayerListener
    }

    private fun state(): LivePlayerUiState = viewModel.uiState.value

    private fun setVideoPlayer(player: AbstractVideoPlayer?) {
        val field = LivePlayerViewModel::class.java.getDeclaredField("videoPlayer${'$'}delegate")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val delegate = field.get(viewModel) as MutableState<AbstractVideoPlayer?>
        delegate.value = player
    }

    private fun updateUiState(transform: (LivePlayerUiState) -> LivePlayerUiState) {
        val field = LivePlayerViewModel::class.java.getDeclaredField("_uiState")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val state = field.get(viewModel) as MutableStateFlow<LivePlayerUiState>
        state.value = transform(state.value)
    }
}
