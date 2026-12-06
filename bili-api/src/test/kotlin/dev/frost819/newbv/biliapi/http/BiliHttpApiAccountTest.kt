package dev.frost819.newbv.biliapi.http

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

/**
 * [BiliHttpApi.clearAccountCredentials] 的单元测试。
 *
 * 验证退出登录时只清登录凭证，设备标识保留：Cookie 注入拦截器直接读这里的字段。
 */
class BiliHttpApiAccountTest {
    @AfterEach
    fun tearDown() {
        BiliHttpApi.clearAccountCredentials()
        BiliHttpApi.buvid3 = ""
        BiliHttpApi.deviceCookies = ""
    }

    @Test
    fun `clearAccountCredentials removes the login credentials`() {
        BiliHttpApi.sessData = "sess"
        BiliHttpApi.biliJct = "jct"
        BiliHttpApi.mid = 42L
        BiliHttpApi.accessToken = "token"

        BiliHttpApi.clearAccountCredentials()

        assertThat(BiliHttpApi.sessData).isEmpty()
        assertThat(BiliHttpApi.biliJct).isEmpty()
        assertThat(BiliHttpApi.mid).isNull()
        assertThat(BiliHttpApi.accessToken).isEmpty()
    }

    @Test
    fun `clearAccountCredentials keeps the device identity`() {
        BiliHttpApi.buvid3 = "buvid"
        BiliHttpApi.deviceCookies = "buvid3=buvid; b_nut=1"

        BiliHttpApi.clearAccountCredentials()

        assertThat(BiliHttpApi.buvid3).isEqualTo("buvid")
        assertThat(BiliHttpApi.deviceCookies).isEqualTo("buvid3=buvid; b_nut=1")
    }
}
