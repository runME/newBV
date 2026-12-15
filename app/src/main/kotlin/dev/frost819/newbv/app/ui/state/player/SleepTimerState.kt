package dev.frost819.newbv.app.ui.state.player

import dev.frost819.newbv.data.datastore.SleepTimerOption

/**
 * 定时关闭的当前状态。
 *
 * 由播放器菜单或设置页的默认值启动（见 `PlayerViewModel.setSleepTimer`），随播放器会话存续；
 * 到点后暂停播放并自动回到 [Off]。
 */
sealed interface SleepTimerState {
    /** 没有定时。 */
    data object Off : SleepTimerState

    /**
     * 倒计时中。
     *
     * @property option 启动它的档位，面板据此标出选中项
     * @property remainingMs 剩余毫秒；界面按秒显示即可
     */
    data class Countdown(
        val option: SleepTimerOption,
        val remainingMs: Long,
    ) : SleepTimerState

    /** 播完当前这一集就停，不再自动连播。 */
    data object EndOfEpisode : SleepTimerState

    /** 对应的档位：面板里标选中项用。 */
    val currentOption: SleepTimerOption
        get() =
            when (this) {
                Off -> SleepTimerOption.OFF
                is Countdown -> option
                EndOfEpisode -> SleepTimerOption.END_OF_EPISODE
            }
}
