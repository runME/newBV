package dev.frost819.newbv.app.util

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.data.datastore.HomeTopNavItem
import org.junit.jupiter.api.Test

/**
 * [initialHomeTab] 的单元测试。
 *
 * 验证未登录时首选的「动态」换成推荐，其余情况尊重偏好。
 */
class HomeTabTest {
    @Test
    fun `anonymous user with dynamics preferred starts from recommend`() {
        assertThat(initialHomeTab(HomeTopNavItem.Dynamics, isLogin = false)).isEqualTo(HomeTopNavItem.Recommend)
    }

    @Test
    fun `logged in user with dynamics preferred lands on dynamics`() {
        assertThat(initialHomeTab(HomeTopNavItem.Dynamics, isLogin = true)).isEqualTo(HomeTopNavItem.Dynamics)
    }

    @Test
    fun `other preferred tabs are kept when not logged in`() {
        assertThat(initialHomeTab(HomeTopNavItem.Popular, isLogin = false)).isEqualTo(HomeTopNavItem.Popular)
        assertThat(initialHomeTab(HomeTopNavItem.Recommend, isLogin = false)).isEqualTo(HomeTopNavItem.Recommend)
    }
}
