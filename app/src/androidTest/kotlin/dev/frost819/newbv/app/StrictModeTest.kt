package dev.frost819.newbv.app

import android.os.StrictMode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

/**
 * debug 包的 StrictMode 配置：装上之后两边策略都带预期的检测项，且只有日志惩罚（不能把盒子上的调试包弄崩）。
 */
@RunWith(AndroidJUnit4::class)
class StrictModeTest {
    @Test
    fun threadPolicyDetectsEverythingAndOnlyLogs() {
        installStrictMode()

        val threadPolicy = StrictMode.getThreadPolicy().toString()
        assertThat(threadPolicy).contains("detectDiskReads")
        assertThat(threadPolicy).contains("detectDiskWrites")
        assertThat(threadPolicy).contains("detectNetwork")
        assertThat(threadPolicy).contains("penaltyLog")
        assertThat(threadPolicy).doesNotContain("penaltyDeath")
        assertThat(threadPolicy).doesNotContain("penaltyDialog")
    }

    @Test
    fun vmPolicyDetectsLeaksAndOnlyLogs() {
        installStrictMode()

        val vmPolicy = StrictMode.getVmPolicy().toString()
        assertThat(vmPolicy).contains("detectActivityLeaks")
        assertThat(vmPolicy).contains("detectLeakedClosableObjects")
        assertThat(vmPolicy).contains("detectLeakedSqlLiteObjects")
        assertThat(vmPolicy).contains("detectFileUriExposure")
        assertThat(vmPolicy).contains("penaltyLog")
        assertThat(vmPolicy).doesNotContain("penaltyDeath")
    }
}
