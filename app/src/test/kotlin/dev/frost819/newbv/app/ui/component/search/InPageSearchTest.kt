package dev.frost819.newbv.app.ui.component.search

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** [dropLastCodePoint] 的单元测试：弹窗里「删除」键用的。 */
class InPageSearchTest {
    @Test
    fun `drops the last ascii character`() {
        assertThat(dropLastCodePoint("abc")).isEqualTo("ab")
        assertThat(dropLastCodePoint("a")).isEmpty()
    }

    @Test
    fun `drops a whole emoji instead of half of it`() {
        // 😀 是一个代理对，占两个 char
        assertThat(dropLastCodePoint("教程😀")).isEqualTo("教程")
        assertThat(dropLastCodePoint("a😀b")).isEqualTo("a😀")
        assertThat(dropLastCodePoint("😀")).isEmpty()
    }

    @Test
    fun `keeps every code point of a long keyword`() {
        val text = "a中文😀e\u0301"

        assertThat(dropLastCodePoint(text)).isEqualTo("a中文😀e")
    }

    @Test
    fun `empty text stays empty`() {
        assertThat(dropLastCodePoint("")).isEmpty()
    }

    @Test
    fun `an unpaired surrogate is dropped on its own`() {
        // 手机发来的词里混进了半个代理项：只删它自己，不多吃前面的字
        assertThat(dropLastCodePoint("x\uDE00")).isEqualTo("x")
        assertThat(dropLastCodePoint("\uD83D")).isEmpty()
    }
}
