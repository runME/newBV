package dev.frost819.newbv.app.ui.navigation

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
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
import dev.frost819.newbv.data.datastore.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * [navigateFromSearch] 的插桩测试。
 *
 * 用真实的 [NavHostController] 验证：BV 号直接打开对应视频（遵循「显示视频信息」偏好），
 * 其他关键词进入搜索结果页（#370）。
 *
 * NavController 的生命周期要求在主线程上操作，所有导航都经 [onMain] 执行。
 */
@RunWith(AndroidJUnit4::class)
class NavigateFromSearchTest {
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
                    composable<VideoPlayerRoute> {}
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

    @Test
    fun bvId_opensVideoDetail_whenShowVideoInfoIsOn() {
        Prefs.showVideoInfo = true

        onMain { navController.navigateFromSearch("BV17x411w7KC") }

        val top = requireNotNull(navController.currentBackStack.value.lastOrNull())
        assertThat(top.destination.hasRoute(VideoDetailRoute::class)).isTrue()
        assertThat(top.toRoute<VideoDetailRoute>()).isEqualTo(VideoDetailRoute(aid = 170001L, bvid = "BV17x411w7KC"))
    }

    @Test
    fun bvId_startsPlayback_whenShowVideoInfoIsOff() {
        Prefs.showVideoInfo = false

        onMain { navController.navigateFromSearch("  BV17x411w7KC ") }

        val top = requireNotNull(navController.currentBackStack.value.lastOrNull())
        assertThat(top.destination.hasRoute(VideoPlayerRoute::class)).isTrue()
        assertThat(top.toRoute<VideoPlayerRoute>().aid).isEqualTo(170001L)
        assertThat(top.toRoute<VideoPlayerRoute>().bvid).isEqualTo("BV17x411w7KC")
    }

    @Test
    fun keyword_opensSearchResult_withTrimmedKeyword() {
        onMain { navController.navigateFromSearch("  猫咪 ") }

        val top = requireNotNull(navController.currentBackStack.value.lastOrNull())
        assertThat(top.destination.hasRoute(SearchResultRoute::class)).isTrue()
        assertThat(top.toRoute<SearchResultRoute>()).isEqualTo(SearchResultRoute(keyword = "猫咪"))
    }

    @Test
    fun avNumber_opensVideoDetail_likeBvid() {
        Prefs.showVideoInfo = true

        onMain { navController.navigateFromSearch("av170001") }

        val top = requireNotNull(navController.currentBackStack.value.lastOrNull())
        assertThat(top.destination.hasRoute(VideoDetailRoute::class)).isTrue()
        assertThat(top.toRoute<VideoDetailRoute>()).isEqualTo(VideoDetailRoute(aid = 170001L, bvid = "BV17x411w7KC"))
    }

    @Test
    fun videoLink_opensVideoDetail() {
        Prefs.showVideoInfo = true

        onMain { navController.navigateFromSearch("https://www.bilibili.com/video/BV17x411w7KC?p=2") }

        val top = requireNotNull(navController.currentBackStack.value.lastOrNull())
        assertThat(top.destination.hasRoute(VideoDetailRoute::class)).isTrue()
        assertThat(top.toRoute<VideoDetailRoute>()).isEqualTo(VideoDetailRoute(aid = 170001L, bvid = "BV17x411w7KC"))
    }

    @Test
    fun bvidWithTypo_isTreatedAsKeyword() {
        // 含 0 的 BV 号是手误，不能换算成别的视频送过去
        Prefs.showVideoInfo = false

        onMain { navController.navigateFromSearch("BV10x411w7KC") }

        val top = requireNotNull(navController.currentBackStack.value.lastOrNull())
        assertThat(top.destination.hasRoute(SearchResultRoute::class)).isTrue()
        assertThat(top.toRoute<SearchResultRoute>()).isEqualTo(SearchResultRoute(keyword = "BV10x411w7KC"))
    }

    @Test
    fun lowercaseBvPrefix_isTreatedAsKeyword() {
        Prefs.showVideoInfo = false

        onMain { navController.navigateFromSearch("bv17x411w7KC") }

        val top = requireNotNull(navController.currentBackStack.value.lastOrNull())
        assertThat(top.destination.hasRoute(SearchResultRoute::class)).isTrue()
    }

    companion object {
        @JvmStatic
        @BeforeClass
        fun initPrefs() {
            val context = ApplicationProvider.getApplicationContext<Context>()
            Prefs.resetForTesting()
            Prefs.init(
                PreferenceDataStoreFactory.create(
                    scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob()),
                    produceFile = { File(context.cacheDir, "navigate_from_search_test.preferences_pb") },
                ),
            )
        }
    }
}
