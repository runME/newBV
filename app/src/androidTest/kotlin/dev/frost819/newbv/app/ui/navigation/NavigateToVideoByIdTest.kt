package dev.frost819.newbv.app.ui.navigation

import android.content.Context
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.navigation.toRoute
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [navigateToVideoById] 的插桩测试。
 *
 * 用真实的 [NavHostController] 验证：BV 号、AV 号与视频链接直接打开视频详情页，
 * 其他关键词返回 false 且不发生导航，由调用方回退到普通搜索（#370）。
 *
 * NavController 的生命周期要求在主线程上操作，所有导航都经 [onMain] 执行。
 */
@RunWith(AndroidJUnit4::class)
class NavigateToVideoByIdTest {
    private lateinit var navController: NavHostController

    @Before
    fun setUp() {
        onMain {
            navController =
                NavHostController(ApplicationProvider.getApplicationContext<Context>()).apply {
                    // 直接构造 NavHostController 不会自动注册 Compose 导航器（NavHost 内部才会注册）
                    navigatorProvider.addNavigator(ComposeNavigator())
                }
            navController.graph =
                navController.createGraph(startDestination = HomeRoute) {
                    composable<HomeRoute> {}
                    composable<SearchResultRoute> {}
                    composable<VideoDetailRoute> {}
                }
        }
    }

    /** 在主线程执行 [block]，并把结果或异常带回测试线程。 */
    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            result = runCatching(block)
        }
        return requireNotNull(result).getOrThrow()
    }

    /** 断言 [input] 被识别为视频 ID 并打开了视频详情页，返回详情页的路由。 */
    private fun assertOpensVideoDetail(input: String): VideoDetailRoute {
        val handled = onMain { navController.navigateToVideoById(input) }

        assertThat(handled).isTrue()
        val top = requireNotNull(navController.currentBackStack.value.lastOrNull())
        assertThat(top.destination.hasRoute(VideoDetailRoute::class)).isTrue()
        return top.toRoute()
    }

    /** 断言 [input] 没有被识别为视频 ID，返回栈保持原样。 */
    private fun assertFallsBackToSearch(input: String) {
        val depthBefore = navController.currentBackStack.value.size

        val handled = onMain { navController.navigateToVideoById(input) }

        assertThat(handled).isFalse()
        assertThat(navController.currentBackStack.value.size).isEqualTo(depthBefore)
    }

    @Test
    fun bvId_opensVideoDetail() {
        val route = assertOpensVideoDetail("BV17x411w7KC")

        assertThat(route).isEqualTo(VideoDetailRoute(aid = 170001L, bvid = "BV17x411w7KC"))
    }

    @Test
    fun bvIdWithSurroundingWhitespace_opensVideoDetail() {
        val route = assertOpensVideoDetail("  BV17x411w7KC ")

        assertThat(route).isEqualTo(VideoDetailRoute(aid = 170001L, bvid = "BV17x411w7KC"))
    }

    @Test
    fun lowercaseBvPrefix_opensVideoDetail() {
        val route = assertOpensVideoDetail("bv17x411w7KC")

        assertThat(route).isEqualTo(VideoDetailRoute(aid = 170001L, bvid = "BV17x411w7KC"))
    }

    @Test
    fun avNumber_opensVideoDetail_likeBvid() {
        val route = assertOpensVideoDetail("av170001")

        assertThat(route).isEqualTo(VideoDetailRoute(aid = 170001L, bvid = "BV17x411w7KC"))
    }

    @Test
    fun videoLink_opensVideoDetail() {
        val route = assertOpensVideoDetail("https://www.bilibili.com/video/BV17x411w7KC?p=2")

        assertThat(route).isEqualTo(VideoDetailRoute(aid = 170001L, bvid = "BV17x411w7KC"))
    }

    @Test
    fun keyword_fallsBackToSearch() {
        assertFallsBackToSearch("猫咪")
    }

    @Test
    fun bvidWithTypo_fallsBackToSearch() {
        // 含 0 的 BV 号是手误，不能换算成别的视频送过去
        assertFallsBackToSearch("BV10x411w7KC")
    }
}
