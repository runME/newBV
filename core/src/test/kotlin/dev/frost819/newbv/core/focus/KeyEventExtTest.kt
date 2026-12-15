package dev.frost819.newbv.core.focus

import android.view.KeyEvent.ACTION_DOWN
import android.view.KeyEvent.KEYCODE_BACK
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_UP
import android.view.KeyEvent.KEYCODE_ENTER
import android.view.KeyEvent.KEYCODE_MENU
import android.view.KeyEvent.KEYCODE_NUMPAD_ENTER
import android.view.KeyEvent.KEYCODE_SPACE
import android.view.KeyEvent.KEYCODE_TAB
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test

/**
 * 确认键的单元测试。
 *
 * [KeyEvent] 里包着一个 [android.view.KeyEvent]，JVM 上造不出真的，这里换成替身、只给键码，
 * 走的是和真机一样的「Android 键码 → Compose [Key]」映射。
 */
class KeyEventExtTest {
    private fun keyEvent(keyCode: Int): KeyEvent =
        KeyEvent(
            mockk<android.view.KeyEvent> {
                every { this@mockk.keyCode } returns keyCode
                every { action } returns ACTION_DOWN
            },
        )

    @Test
    fun `the confirm keys are OK, Enter and numpad Enter`() {
        assertThat(CONFIRM_KEYS).containsExactly(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)
    }

    @Test
    fun `play control also takes space as confirm`() {
        assertThat(PLAY_CONTROL_CONFIRM_KEYS).containsExactly(
            Key.DirectionCenter,
            Key.Enter,
            Key.NumPadEnter,
            Key.Spacebar,
        )
    }

    @Test
    fun `OK, Enter and numpad Enter are confirm`() {
        listOf(KEYCODE_DPAD_CENTER, KEYCODE_ENTER, KEYCODE_NUMPAD_ENTER).forEach { keyCode ->
            assertThat(keyEvent(keyCode).isConfirm()).isTrue()
            assertThat(keyEvent(keyCode).isConfirmOrSpace()).isTrue()
        }
    }

    @Test
    fun `space is confirm for play control only`() {
        assertThat(keyEvent(KEYCODE_SPACE).isConfirm()).isFalse()
        assertThat(keyEvent(KEYCODE_SPACE).isConfirmOrSpace()).isTrue()
    }

    @Test
    fun `other keys are not confirm`() {
        val keyCodes =
            listOf(
                KEYCODE_DPAD_UP,
                KEYCODE_DPAD_DOWN,
                KEYCODE_BACK,
                KEYCODE_MENU,
                KEYCODE_TAB,
            )

        keyCodes.forEach { keyCode ->
            assertThat(keyEvent(keyCode).isConfirm()).isFalse()
            assertThat(keyEvent(keyCode).isConfirmOrSpace()).isFalse()
        }
    }
}
