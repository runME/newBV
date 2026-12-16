package dev.frost819.newbv.app.network

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.frost819.newbv.app.data.BlockRepository
import dev.frost819.newbv.app.data.BlockedUser
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.data.repository.SearchHistoryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.IdentityHashMap
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/** 手机端一次能发来的搜索词长度上限。 */
internal const val REMOTE_INPUT_MAX_KEYWORD_LENGTH = 100

/** 手机输入页的路径；二维码里编的就是带访问码的这个地址。 */
internal const val REMOTE_INPUT_PATH = "/input"

/**
 * 手机辅助输入在电视这一侧要做的事。[HttpServer] 的手机输入路由只在这里配了的时候才有。
 *
 * [submitSearch] / [block] / [unblock] 在本地服务的请求线程上调用，实现方自己保证线程安全。
 */
interface RemoteInputApi {
    /**
     * 手机发来一个搜索词。
     *
     * @return 电视端收下了没有：没有页面在等搜索词时为 false，这时也不记搜索历史
     */
    suspend fun submitSearch(keyword: String): Boolean

    /** 现在能不能发搜索词：电视端开着搜索输入页、搜索结果页或页内搜索的弹窗，并且用户打开过手机输入的二维码。 */
    fun acceptsSearch(): Boolean

    /** 当前黑名单。 */
    fun blockedUsers(): List<BlockedUser>

    /**
     * 拉黑一个 UP。
     *
     * @param mid UP 主 mid，不大于 0 时什么都不做
     * @param name UP 主名字，只用于展示
     */
    suspend fun block(
        mid: Long,
        name: String,
    )

    /** 取消拉黑；不在名单里时什么都不做。 */
    suspend fun unblock(mid: Long)
}

/**
 * 手机辅助输入：让局域网里的手机替电视输入搜索词、管理屏蔽名单。
 *
 * 复用日志页那个带访问码的本地服务（[HttpServer]）。页面说自己用得上时 [retain]，用户打开二维码时 [activate]，
 * 两样都满足服务才启动；最后一个页面离开时 [release] 把服务停掉、访问码作废——不为一个还没用上的功能
 * 一直开着局域网服务。
 *
 * 搜索词走 [keywords]，由 [dev.frost819.newbv.app.ui.navigation.AppNavHost] 收集并跳到搜索结果页：它一直在组合树里，
 * 所以人在结果页、搜索输入页已经不在屏幕上的时候，手机接着发也能搜。
 *
 * 历史、收藏、空间页的页内搜索只要到了词、不跳页：弹窗开着时 [retainFilter]，这期间手机发来的词改走 [filterKeywords]
 * （见 [submitSearch]），不记搜索历史。
 *
 * [retain] / [release] / [activate] 只在主线程上调用（Compose 的副作用里）。
 *
 * 和日志页不会同时占用服务：日志页在设置里，搜索页在主页，导航上碰不到一起。要是以后能从搜索页进日志页，
 * 得先把「离开日志页就停服务」改成按使用者计数（见 `LogViewerViewModel.onCleared`）。
 *
 * @param httpServerProvider 本地服务；用 [Provider] 是因为 [HttpServer] 反过来拿着本类（它要调本类的接口）
 * @param blockRepository 黑名单；它不是线程安全的，写都在主线程上做
 * @param searchHistoryRepository 搜索历史：手机发的搜索词和遥控器输入的一样记
 * @param context 应用上下文，取局域网地址用
 */
@Singleton
class RemoteInputService
    @Inject
    constructor(
        private val httpServerProvider: Provider<HttpServer>,
        private val blockRepository: BlockRepository,
        private val searchHistoryRepository: SearchHistoryRepository,
        @ApplicationContext context: Context,
    ) : RemoteInputApi {
        private val logger = Loggers.get("RemoteInputService")

        /**
         * 一个还在页面上的使用者：同一个令牌可以 retain 多次，[search] 为 true 的页面在等搜索词，
         * [filter] 为 true 的页内搜索弹窗在等筛选用关键词（这时不走 [RemoteInputService.keywords]）。
         */
        private class Owner(
            var count: Int,
            val search: Boolean,
            val filter: Boolean = false,
        )

        /** 主线程访问。键是页面给的令牌，按引用相等比较。 */
        private val owners = IdentityHashMap<Any, Owner>()

        /** 用户打开过二维码；最后一个页面离开时复位。 */
        private var activated = false

        /**
         * `activated` 且有页面在等搜索词。请求线程上读，所以是 volatile。
         */
        @Volatile
        private var searchActive = false

        /**
         * `activated` 且有页内搜索的弹窗在等词，手机发来的词要交给它。请求线程上读，所以是 volatile。
         */
        @Volatile
        private var filterActive = false

        /**
         * 服务相关的操作排队在同一条线程上做：进了又出、出了又进时，前一次的「停」不会落到后一次的「起」后面。
         * 进程活着它就一直等着，不占资源。
         */
        private val serverOps = Channel<suspend () -> Unit>(Channel.UNLIMITED)

        /** 每次决定服务的去留就加一；请求线程上读，所以是 volatile。 */
        @Volatile
        private var desiredGeneration = 0

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** 设备在局域网里的地址；测试时换成固定值。 */
        internal var localIpAddress: () -> String = { localIpv4Address(context) }

        private val _url = MutableStateFlow<String?>(null)

        /** 手机输入页的地址（带访问码），服务没在运行时为 null。 */
        val url: StateFlow<String?> = _url.asStateFlow()

        private val _keywords = MutableSharedFlow<String>(extraBufferCapacity = 1)

        /** 手机发来、电视收下的搜索词。没有回放：晚来的订阅者不该补搜一遍旧词。 */
        val keywords: SharedFlow<String> = _keywords.asSharedFlow()

        private val _filterKeywords = MutableSharedFlow<String>(extraBufferCapacity = 1)

        /** 手机发来、交给页内搜索去筛当前页面的词。没有回放，理由同 [keywords]。 */
        val filterKeywords: SharedFlow<String> = _filterKeywords.asSharedFlow()

        init {
            scope.launch {
                for (op in serverOps) op()
            }
        }

        /**
         * 页面说自己用得上手机输入；[release] 之前服务不会被「最后一个页面离开」停掉。
         *
         * @param owner 页面的令牌，按引用相等比较，同一个要配对使用
         * @param search 这个页面是否在等搜索词（搜索输入页、搜索结果页）
         */
        fun retain(
            owner: Any,
            search: Boolean,
        ) {
            val existing = owners[owner]
            if (existing != null) {
                existing.count++
            } else {
                owners[owner] = Owner(count = 1, search = search)
            }
            updateServer()
        }

        /**
         * 页面不再用手机输入。令牌的 retain 都释放完之后它才算离开。
         *
         * @param owner [retain] 时给的令牌
         */
        fun release(owner: Any) {
            val existing = owners[owner] ?: return
            existing.count--
            if (existing.count <= 0) owners.remove(owner)
            updateServer()
        }

        /**
         * 页内搜索的输入弹窗开了：手机发来的词交给它去筛当前页面，不跳到搜索结果页、不记搜索历史。
         *
         * 弹窗开着期间算一个在用的页面（服务不会因为别的页面都走了而停），手机页也收搜索词。
         * 关弹窗时要配对 [releaseFilter]。同一个令牌不要和 [retain] 混用：等的是什么词，在第一次 retain 时就定了。
         *
         * @param owner 弹窗的令牌，按引用相等比较
         */
        fun retainFilter(owner: Any) {
            val existing = owners[owner]
            if (existing != null) {
                existing.count++
            } else {
                owners[owner] = Owner(count = 1, search = false, filter = true)
            }
            updateServer()
        }

        /**
         * 页内搜索的弹窗关了。令牌的 retain 都释放完之后它才算离开。
         *
         * @param owner [retainFilter] 时给的令牌
         */
        fun releaseFilter(owner: Any) = release(owner)

        /**
         * 用户打开了手机输入的二维码：从这一刻起（只要还有页面在用）服务保持运行。
         */
        fun activate() {
            activated = true
            updateServer()
        }

        /** 开着服务、并且有页面在等搜索词。 */
        override fun acceptsSearch(): Boolean = searchActive

        /**
         * 记搜索历史，再把搜索词发给电视端。
         *
         * @throws kotlinx.coroutines.CancellationException 协程被取消时原样抛出
         */
        override suspend fun submitSearch(keyword: String): Boolean {
            if (!searchActive) return false
            // 页内搜索的弹窗在等词时交给它：筛的是当前页面，不算一次搜索，不记历史，也不走 AppNavHost 那条跳页的路。
            // 弹窗和搜索页同时在时以弹窗为先——它是用户此刻正在做的事
            if (filterActive) return _filterKeywords.tryEmit(keyword)
            // 先记历史再发出去：跳到结果页之后搜索输入页就不在组合树里了，没人替它记
            searchHistoryRepository.addHistory(keyword)
            return _keywords.tryEmit(keyword)
        }

        override fun blockedUsers(): List<BlockedUser> = blockRepository.blockedUsers.value

        override suspend fun block(
            mid: Long,
            name: String,
        ) {
            withContext(Dispatchers.Main.immediate) { blockRepository.block(mid, name) }
        }

        override suspend fun unblock(mid: Long) {
            withContext(Dispatchers.Main.immediate) { blockRepository.unblock(mid) }
        }

        /** 按「打开过二维码，并且还有页面在用」决定服务的去留。 */
        private fun updateServer() {
            val shouldRun = activated && owners.isNotEmpty()
            filterActive = activated && owners.values.any { it.filter }
            searchActive = activated && owners.values.any { it.search || it.filter }
            // 二维码立刻收起：停服务要一两秒，不能让用户对着一个已经扫不出来的码继续扫
            if (!shouldRun) _url.value = null
            // 只做排在最后的那一个状态。进了又出、出了又进时，前面被超过的「起」「停」不用各做一遍——
            // 做了的话二维码会亮一下又灭，扫到那一瞬间的人拿到的是一个马上就作废的访问码
            val generation = ++desiredGeneration
            serverOps.trySend {
                if (generation == desiredGeneration) {
                    if (shouldRun) start() else stop()
                }
            }
            // 一个页面都不剩了：下次再进来要重新扫二维码，不在用户没察觉的时候把服务开回去
            if (owners.isEmpty()) activated = false
        }

        private suspend fun start() {
            val running = httpServerProvider.get()
            if (running.isRunning()) return
            running.start()
            val port = running.getPort()
            if (port == null) {
                logger.warn { "Local server did not come up, phone input unavailable" }
                return
            }
            _url.value = running.getAuthorizedUrl("${localIpAddress()}:$port", REMOTE_INPUT_PATH)
            logger.info { "Phone input available on port $port" }
        }

        private suspend fun stop() {
            val running = httpServerProvider.get()
            if (!running.isRunning()) return
            running.stop()
            logger.info { "Phone input server stopped" }
        }
    }
