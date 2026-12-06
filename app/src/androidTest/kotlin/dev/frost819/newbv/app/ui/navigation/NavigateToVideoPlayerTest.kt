package dev.frost819.newbv.app.ui.navigation

import android.content.Context
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph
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
 * [navigateToVideoPlayer] 的插桩测试。
 *
 * 用真实的 [NavHostController] 与类型安全路由图验证返回栈：进入播放器时保持栈中只有一个播放器，
 * 同时把旧播放器之上打开的页面（UP 主页、详情页等）放回新播放器之下（#366 回归）。
 *
 * NavController 的生命周期要求在主线程上操作，所有导航都经 [onMain] 执行。
 */
@RunWith(AndroidJUnit4::class)
class NavigateToVideoPlayerTest {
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
                    composable<VideoDetailRoute> {}
                    composable<VideoPlayerRoute> {}
                    composable<UserSpaceRoute> {}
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

    /** 把返回栈中的页面转换成可读的序列，如 `[Home, UserSpace(7), Player(2)]`（不含路由图自身）。 */
    private fun stack(): List<String> =
        navController.currentBackStack.value.mapNotNull { entry ->
            val destination = entry.destination
            if (destination is NavGraph) {
                return@mapNotNull null
            }
            when {
                destination.hasRoute(HomeRoute::class) -> "Home"
                destination.hasRoute(VideoDetailRoute::class) -> "Detail(${entry.toRoute<VideoDetailRoute>().aid})"
                destination.hasRoute(VideoPlayerRoute::class) -> "Player(${entry.toRoute<VideoPlayerRoute>().aid})"
                destination.hasRoute(UserSpaceRoute::class) -> "UserSpace(${entry.toRoute<UserSpaceRoute>().mid})"
                else -> error("Unexpected destination $destination")
            }
        }

    private fun play(aid: Long) {
        navController.navigateToVideoPlayer(VideoPlayerRoute(aid = aid, cid = aid * 10))
    }

    private fun topEntry(): NavBackStackEntry = requireNotNull(navController.currentBackStack.value.lastOrNull())

    @Test
    fun withoutPlayerInStack_pushesPlayerOnTop() {
        val stack =
            onMain {
                play(1)
                stack()
            }

        assertThat(stack).containsExactly("Home", "Player(1)").inOrder()
    }

    @Test
    fun replacesExistingPlayerOnTop() {
        val stack =
            onMain {
                play(1)
                // 播放器内切到另一个视频（如相关视频直进）
                play(2)
                stack()
            }

        assertThat(stack).containsExactly("Home", "Player(2)").inOrder()
    }

    @Test
    fun keepsPagesAboveOldPlayer_belowNewPlayer() {
        val stack =
            onMain {
                play(1)
                navController.navigate(UserSpaceRoute(mid = 7, name = "up"))
                // 从 UP 主页点视频直进播放
                play(2)
                stack()
            }

        assertThat(stack).containsExactly("Home", "UserSpace(7)", "Player(2)").inOrder()
    }

    @Test
    fun backFromNewPlayer_returnsToThePageTheVideoWasOpenedFrom() {
        val topRoute =
            onMain {
                play(1)
                navController.navigate(UserSpaceRoute(mid = 7, name = "up"))
                play(2)

                assertThat(navController.popBackStack()).isTrue()

                // 放回去的页面是新的返回栈条目，参数保持不变
                val top = topEntry()
                assertThat(top.destination.hasRoute(UserSpaceRoute::class)).isTrue()
                top.toRoute<UserSpaceRoute>()
            }

        assertThat(topRoute).isEqualTo(UserSpaceRoute(mid = 7, name = "up"))
    }

    @Test
    fun keepsEveryPageAboveOldPlayer_inOriginalOrder() {
        val stack =
            onMain {
                play(1)
                // 播放器 → 详情 → UP 主页
                navController.navigate(VideoDetailRoute(aid = 10))
                navController.navigate(UserSpaceRoute(mid = 7))

                play(2)
                stack()
            }

        assertThat(stack).containsExactly("Home", "Detail(10)", "UserSpace(7)", "Player(2)").inOrder()
    }

    @Test
    fun pagesBelowOldPlayer_areUntouched() {
        val stack =
            onMain {
                // 首页 → 详情 → 播放器
                navController.navigate(VideoDetailRoute(aid = 10))
                play(1)

                // 详情页在播放器之下，不会被动到
                play(2)
                stack()
            }

        assertThat(stack).containsExactly("Home", "Detail(10)", "Player(2)").inOrder()
    }

    @Test
    fun detailOpenedFromPlayer_isKeptBelowNewPlayer() {
        val backTarget =
            onMain {
                play(1)
                // 播放器内打开详情，再从详情页播放
                navController.navigateToVideoDetailFromPlayer(aid = 10)
                play(2)

                assertThat(stack()).containsExactly("Home", "Detail(10)", "Player(2)").inOrder()

                navController.popBackStack()
                topEntry().destination.hasRoute(VideoDetailRoute::class)
            }

        assertThat(backTarget).isTrue()
    }

    @Test
    fun newPlayerCarriesItsArguments() {
        val player =
            onMain {
                play(1)
                navController.navigate(UserSpaceRoute(mid = 7))
                play(42)

                topEntry().toRoute<VideoPlayerRoute>()
            }

        assertThat(player.aid).isEqualTo(42)
        assertThat(player.cid).isEqualTo(420)
    }
}
