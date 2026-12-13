package com.kuaishou.akdanmaku.ui

/**
 * 帧循环的登记簿：记着有没有一帧已经排出去、还没执行。
 *
 * 弹幕暂停时画面是静止的，每帧照旧更新实体、重绘一遍只是白耗电（视频暂停着没关播放器，
 * 或者在缓冲）。所以帧回调里按「是否暂停」决定还排不排下一帧：暂停就停在当前这一帧，
 * [DanmakuPlayer.start] 再把循环接上。
 *
 * 只在跑帧回调的那个线程上读写，不需要加锁。
 */
internal class FrameLoop {
    /** 有一帧排着、还没执行。 */
    private var posted = false

    /** 帧回调执行了：排着的那一帧作废，之后由 [post] 决定还接不接下一帧。 */
    fun onFrame() {
        posted = false
    }

    /**
     * 排下一帧，由 [postFrame] 真正去排。已经有一帧排着时不重复排——
     * 恢复播放时循环可能还没走到「发现暂停」的那一帧，再排一次就成了两条循环。
     *
     * @param postFrame 真正排帧的动作
     * @return 这次是否真的排了
     */
    fun post(postFrame: () -> Unit): Boolean {
        if (posted) return false
        posted = true
        postFrame()
        return true
    }
}
