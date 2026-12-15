package dev.frost819.newbv.app.viewmodel.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.frost819.newbv.app.data.AccountRepositoryImpl
import dev.frost819.newbv.app.data.BlockRepository
import dev.frost819.newbv.app.viewmodel.common.LatestRequest
import dev.frost819.newbv.biliapi.entity.home.RecommendPage
import dev.frost819.newbv.biliapi.entity.rank.PopularVideoData
import dev.frost819.newbv.biliapi.entity.rank.PopularVideoPage
import dev.frost819.newbv.biliapi.entity.ugc.UgcItem
import dev.frost819.newbv.biliapi.entity.user.DynamicVideo
import dev.frost819.newbv.biliapi.entity.user.DynamicVideoData
import dev.frost819.newbv.biliapi.repositories.RecommendVideoRepository
import dev.frost819.newbv.biliapi.repositories.UserRepository
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.core.util.onFailureExceptCancellation
import dev.frost819.newbv.data.datastore.Prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import javax.inject.Inject
import dev.frost819.newbv.biliapi.entity.ApiType as BiliApiType
import dev.frost819.newbv.data.datastore.ApiType as DataApiType

/** 网络请求超时时间（毫秒）。 */
private const val LOAD_TIMEOUT_MS = 10_000L

/**
 * 首页 Tab 状态。
 */
data class HomeUiState(
    val recommendItems: List<UgcItem> = emptyList(),
    val recommendLoading: Boolean = false,
    val recommendHasMore: Boolean = true,
    val recommendError: Boolean = false,
    val popularItems: List<UgcItem> = emptyList(),
    val popularLoading: Boolean = false,
    val popularHasMore: Boolean = true,
    val popularError: Boolean = false,
    val dynamicItems: List<DynamicVideo> = emptyList(),
    val dynamicLoading: Boolean = false,
    val dynamicHasMore: Boolean = true,
    val dynamicError: Boolean = false,
    val isLogin: Boolean = false,
    val currentUid: Long = 0L,
)

/**
 * 首页 ViewModel。
 *
 * 管理推荐、热门、动态三个 Tab 的数据加载、分页、刷新。
 * 使用 [StateFlow] 暴露状态，UI 通过 [uiState] 观察。
 *
 * @property recommendVideoRepository 推荐/热门数据仓库。
 * @property userRepository 动态数据仓库。
 * @property accountRepository 账户仓库（监听登录状态变化）。
 * @property blockRepository 用户黑名单：推荐与热门里不再出现拉黑 UP 的稿件
 */
@HiltViewModel
class HomeViewModel
    @Inject
    constructor(
        private val recommendVideoRepository: RecommendVideoRepository,
        private val userRepository: UserRepository,
        private val accountRepository: AccountRepositoryImpl,
        private val blockRepository: BlockRepository,
    ) : ViewModel() {
        private val logger = Loggers.get("HomeViewModel")

        /** 将 data 层 ApiType 映射为 bili-api 层 ApiType。 */
        private fun prefApiType(): BiliApiType =
            when (Prefs.apiType) {
                DataApiType.Web -> BiliApiType.Web
                DataApiType.App -> BiliApiType.App
            }

        private val _uiState = MutableStateFlow(HomeUiState())
        val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

        private var recommendNextPage = RecommendPage()
        private var popularNextPage = PopularVideoPage()
        private var dynamicCurrentPage = 0
        private var dynamicHistoryOffset: String? = null
        private var dynamicUpdateBaseline: String? = null

        /** 三个数据源各自的「最新一轮」：刷新、切换账号时作废进行中的加载（见 [LatestRequest]）。 */
        private val recommendRequest = LatestRequest()
        private val popularRequest = LatestRequest()
        private val dynamicRequest = LatestRequest()

        init {
            // 记下当前账号：否则账号状态的首个值会被当成「换号」，刚发出的三个请求立刻被取消重发一遍
            _uiState.update {
                it.copy(isLogin = Prefs.isLogin, currentUid = if (Prefs.isLogin) Prefs.uid else 0L)
            }
            loadRecommend()
            loadPopular()
            if (Prefs.isLogin) loadDynamic()

            viewModelScope.launch {
                accountRepository.uiState
                    .map { it.uid to it.isLogin }
                    .distinctUntilChanged()
                    .collect { (uid, isLogin) ->
                        if (isLogin != _uiState.value.isLogin) {
                            updateLoginState(isLogin)
                        } else if (isLogin && uid != 0L && uid != _uiState.value.currentUid) {
                            onUserSwitched(uid)
                        }
                    }
            }
        }

        /**
         * 加载推荐视频。
         *
         * 列表为空时视为首次加载，连续请求直到 >= 24 条或达到 3 次上限；
         * 列表非空时视为加载更多，只请求一页。加载中重复调用被忽略；
         * 刷新（[refreshRecommend]）会作废进行中的加载。
         *
         * 每页请求使用独立的 [LOAD_TIMEOUT_MS] 超时：首次补齐首屏时某一页超时
         * 不应导致已加载的数据被标记为失败（避免"部分列表 + 报错"）。仅当列表
         * 最终为空时才置 [HomeUiState.recommendError]。
         */
        fun loadRecommend() {
            loadRecommend(force = false)
        }

        private fun loadRecommend(force: Boolean) {
            if (!force && _uiState.value.recommendLoading) return
            recommendRequest.restart(viewModelScope) { generation ->
                _uiState.update { it.copy(recommendLoading = true, recommendError = false) }

                // 首次加载（列表为空）需要连续请求补齐首屏；已有数据时每次只追加一页，
                val current = _uiState.value
                val isFirstLoad = current.recommendItems.isEmpty()
                val maxLoadCount = if (isFirstLoad) 3 else 1
                var loadCount = 0
                var failed = false
                while (loadCount < maxLoadCount) {
                    val data =
                        try {
                            withTimeout(LOAD_TIMEOUT_MS) {
                                recommendVideoRepository.getRecommendVideos(
                                    page = recommendNextPage,
                                    preferApiType = prefApiType(),
                                )
                            }
                        } catch (error: TimeoutCancellationException) {
                            logger.error(error) { "Load recommend videos timeout" }
                            failed = true
                            break
                        } catch (error: CancellationException) {
                            // 非超时的取消（如 ViewModel cleared）必须重新抛出，否则破坏取消机制
                            throw error
                        } catch (error: Throwable) {
                            logger.error(error) { "Failed to load recommend videos" }
                            failed = true
                            break
                        }

                    // 刷新、切换账号会开始新一轮：旧一轮的页码与结果都不能再落地
                    if (!recommendRequest.isCurrent(generation)) return@restart
                    recommendNextPage = data.nextPage
                    if (data.items.isEmpty()) {
                        _uiState.update { it.copy(recommendHasMore = false) }
                        break
                    }
                    // 黑名单在放进状态前过滤；取消屏蔽后要刷新才会重新出现
                    _uiState.update {
                        it.copy(
                            recommendItems =
                                it.recommendItems + blockRepository.filterUnblocked(data.items) { it.authorMid },
                        )
                    }
                    loadCount++
                    if (!isFirstLoad || _uiState.value.recommendItems.size >= 24) break
                }
                if (!recommendRequest.isCurrent(generation)) return@restart

                // 首屏补齐过程中某一页失败时保留已加载内容，同时把错误交给底部提示重试。
                // 不再静默停止：App 接口过滤卡片后列表可能偏短，用户会看到「加载不完整」
                // 却没有任何可操作提示（issue #285）。
                _uiState.update { it.copy(recommendLoading = false, recommendError = failed) }
            }
        }

        /**
         * 清空推荐数据并重新加载。
         */
        fun refreshRecommend() {
            // 进行中的翻页属于旧的一轮：不取消的话，它会带着旧页码回来，落在刚清空的列表上
            recommendNextPage = RecommendPage()
            _uiState.update {
                it.copy(recommendItems = emptyList(), recommendHasMore = true, recommendError = false)
            }
            loadRecommend(force = true)
        }

        /**
         * 加载更多热门视频。
         *
         * 超过 [LOAD_TIMEOUT_MS] 未返回时标记为加载失败。
         */
        fun loadPopular() {
            loadPopular(force = false)
        }

        private fun loadPopular(force: Boolean) {
            if (!force && _uiState.value.popularLoading) return
            popularRequest.restart(viewModelScope) { generation ->
                _uiState.update { it.copy(popularLoading = true, popularError = false) }

                var result: PopularVideoData? = null
                runCatching {
                    withTimeout(LOAD_TIMEOUT_MS) {
                        result =
                            recommendVideoRepository.getPopularVideos(
                                page = popularNextPage,
                                preferApiType = prefApiType(),
                            )
                    }
                }.onFailureExceptCancellation { error ->
                    logger.error(error) { "Failed to load popular videos" }
                    if (popularRequest.isCurrent(generation)) {
                        _uiState.update { it.copy(popularError = true) }
                    }
                }

                // 刷新、切换账号会开始新一轮：旧一轮的结果与页码都不能再落地
                if (!popularRequest.isCurrent(generation)) return@restart
                result?.let { data ->
                    popularNextPage = data.nextPage
                    _uiState.update {
                        it.copy(
                            popularItems =
                                it.popularItems +
                                    blockRepository.filterUnblocked(
                                        data.list,
                                    ) { it.authorMid },
                            popularHasMore = !data.noMore,
                        )
                    }
                }
                _uiState.update { it.copy(popularLoading = false) }
            }
        }

        /**
         * 清空热门数据并重新加载。
         */
        fun refreshPopular() {
            // 进行中的加载属于旧的一轮：不取消的话，它会带着旧页码回来，落在刚清空的列表上
            popularNextPage = PopularVideoPage()
            _uiState.update {
                it.copy(popularItems = emptyList(), popularHasMore = true, popularError = false)
            }
            loadPopular(force = true)
        }

        /**
         * 加载更多动态视频。
         *
         * 需要登录，未登录时不执行。
         * 超过 [LOAD_TIMEOUT_MS] 未返回时标记为加载失败。
         */
        fun loadDynamic() {
            loadDynamic(force = false)
        }

        private fun loadDynamic(force: Boolean) {
            if (!_uiState.value.isLogin) return
            if (!force && (_uiState.value.dynamicLoading || !_uiState.value.dynamicHasMore)) return
            dynamicRequest.restart(viewModelScope) { generation ->
                _uiState.update { it.copy(dynamicLoading = true, dynamicError = false) }

                val nextPage = dynamicCurrentPage + 1
                var result: DynamicVideoData? = null
                runCatching {
                    withTimeout(LOAD_TIMEOUT_MS) {
                        result =
                            userRepository.getDynamicVideos(
                                page = nextPage,
                                offset = dynamicHistoryOffset.orEmpty(),
                                updateBaseline = dynamicUpdateBaseline.orEmpty(),
                                preferApiType = prefApiType(),
                            )
                    }
                }.onFailureExceptCancellation { error ->
                    logger.error(error) { "Failed to load dynamic videos" }
                    if (dynamicRequest.isCurrent(generation)) {
                        _uiState.update { it.copy(dynamicError = true) }
                    }
                }

                // 刷新、退出登录、切换账号会开始新一轮：旧一轮的结果不能落到别人的列表上
                if (!dynamicRequest.isCurrent(generation)) return@restart
                result?.let { data ->
                    dynamicCurrentPage = nextPage
                    dynamicHistoryOffset = data.historyOffset
                    dynamicUpdateBaseline = data.updateBaseline
                    _uiState.update {
                        it.copy(
                            dynamicItems = it.dynamicItems + data.videos,
                            dynamicHasMore = data.hasMore,
                        )
                    }
                }
                _uiState.update { it.copy(dynamicLoading = false) }
            }
        }

        /**
         * 清空动态数据并重新加载。
         */
        fun refreshDynamic() {
            // 进行中的加载属于旧的一轮：不取消的话，它会带着旧游标回来，落在刚清空的列表上
            dynamicCurrentPage = 0
            dynamicHistoryOffset = null
            dynamicUpdateBaseline = null
            _uiState.update {
                it.copy(dynamicItems = emptyList(), dynamicHasMore = true, dynamicError = false)
            }
            loadDynamic(force = true)
        }

        /**
         * 刷新指定 Tab 的数据。
         *
         * @param tab 目标 Tab。
         */
        fun refresh(tab: dev.frost819.newbv.data.datastore.HomeTopNavItem) {
            when (tab) {
                dev.frost819.newbv.data.datastore.HomeTopNavItem.Recommend -> refreshRecommend()
                dev.frost819.newbv.data.datastore.HomeTopNavItem.Popular -> refreshPopular()
                dev.frost819.newbv.data.datastore.HomeTopNavItem.Dynamics -> refreshDynamic()
            }
        }

        /**
         * 加载指定 Tab 的更多数据。
         *
         * @param tab 目标 Tab。
         */
        fun loadMore(tab: dev.frost819.newbv.data.datastore.HomeTopNavItem) {
            when (tab) {
                dev.frost819.newbv.data.datastore.HomeTopNavItem.Recommend -> loadRecommend()
                dev.frost819.newbv.data.datastore.HomeTopNavItem.Popular -> loadPopular()
                dev.frost819.newbv.data.datastore.HomeTopNavItem.Dynamics -> loadDynamic()
            }
        }

        /**
         * 更新登录状态（登录/登出时调用）。
         */
        fun updateLoginState(isLogin: Boolean) {
            _uiState.update {
                it.copy(isLogin = isLogin, currentUid = if (isLogin) accountRepository.uiState.value.uid else 0L)
            }
            if (isLogin) {
                if (_uiState.value.dynamicItems.isEmpty()) loadDynamic()
            } else {
                // 上一个账号的动态还在路上：作废它，不然退出之后又会写回列表
                dynamicRequest.cancel()
                dynamicCurrentPage = 0
                dynamicHistoryOffset = null
                dynamicUpdateBaseline = null
                // 被作废的那一轮不会再收尾，加载态要在这里收掉
                _uiState.update {
                    it.copy(
                        dynamicItems = emptyList(),
                        dynamicHasMore = true,
                        dynamicError = false,
                        dynamicLoading = false,
                        currentUid = 0L,
                    )
                }
            }
        }

        /**
         * 切换用户后刷新所有数据。
         *
         * 清空推荐/热门/动态列表并重新加载，确保展示新用户的个性化内容。
         *
         * @param uid 新用户 UID。
         */
        private fun onUserSwitched(uid: Long) {
            _uiState.update { it.copy(currentUid = uid) }
            refreshRecommend()
            refreshPopular()
            refreshDynamic()
        }
    }
