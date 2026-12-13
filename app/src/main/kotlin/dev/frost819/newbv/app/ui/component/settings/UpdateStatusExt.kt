package dev.frost819.newbv.app.ui.component.settings

/**
 * 从系统安装器回到本应用时的更新状态。
 *
 * 安装器是另一个 Activity：装成功时本应用进程会被系统替换掉，不会再回到这里；
 * 回来了就说明它被取消或安装失败，「安装中」不能再挂着，要给出重试入口。
 *
 * @receiver 回到前台那一刻的状态
 * @return 安装中则变为 [UpdateStatus.InstallCancelled]，其余状态原样保留
 */
internal fun UpdateStatus.afterInstallerClosed(): UpdateStatus =
    if (this == UpdateStatus.Installing) UpdateStatus.InstallCancelled else this

/** 弹窗收到返回键（或点弹窗外部）时的处理方式。 */
internal enum class UpdateDismissAction {
    /** 直接关闭弹窗。 */
    Close,

    /** 下载中：第一次只提示，在 [rememberDoublePressExit] 的间隔内再按一次才真的关闭。 */
    ConfirmClose,
}

/**
 * 按当前状态决定返回键怎么处理。
 *
 * 下载可能持续好几分钟，遥控器返回键又容易误触：下载中误按一次不能把下了半天的包丢掉，
 * 和播放页一样「再按一次」才关闭；其余状态关闭弹窗没有代价，直接关。
 *
 * @receiver 当前更新状态
 */
internal fun UpdateStatus.dismissAction(): UpdateDismissAction =
    if (this == UpdateStatus.Downloading) UpdateDismissAction.ConfirmClose else UpdateDismissAction.Close
