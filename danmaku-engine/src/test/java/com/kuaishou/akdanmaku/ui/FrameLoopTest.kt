package com.kuaishou.akdanmaku.ui

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * [FrameLoop] 的单元测试。
 *
 * 暂停时帧循环停在当前这一帧，恢复播放时再接上。接的时候循环可能还没走到「发现暂停」的那一帧，
 * 排着的帧不能重复排，否则一条变两条、越恢复越多。
 */
class FrameLoopTest {
    @Test
    fun `a frame that is already posted is not posted again`() {
        val loop = FrameLoop()
        var posted = 0

        assertThat(loop.post { posted++ }).isTrue()
        // 暂停后立刻恢复：上一帧还排着没执行
        assertThat(loop.post { posted++ }).isFalse()

        assertThat(posted).isEqualTo(1)
    }

    @Test
    fun `an executed frame clears the slot for the next one`() {
        val loop = FrameLoop()
        var posted = 0

        loop.post { posted++ }
        loop.onFrame()

        assertThat(loop.post { posted++ }).isTrue()
        assertThat(posted).isEqualTo(2)
    }

    @Test
    fun `stopping at a paused frame leaves nothing posted`() {
        val loop = FrameLoop()
        loop.post { }
        // 帧回调执行、发现暂停：不再排下一帧
        loop.onFrame()

        // 之后恢复播放要能重新起循环
        assertThat(loop.post { }).isTrue()
    }
}
