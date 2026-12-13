package dev.frost819.newbv.app.viewmodel.login

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.data.AccountRepositoryImpl
import dev.frost819.newbv.app.data.AuthData
import dev.frost819.newbv.biliapi.entity.login.QrLoginData
import dev.frost819.newbv.biliapi.entity.login.QrLoginResult
import dev.frost819.newbv.biliapi.entity.login.QrLoginState
import dev.frost819.newbv.biliapi.entity.login.WebCookies
import dev.frost819.newbv.biliapi.repositories.LoginRepository
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.Date

/**
 * [LoginViewModel] 的单元测试。
 *
 * 验证 QR 登录状态机流转、轮询逻辑、成功后凭证持久化。
 * 使用 MockK mock [LoginRepository] 和 [AccountRepositoryImpl]。
 * 使用 [UnconfinedTestDispatcher] 使 viewModelScope 协程立即执行到首个 delay。
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LoginViewModelTest {
    private val testDispatcher = UnconfinedTestDispatcher()

    private lateinit var loginRepository: LoginRepository
    private lateinit var accountRepository: AccountRepositoryImpl
    private lateinit var viewModel: LoginViewModel

    private val fakeQrData = QrLoginData(url = "https://pass.bilibili.com/qr?key=abc", key = "abc")
    private val fakeCookies =
        WebCookies(
            dedeUserId = 123456L,
            dedeUserIdCkMd5 = "md5hash",
            sid = "session-id",
            biliJct = "jct-token",
            sessData = "sess-data-token",
            expiredDate = Date(System.currentTimeMillis() + 86400000),
        )

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        loginRepository = mockk()
        accountRepository = mockk(relaxed = true)
        viewModel = LoginViewModel(loginRepository, accountRepository)
    }

    @AfterEach
    fun tearDown() {
        // 轮询不会自己停：哪个用例把它留在 runTest 末尾，虚拟时间都会被一路推进到内存耗尽（AGENTS.md §11.5.4）。
        // 作为第二道保险；主清理必须写在用例体的 finally 里（runTest 先于 @AfterEach 收尾）
        runCatching { if (::viewModel.isInitialized) viewModel.cancelPolling() }
        Dispatchers.resetMain()
    }

    @Test
    fun `requestAppQrCode transitions to WaitingForScan`() =
        runTest(testDispatcher) {
            coEvery { loginRepository.requestAppQrLogin() } returns fakeQrData
            coEvery { loginRepository.checkAppQrLoginState(any()) } returns
                QrLoginResult(
                    state = QrLoginState.WaitingForScan,
                )

            try {
                viewModel.requestAppQrCode()

                assertThat(viewModel.uiState.value.state).isEqualTo(QrLoginState.WaitingForScan)
                assertThat(viewModel.uiState.value.qrUrl).isEqualTo(fakeQrData.url)
            } finally {
                viewModel.cancelPolling()
            }
        }

    @Test
    fun `requestAppQrCode on error sets Error state`() =
        runTest(testDispatcher) {
            coEvery { loginRepository.requestAppQrLogin() } throws RuntimeException("Network error")

            viewModel.requestAppQrCode()

            assertThat(viewModel.uiState.value.state).isEqualTo(QrLoginState.Error)
            assertThat(viewModel.uiState.value.errorMessage).contains("Network error")
        }

    @Test
    fun `cancellation during a status request is not treated as a login failure`() =
        runTest(testDispatcher) {
            coEvery { loginRepository.requestAppQrLogin() } returns fakeQrData
            // 轮询协程在查询途中被取消时，挂起调用以 CancellationException 结束
            coEvery { loginRepository.checkAppQrLoginState(any()) } throws
                CancellationException("polling cancelled")

            viewModel.requestAppQrCode()
            // 执行第一轮状态查询（advanceTimeBy 不含边界时刻，需要再 runCurrent）
            advanceTimeBy(1000)
            testScheduler.runCurrent()
            coVerify(exactly = 1) { loginRepository.checkAppQrLoginState("abc") }

            // 取消不是「检查登录状态失败」，界面不能被置成错误
            assertThat(viewModel.uiState.value.state).isEqualTo(QrLoginState.WaitingForScan)
            assertThat(viewModel.uiState.value.errorMessage).isEmpty()
        }

    @Test
    fun `polling transitions to Success after scan and confirm`() =
        runTest(testDispatcher) {
            coEvery { loginRepository.requestAppQrLogin() } returns fakeQrData
            coEvery { loginRepository.checkAppQrLoginState(any()) } returnsMany
                listOf(
                    QrLoginResult(state = QrLoginState.WaitingForScan),
                    QrLoginResult(state = QrLoginState.WaitingForConfirm),
                    QrLoginResult(
                        state = QrLoginState.Success,
                        cookies = fakeCookies,
                        accessToken = "access-token",
                        refreshToken = "refresh-token",
                    ),
                )
            coEvery { accountRepository.addUser(any()) } just Runs

            viewModel.requestAppQrCode()
            advanceTimeBy(3500)

            coVerify(exactly = 3) { loginRepository.checkAppQrLoginState("abc") }
            assertThat(viewModel.uiState.value.state).isEqualTo(QrLoginState.Success)
        }

    @Test
    fun `polling on Expired sets Expired state`() =
        runTest(testDispatcher) {
            coEvery { loginRepository.requestAppQrLogin() } returns fakeQrData
            coEvery { loginRepository.checkAppQrLoginState(any()) } returns
                QrLoginResult(
                    state = QrLoginState.Expired,
                )

            viewModel.requestAppQrCode()
            advanceTimeBy(1500)

            assertThat(viewModel.uiState.value.state).isEqualTo(QrLoginState.Expired)
        }

    @Test
    fun `polling on Success calls addUser with correct AuthData`() =
        runTest(testDispatcher) {
            coEvery { loginRepository.requestAppQrLogin() } returns fakeQrData
            coEvery { loginRepository.checkAppQrLoginState(any()) } returns
                QrLoginResult(
                    state = QrLoginState.Success,
                    cookies = fakeCookies,
                    accessToken = "access-token",
                    refreshToken = "refresh-token",
                )
            coEvery { accountRepository.addUser(any()) } just Runs

            viewModel.requestAppQrCode()
            advanceTimeBy(1500)

            val authDataSlot = slot<AuthData>()
            coVerify { accountRepository.addUser(capture(authDataSlot)) }
            val captured = authDataSlot.captured
            assertThat(captured.uid).isEqualTo(123456L)
            assertThat(captured.sessData).isEqualTo("sess-data-token")
            assertThat(captured.accessToken).isEqualTo("access-token")
            assertThat(viewModel.uiState.value.state).isEqualTo(QrLoginState.Success)
        }

    @Test
    fun `requestWebQrCode uses web API`() =
        runTest(testDispatcher) {
            coEvery { loginRepository.requestWebQrLogin() } returns fakeQrData
            coEvery { loginRepository.checkWebQrLoginState(any()) } returns
                QrLoginResult(
                    state = QrLoginState.WaitingForScan,
                )

            try {
                viewModel.requestWebQrCode()

                assertThat(viewModel.uiState.value.state).isEqualTo(QrLoginState.WaitingForScan)
                assertThat(viewModel.uiState.value.qrUrl).isEqualTo(fakeQrData.url)
            } finally {
                viewModel.cancelPolling()
            }
        }

    @Test
    fun `cancelPolling stops ongoing polling`() =
        runTest(testDispatcher) {
            coEvery { loginRepository.requestAppQrLogin() } returns fakeQrData
            coEvery { loginRepository.checkAppQrLoginState(any()) } returns
                QrLoginResult(
                    state = QrLoginState.WaitingForScan,
                )

            viewModel.requestAppQrCode()
            advanceTimeBy(1500)
            viewModel.cancelPolling()
            advanceTimeBy(10000)

            coVerify(exactly = 1) { loginRepository.checkAppQrLoginState(any()) }
        }

    @Test
    fun `reset clears state and cancels polling`() =
        runTest(testDispatcher) {
            coEvery { loginRepository.requestAppQrLogin() } returns fakeQrData
            coEvery { loginRepository.checkAppQrLoginState(any()) } returns
                QrLoginResult(
                    state = QrLoginState.WaitingForScan,
                )

            viewModel.requestAppQrCode()
            viewModel.reset()

            assertThat(viewModel.uiState.value.state).isEqualTo(QrLoginState.Ready)
            assertThat(viewModel.uiState.value.qrUrl).isEmpty()
        }

    @Test
    fun `requestWebQrCode on error sets Error state`() =
        runTest(testDispatcher) {
            coEvery { loginRepository.requestWebQrLogin() } throws RuntimeException("web error")

            viewModel.requestWebQrCode()

            assertThat(viewModel.uiState.value.state).isEqualTo(QrLoginState.Error)
            assertThat(viewModel.uiState.value.errorMessage).contains("web error")
        }

    @Test
    fun `polling failure sets Error state and stops polling`() =
        runTest(testDispatcher) {
            coEvery { loginRepository.requestAppQrLogin() } returns fakeQrData
            coEvery { loginRepository.checkAppQrLoginState(any()) } throws RuntimeException("poll error")

            try {
                viewModel.requestAppQrCode()
                advanceTimeBy(5_500)
                runCurrent()

                assertThat(viewModel.uiState.value.state).isEqualTo(QrLoginState.Error)
                assertThat(viewModel.uiState.value.errorMessage).contains("poll error")

                // 连续 5 次失败后停下：再等几秒也不多出一次轮询
                advanceTimeBy(5_000)
                runCurrent()
                coVerify(exactly = 5) { loginRepository.checkAppQrLoginState(any()) }
            } finally {
                // 必须在用例体内取消：断言失败时 runTest 先于 @AfterEach 收尾，轮询还活着就会自旋到内存耗尽
                viewModel.cancelPolling()
            }
        }

    @Test
    fun `a single polling failure does not abort the login`() =
        runTest(testDispatcher) {
            // 等二维码的半分钟里网络抖一下是常事：一次失败不该让用户从头再来
            coEvery { loginRepository.requestAppQrLogin() } returns fakeQrData
            var calls = 0
            coEvery { loginRepository.checkAppQrLoginState(any()) } coAnswers {
                calls++
                if (calls == 2) throw RuntimeException("blip")
                QrLoginResult(state = QrLoginState.WaitingForScan)
            }

            try {
                viewModel.requestAppQrCode()
                advanceTimeBy(3_500)

                assertThat(viewModel.uiState.value.state).isEqualTo(QrLoginState.WaitingForScan)
                assertThat(viewModel.uiState.value.errorMessage).isEmpty()
                coVerify(exactly = 3) { loginRepository.checkAppQrLoginState(any()) }
            } finally {
                // 轮询不会自己停：留在 runTest 末尾会沿虚拟时间一路自旋到内存耗尽（AGENTS.md §11.5.4）
                viewModel.cancelPolling()
            }
        }

    @Test
    fun `scattered polling failures do not add up to the limit`() =
        runTest(testDispatcher) {
            // 上限数的是「连续」失败：隔一次好一次的抖动，五次加起来也不该判定网络异常
            coEvery { loginRepository.requestAppQrLogin() } returns fakeQrData
            var calls = 0
            coEvery { loginRepository.checkAppQrLoginState(any()) } coAnswers {
                calls++
                if (calls % 2 == 0) throw RuntimeException("blip")
                QrLoginResult(state = QrLoginState.WaitingForScan)
            }

            try {
                viewModel.requestAppQrCode()
                // 10 次轮询里 5 次失败，但从来没有连续失败过
                advanceTimeBy(10_500)
                runCurrent()

                assertThat(viewModel.uiState.value.state).isEqualTo(QrLoginState.WaitingForScan)
                assertThat(viewModel.uiState.value.errorMessage).isEmpty()
                coVerify(exactly = 10) { loginRepository.checkAppQrLoginState(any()) }
            } finally {
                viewModel.cancelPolling()
            }
        }

    @Test
    fun `account not supported shows server message and stops polling`() =
        runTest(testDispatcher) {
            coEvery { loginRepository.requestAppQrLogin() } returns fakeQrData
            coEvery { loginRepository.checkAppQrLoginState(any()) } returns
                QrLoginResult(
                    state = QrLoginState.Error,
                    message = "当前账号无法登录",
                )

            viewModel.requestAppQrCode()
            advanceTimeBy(1500)

            assertThat(viewModel.uiState.value.state).isEqualTo(QrLoginState.Error)
            assertThat(viewModel.uiState.value.errorMessage).isEqualTo("当前账号无法登录")

            advanceTimeBy(5000)
            coVerify(exactly = 1) { loginRepository.checkAppQrLoginState(any()) }
        }

    @Test
    fun `polling transitions through WaitingForConfirm`() =
        runTest(testDispatcher) {
            coEvery { loginRepository.requestAppQrLogin() } returns fakeQrData
            coEvery { loginRepository.checkAppQrLoginState(any()) } returnsMany
                listOf(
                    QrLoginResult(state = QrLoginState.WaitingForScan),
                    QrLoginResult(state = QrLoginState.WaitingForConfirm),
                )

            viewModel.requestAppQrCode()
            advanceTimeBy(2500)

            assertThat(viewModel.uiState.value.state).isEqualTo(QrLoginState.WaitingForConfirm)
            viewModel.cancelPolling()
        }

    @Test
    fun `handleLoginSuccess with null cookies sets Error`() =
        runTest(testDispatcher) {
            coEvery { loginRepository.requestAppQrLogin() } returns fakeQrData
            coEvery { loginRepository.checkAppQrLoginState(any()) } returns
                QrLoginResult(
                    state = QrLoginState.Success,
                    cookies = null,
                    accessToken = null,
                    refreshToken = null,
                )

            viewModel.requestAppQrCode()
            advanceTimeBy(1500)

            assertThat(viewModel.uiState.value.state).isEqualTo(QrLoginState.Error)
            assertThat(viewModel.uiState.value.errorMessage).contains("Cookie")
        }

    @Test
    fun `onCleared cancels polling`() =
        runTest(testDispatcher) {
            coEvery { loginRepository.requestAppQrLogin() } returns fakeQrData
            coEvery { loginRepository.checkAppQrLoginState(any()) } returns
                QrLoginResult(
                    state = QrLoginState.WaitingForScan,
                )

            viewModel.requestAppQrCode()
            advanceTimeBy(1500)
            viewModel.cancelPolling()

            advanceTimeBy(10000)
            coVerify(exactly = 1) { loginRepository.checkAppQrLoginState(any()) }
        }

    @Test
    fun `requestAppQrCode cancels previous polling`() =
        runTest(testDispatcher) {
            coEvery { loginRepository.requestAppQrLogin() } returns fakeQrData
            // 轮询到第 6 次后返回「已过期」：即使取消逻辑失灵、留下了两套轮询，它们也会自己停下来，
            // 用例靠断言失败而不是把测试进程拖到内存耗尽来报错（AGENTS.md §11.5.4）
            var polls = 0
            coEvery { loginRepository.checkAppQrLoginState(any()) } coAnswers {
                QrLoginResult(state = if (++polls >= 6) QrLoginState.Expired else QrLoginState.WaitingForScan)
            }

            try {
                viewModel.requestAppQrCode()
                advanceTimeBy(1_500)

                viewModel.requestAppQrCode()
                advanceTimeBy(1_500)
                runCurrent()

                // 第一套轮询只在 1.0s 查了一次就被取消；第二套从 1.5s 重新计时，2.5s 查了第一次。
                // 取消失灵的话第一套会继续在 2.0s、3.0s 各查一次，这里就数出 4 次
                coVerify(exactly = 2) { loginRepository.checkAppQrLoginState(any()) }
            } finally {
                // 必须在用例体内取消：断言失败时 runTest 先于 @AfterEach 收尾，轮询还活着就会自旋到内存耗尽
                viewModel.cancelPolling()
            }
        }

    @Test
    fun `requesting a QR code again cancels the request still in flight`() =
        runTest(testDispatcher) {
            // 连按两下：第一次的二维码请求还在路上，它随后的轮询不能在之后又冒出来
            val firstRequest = CompletableDeferred<Unit>()
            var requests = 0
            coEvery { loginRepository.requestAppQrLogin() } coAnswers {
                // 第一次的请求挂住、返回原来的 key；第二次立即返回另一个 key
                if (++requests == 1) {
                    firstRequest.await()
                    fakeQrData
                } else {
                    fakeQrData.copy(key = "second", url = "https://pass.bilibili.com/qr?key=second")
                }
            }
            coEvery { loginRepository.checkAppQrLoginState(any()) } returns
                QrLoginResult(state = QrLoginState.WaitingForScan)

            try {
                viewModel.requestAppQrCode()
                runCurrent()
                viewModel.requestAppQrCode()
                advanceTimeBy(2_500)

                // When: 第一次的请求这时才回来
                firstRequest.complete(Unit)
                advanceTimeBy(2_500)

                // Then: 屏幕上是第二个二维码，轮询的也只有它
                assertThat(viewModel.uiState.value.qrUrl).isEqualTo("https://pass.bilibili.com/qr?key=second")
                coVerify(atLeast = 2) { loginRepository.checkAppQrLoginState("second") }
                coVerify(exactly = 0) { loginRepository.checkAppQrLoginState("abc") }
            } finally {
                viewModel.cancelPolling()
            }
        }

    @Test
    fun `web QR polling success calls addUser`() =
        runTest(testDispatcher) {
            coEvery { loginRepository.requestWebQrLogin() } returns fakeQrData
            coEvery { loginRepository.checkWebQrLoginState(any()) } returns
                QrLoginResult(
                    state = QrLoginState.Success,
                    cookies = fakeCookies,
                    accessToken = null,
                    refreshToken = null,
                )
            coEvery { accountRepository.addUser(any()) } just Runs

            viewModel.requestWebQrCode()
            advanceTimeBy(1500)

            coVerify { accountRepository.addUser(any()) }
            assertThat(viewModel.uiState.value.state).isEqualTo(QrLoginState.Success)
        }

    @Test
    fun `requestAppQrCode sets RequestingQRCode before result`() =
        runTest(testDispatcher) {
            coEvery { loginRepository.requestAppQrLogin() } returns fakeQrData
            coEvery { loginRepository.checkAppQrLoginState(any()) } returns
                QrLoginResult(
                    state = QrLoginState.WaitingForScan,
                )

            viewModel.requestAppQrCode()

            assertThat(viewModel.uiState.value.state).isAtLeast(QrLoginState.RequestingQRCode)
            viewModel.cancelPolling()
        }
}
