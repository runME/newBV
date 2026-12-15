package dev.frost819.newbv.app.viewmodel.login

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.frost819.newbv.app.data.AccountRepositoryImpl
import dev.frost819.newbv.biliapi.entity.login.QrLoginData
import dev.frost819.newbv.biliapi.entity.login.QrLoginState
import dev.frost819.newbv.biliapi.entity.login.WebCookies
import dev.frost819.newbv.biliapi.repositories.LoginRepository
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.core.util.onFailureExceptCancellation
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import javax.inject.Inject

/**
 * 扫码登录 UI 状态。
 *
 * @property state QR 登录状态机当前状态。
 * @property qrUrl 二维码内容 URL（用于渲染二维码图片）。
 * @property errorMessage 错误信息（仅 Error 状态有值）。
 */
data class QrLoginUiState(
    val state: QrLoginState = QrLoginState.Ready,
    val qrUrl: String = "",
    val errorMessage: String = "",
)

/**
 * 扫码登录 ViewModel。
 *
 * 支持 TV QR 登录（App 接口）和 Web QR 登录（Web 接口）。
 *
 * QR 登录流程：
 * 1. [requestQrCode]：请求二维码 URL，生成二维码图片
 * 2. 自动启动轮询，每 1 秒检查扫码状态
 * 3. 状态流转：Ready → RequestingQRCode → WaitingForScan → WaitingForConfirm → Success
 * 4. Success 时：构造 [AuthData]，调用 [AccountRepositoryImpl.addUser] 持久化
 *
 * @property loginRepository 登录接口仓库。
 * @property accountRepository 账户管理仓库。
 */
@HiltViewModel
class LoginViewModel
    @Inject
    constructor(
        private val loginRepository: LoginRepository,
        private val accountRepository: AccountRepositoryImpl,
    ) : ViewModel() {
        private val logger = Loggers.get("LoginViewModel")

        private val _uiState = MutableStateFlow(QrLoginUiState())
        val uiState: StateFlow<QrLoginUiState> = _uiState.asStateFlow()

        /** 登录流程（请求二维码、轮询扫码状态）所在的协程；重新请求或离开页面时整个取消。 */
        private var loginJob: Job? = null

        /**
         * 请求 TV QR 二维码。
         *
         * 调用 App 接口获取二维码 URL 和 authCode，启动轮询。
         */
        fun requestAppQrCode() {
            requestQrCode(isAppQr = true) { loginRepository.requestAppQrLogin() }
        }

        /**
         * 请求 Web QR 二维码。
         *
         * 调用 Web 接口获取二维码 URL 和 qrcodeKey，启动轮询。
         */
        fun requestWebQrCode() {
            requestQrCode(isAppQr = false) { loginRepository.requestWebQrLogin() }
        }

        /**
         * 请求二维码并开始轮询。
         *
         * 请求和随后的轮询在同一个协程里：连按两下时，上一次的请求连同它的轮询一起被取消，
         * 不会留下两套轮询各自把登录结果写一遍。
         *
         * @param isAppQr 是否为 TV QR（App 接口）
         * @param request 请求二维码
         */
        private fun requestQrCode(
            isAppQr: Boolean,
            request: suspend () -> QrLoginData,
        ) {
            cancelPolling()
            _uiState.update { it.copy(state = QrLoginState.RequestingQRCode, errorMessage = "") }
            loginJob =
                viewModelScope.launch {
                    val qrData =
                        runCatching {
                            withTimeout(REQUEST_TIMEOUT_MS) { request() }
                        }.onFailureExceptCancellation { error ->
                            logger.error(error) { "Failed to request QR code" }
                            _uiState.update {
                                it.copy(
                                    state = QrLoginState.Error,
                                    errorMessage = error.message ?: "请求二维码失败",
                                )
                            }
                        }.getOrNull() ?: return@launch

                    _uiState.update {
                        it.copy(
                            state = QrLoginState.WaitingForScan,
                            qrUrl = qrData.url,
                        )
                    }
                    pollLoginState(key = qrData.key, isAppQr = isAppQr)
                }
        }

        /**
         * 轮询扫码状态，直到成功、过期或出错。
         *
         * 每 [POLL_INTERVAL_MS] 查一次。网络抖一下不该让已经等了半分钟的用户从头再来：
         * 连续失败 [MAX_POLL_FAILURES] 次才判定网络异常并停下来。
         *
         * @param key 二维码 key（WebQR 为 qrcodeKey，AppQR 为 authCode）
         * @param isAppQr 是否为 TV QR（App 接口）
         */
        private suspend fun pollLoginState(
            key: String,
            isAppQr: Boolean,
        ) {
            var failures = 0
            while (true) {
                delay(POLL_INTERVAL_MS)
                var gaveUp = false
                val result =
                    runCatching {
                        if (isAppQr) {
                            loginRepository.checkAppQrLoginState(key)
                        } else {
                            loginRepository.checkWebQrLoginState(key)
                        }
                    }.onFailureExceptCancellation { error ->
                        failures++
                        if (failures < MAX_POLL_FAILURES) {
                            logger.warn(error) {
                                "Failed to check QR login state ($failures/$MAX_POLL_FAILURES), will retry"
                            }
                        } else {
                            gaveUp = true
                            logger.error(error) { "Failed to check QR login state" }
                            _uiState.update {
                                it.copy(
                                    state = QrLoginState.Error,
                                    errorMessage = error.message ?: "检查登录状态失败",
                                )
                            }
                        }
                    }.getOrNull()
                if (gaveUp) return
                val checked = result ?: continue
                // 只数「连续」失败：查成功一次就清零，隔一次好一次的抖动不该攒到上限
                failures = 0

                when (checked.state) {
                    QrLoginState.WaitingForScan,
                    QrLoginState.WaitingForConfirm,
                    -> {
                        _uiState.update { it.copy(state = checked.state) }
                    }

                    QrLoginState.Expired -> {
                        _uiState.update { it.copy(state = QrLoginState.Expired) }
                        return
                    }

                    QrLoginState.Success -> {
                        handleLoginSuccess(checked.cookies, checked.accessToken, checked.refreshToken)
                        return
                    }

                    QrLoginState.Error -> {
                        _uiState.update {
                            it.copy(
                                state = QrLoginState.Error,
                                errorMessage = checked.message.ifBlank { "登录失败，请稍后重试" },
                            )
                        }
                        return
                    }

                    else -> {
                        logger.warn { "Unknown QR login state: ${checked.state}" }
                    }
                }
            }
        }

        /**
         * 处理登录成功。
         *
         * 从 [WebCookies] 构造 [AuthData]，调用 [AccountRepositoryImpl.addUser] 持久化。
         *
         * @param cookies 登录返回的 Cookie 信息。
         * @param accessToken App 接口 token（WebQR 为 null）。
         * @param refreshToken 刷新口令：AppQR 是 App 的 refresh_token，WebQR 是 Cookie 的刷新口令（续期时用）。
         */
        private suspend fun handleLoginSuccess(
            cookies: WebCookies?,
            accessToken: String?,
            refreshToken: String?,
        ) {
            val cookie =
                cookies ?: run {
                    _uiState.update {
                        it.copy(
                            state = QrLoginState.Error,
                            errorMessage = "登录成功但 Cookie 为空",
                        )
                    }
                    return
                }
            val authData =
                dev.frost819.newbv.app.data.AuthData(
                    uid = cookie.dedeUserId,
                    uidCkMd5 = cookie.dedeUserIdCkMd5,
                    sid = cookie.sid,
                    biliJct = cookie.biliJct,
                    sessData = cookie.sessData,
                    tokenExpiredDate = cookie.expiredDate.time,
                    accessToken = accessToken ?: "",
                    refreshToken = refreshToken ?: "",
                )
            accountRepository.addUser(authData)
            _uiState.update { it.copy(state = QrLoginState.Success) }
        }

        /**
         * 取消轮询。
         *
         * 在页面退出或重新请求二维码时调用。
         */
        fun cancelPolling() {
            loginJob?.cancel()
            loginJob = null
        }

        /**
         * 重置为初始状态。
         *
         * 用户在 Expired/Error 状态下重新请求二维码前调用。
         */
        fun reset() {
            cancelPolling()
            _uiState.value = QrLoginUiState()
        }

        override fun onCleared() {
            super.onCleared()
            cancelPolling()
        }

        private companion object {
            /** 请求二维码的超时（毫秒）。 */
            const val REQUEST_TIMEOUT_MS = 10_000L

            /** 轮询间隔（毫秒）。 */
            const val POLL_INTERVAL_MS = 1_000L

            /** 轮询连续失败多少次后判定网络异常。 */
            const val MAX_POLL_FAILURES = 5
        }
    }
