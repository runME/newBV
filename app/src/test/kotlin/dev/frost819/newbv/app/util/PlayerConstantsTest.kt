package dev.frost819.newbv.app.util

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.biliapi.entity.ApiType
import org.junit.jupiter.api.Test

/**
 * [PlayerConstants] 的单元测试。
 *
 * 验证 User-Agent 和 Referer 按接口类型正确返回。
 */
class PlayerConstantsTest {
    @Test
    fun `getUserAgent returns web UA for Web type`() {
        val ua = PlayerConstants.getUserAgent(ApiType.Web)
        assertThat(ua).isEqualTo(PlayerConstants.WEB_USER_AGENT)
        assertThat(ua).contains("Chrome")
    }

    @Test
    fun `getUserAgent returns app UA for App type`() {
        val ua = PlayerConstants.getUserAgent(ApiType.App)
        assertThat(ua).isEqualTo(PlayerConstants.APP_USER_AGENT)
        assertThat(ua).contains("Bilibili")
    }

    @Test
    fun `getReferer returns web referer for Web type`() {
        val referer = PlayerConstants.getReferer(ApiType.Web)
        assertThat(referer).isEqualTo(PlayerConstants.WEB_REFERER)
        assertThat(referer).contains("bilibili.com")
    }

    @Test
    fun `getReferer returns null for App type`() {
        val referer = PlayerConstants.getReferer(ApiType.App)
        assertThat(referer).isNull()
    }

    @Test
    fun `seek constants are positive`() {
        assertThat(PlayerConstants.SEEK_BASE_INCREMENT_MS).isGreaterThan(0L)
        assertThat(PlayerConstants.SEEK_STEP_INCREMENT_MS).isGreaterThan(0L)
        assertThat(PlayerConstants.SEEK_ACCELERATION_WINDOW_MS).isGreaterThan(0L)
    }

    @Test
    fun `heartbeat constants are positive`() {
        assertThat(PlayerConstants.HEARTBEAT_INTERVAL_MS).isGreaterThan(0L)
        assertThat(PlayerConstants.HEARTBEAT_INITIAL_DELAY_MS).isGreaterThan(0L)
    }

    @Test
    fun `countdown and auto hide constants are positive`() {
        assertThat(PlayerConstants.COUNTDOWN_DURATION_MS).isGreaterThan(0L)
        assertThat(PlayerConstants.CONTROLLER_AUTO_HIDE_MS).isGreaterThan(0L)
        assertThat(PlayerConstants.BACK_EXIT_WINDOW_MS).isGreaterThan(0L)
    }

    @Test
    fun `clock refresh delay lands just after next minute boundary`() {
        // 整分时刻取时间：等满一分钟再加余量
        assertThat(PlayerConstants.clockRefreshDelayMs(secondOfMinute = 0, millisecondOfSecond = 0))
            .isEqualTo(61_000L)
        // 分钟末尾取时间：只需等余量
        assertThat(PlayerConstants.clockRefreshDelayMs(secondOfMinute = 59, millisecondOfSecond = 999))
            .isEqualTo(1_001L)
        assertThat(PlayerConstants.clockRefreshDelayMs(secondOfMinute = 30, millisecondOfSecond = 500))
            .isEqualTo(30_500L)
    }

    @Test
    fun `clock refresh delay stays within one minute plus slack`() {
        val delays =
            (0..59).flatMap { second ->
                listOf(0, 1, 500, 999).map { ms -> PlayerConstants.clockRefreshDelayMs(second, ms) }
            }
        // 分钟的最后一毫秒（59.999s）取时间：等待 1ms + 余量
        assertThat(delays.min()).isEqualTo(1_001L)
        assertThat(delays.max()).isEqualTo(60_000L + PlayerConstants.CLOCK_BOUNDARY_SLACK_MS)
    }
}
