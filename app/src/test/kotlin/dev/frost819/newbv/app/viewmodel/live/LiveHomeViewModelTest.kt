package dev.frost819.newbv.app.viewmodel.live

import androidx.lifecycle.viewModelScope
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.data.AccountRepositoryImpl
import dev.frost819.newbv.app.data.AccountUiState
import dev.frost819.newbv.biliapi.http.entity.live.FollowLiveResult
import dev.frost819.newbv.biliapi.http.entity.live.FollowLiveRoom
import dev.frost819.newbv.biliapi.repositories.LiveRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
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

/**
 * [LiveHomeViewModel] 里「我的关注」随账号变化的单元测试。
 *
 * 直播主页的 ViewModel 挂在首页的目的地上，不随退出登录重建：不盯着账号的话，
 * 列表里留着的还是上一个账号关注的主播。
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LiveHomeViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var liveRepository: LiveRepository
    private lateinit var accountRepository: AccountRepositoryImpl
    private lateinit var accountState: MutableStateFlow<AccountUiState>
    private lateinit var viewModel: LiveHomeViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        liveRepository = mockk(relaxed = true)
        accountRepository = mockk(relaxed = true)
        accountState = MutableStateFlow(AccountUiState())
        every { accountRepository.uiState } returns accountState
        coEvery { liveRepository.getFollowLive(any()) } returns
            FollowLiveResult(
                rooms = listOf(room(1L), room(2L, liveStatus = 0)),
                hasMore = false,
                total = 1,
            )
        viewModel = LiveHomeViewModel(liveRepository, accountRepository)
    }

    @AfterEach
    fun tearDown() {
        runCatching { viewModel.viewModelScope.cancel() }
        Dispatchers.resetMain()
    }

    @Test
    fun `logged out user gets an empty follow section without an error`() =
        runTest(testDispatcher) {
            // Given: 未登录
            // When: 直播页加载完
            advanceUntilIdle()

            // Then: 不请求、不报错，列表为空
            coVerify(exactly = 0) { liveRepository.getFollowLive(any()) }
            assertThat(viewModel.uiState.value.followItems).isEmpty()
            assertThat(viewModel.uiState.value.followError).isFalse()
            assertThat(viewModel.uiState.value.followLoading).isFalse()
        }

    @Test
    fun `follow list is reloaded when the account changes`() =
        runTest(testDispatcher) {
            // Given: 账号 1 已登录，关注列表已加载
            accountState.value = AccountUiState(isLogin = true, uid = 1L)
            advanceUntilIdle()
            coVerify(exactly = 1) { liveRepository.getFollowLive(any()) }

            // When: 换成账号 2
            coEvery { liveRepository.getFollowLive(any()) } returns
                FollowLiveResult(rooms = listOf(room(3L)), hasMore = false, total = 1)
            accountState.value = AccountUiState(isLogin = true, uid = 2L)
            advanceUntilIdle()

            // Then: 重新拉取，列表里是账号 2 关注的主播
            coVerify(exactly = 2) { liveRepository.getFollowLive(any()) }
            assertThat(
                viewModel.uiState.value.followItems
                    .map { it.roomId },
            ).containsExactly(3L)
        }

    @Test
    fun `logging out clears the follow list and drops a response still in flight`() =
        runTest(testDispatcher) {
            // Given: 账号 1 已登录，关注列表的请求还没回来
            accountState.value = AccountUiState(isLogin = true, uid = 1L)
            val pending = CompletableDeferred<FollowLiveResult>()
            coEvery { liveRepository.getFollowLive(any()) } coAnswers { pending.await() }
            runCurrent()

            // When: 退出登录，之后旧账号的请求才返回
            accountState.value = AccountUiState(isLogin = false, uid = 0L)
            runCurrent()
            pending.complete(FollowLiveResult(rooms = listOf(room(1L)), hasMore = false, total = 1))
            advanceUntilIdle()

            // Then: 列表清空，迟到的旧账号数据没有写回来
            assertThat(viewModel.uiState.value.followItems).isEmpty()
            assertThat(viewModel.uiState.value.followError).isFalse()
        }

    private fun room(
        id: Long,
        liveStatus: Int = 1,
    ): FollowLiveRoom = FollowLiveRoom(roomId = id, uid = id, title = "room $id", liveStatus = liveStatus)
}
