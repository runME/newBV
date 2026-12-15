package dev.frost819.newbv.app.viewmodel.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.frost819.newbv.app.network.cast.CastReceiver
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.data.datastore.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 「其他设置」里与运行中服务相关的开关。
 *
 * 投屏接收端在应用启动时按偏好启动；在这里切开关要立刻生效，而不是等下次启动。
 * 启停都要绑定端口 / 加入组播组，放到 IO 线程上。
 *
 * @param castReceiver 投屏接收端
 */
@HiltViewModel
class CastSettingViewModel
    @Inject
    constructor(
        private val castReceiver: CastReceiver,
    ) : ViewModel() {
        private val logger = Loggers.get("CastSettingViewModel")

        /**
         * 切换投屏接收端。
         *
         * 偏好先落盘再启停：启动失败（没有局域网地址、端口被占）时开关状态仍与用户选择一致，
         * 下次启动会再试一次。
         *
         * @param enabled 是否开启
         */
        fun setCastReceiverEnabled(enabled: Boolean) {
            Prefs.castReceiverEnabled = enabled
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    if (enabled) castReceiver.start() else castReceiver.stop()
                }.onFailure { error ->
                    logger.error(error) { "Failed to ${if (enabled) "start" else "stop"} cast receiver" }
                }
            }
        }
    }
