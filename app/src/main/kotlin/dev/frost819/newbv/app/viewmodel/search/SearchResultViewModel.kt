package dev.frost819.newbv.app.viewmodel.search

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.frost819.newbv.app.data.BlockRepository
import dev.frost819.newbv.app.ui.state.search.SearchResultItem
import dev.frost819.newbv.app.ui.state.search.SearchResultUiState
import dev.frost819.newbv.app.ui.state.search.TypedSearchResult
import dev.frost819.newbv.biliapi.entity.ApiType
import dev.frost819.newbv.biliapi.repositories.SearchFilterDuration
import dev.frost819.newbv.biliapi.repositories.SearchFilterOrderType
import dev.frost819.newbv.biliapi.repositories.SearchRepository
import dev.frost819.newbv.biliapi.repositories.SearchType
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.core.util.onFailureExceptCancellation
import dev.frost819.newbv.data.datastore.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import javax.inject.Inject
import dev.frost819.newbv.data.datastore.ApiType as DataApiType

/**
 * 搜索结果页 ViewModel。
 *
 * 管理 5 类搜索结果（视频/番剧/影视/用户/直播间）的加载、分页、筛选。
 *
 * 搜索关键词由导航路由 [dev.frost819.newbv.app.ui.navigation.SearchResultRoute] 经
 * [SavedStateHandle] 传入，在初始化时自动加载。ViewModel 在导航返回时被保留，
 * 因此从详情页返回不会重复加载。
 *
 * @param searchRepository 搜索数据仓库
 * @param savedStateHandle 导航参数（keyword）
 * @param blockRepository 用户黑名单：视频结果里不再出现拉黑 UP 的稿件
 */
@HiltViewModel
class SearchResultViewModel
    @Inject
    constructor(
        private val searchRepository: SearchRepository,
        savedStateHandle: SavedStateHandle,
        private val blockRepository: BlockRepository,
    ) : ViewModel() {
        private val logger = Loggers.get("SearchResultViewModel")

        /** 路由传入的搜索关键词。 */
        private val routeKeyword: String = savedStateHandle.get<String>("keyword").orEmpty()

        companion object {
            private const val LOAD_TIMEOUT_MS = 10_000L
        }

        private val _uiState = MutableStateFlow(SearchResultUiState())
        val uiState = _uiState.asStateFlow()

        /**
         * 搜索代次，每调用一次 [search] 加一。
         *
         * 重新搜索（换筛选条件）时，上一轮可能还有请求没回来。每个请求记住自己属于哪一代，
         * 响应到达时代次已经变了就直接丢弃，否则旧条件的结果会混进新结果里，分页页码也会错位。
         */
        private var searchGeneration = 0

        init {
            if (routeKeyword.isNotBlank()) {
                search(routeKeyword)
            }
        }

        /**
         * 设置搜索关键词并启动搜索。
         *
         * 重置所有分页和结果，对 4 种类型并行加载第一页。
         */
        fun search(keyword: String) {
            searchGeneration++
            val generation = searchGeneration
            _uiState.update {
                it.copy(
                    keyword = keyword,
                    results =
                        SearchType.entries.associateWith { type ->
                            TypedSearchResult(type = type)
                        },
                )
            }
            SearchType.entries.forEach { loadMore(it, generation) }
        }

        /**
         * 切换当前激活的搜索类型 Tab。
         */
        fun switchType(type: SearchType) {
            _uiState.update { it.copy(activeType = type) }
            val result = _uiState.value.results[type] ?: return
            if (result.items.isEmpty() && !result.isLoading && result.hasMore) {
                loadMore(type)
            }
        }

        /**
         * 加载更多数据。
         *
         * 若当前类型正在加载或已无更多数据，则跳过。
         */
        fun loadMore(type: SearchType) = loadMore(type, searchGeneration)

        private fun loadMore(
            type: SearchType,
            generation: Int,
        ) {
            val state = _uiState.value
            val keyword = state.keyword
            if (keyword.isBlank()) return

            val result = state.results[type] ?: return
            if (result.isLoading || !result.hasMore) return

            updateResult(type) { it.copy(isLoading = true, error = false) }

            viewModelScope.launch {
                runCatching {
                    withTimeout(LOAD_TIMEOUT_MS) {
                        searchRepository.searchType(
                            keyword = keyword,
                            type = type,
                            tid = null,
                            order = state.selectedOrder,
                            duration = state.selectedDuration,
                            page = result.page,
                            preferApiType = if (Prefs.apiType == DataApiType.App) ApiType.App else ApiType.Web,
                        )
                    }
                }.onSuccess { searchResult ->
                    // 响应属于已经作废的一轮搜索：结果和页码都不能再用
                    if (generation != searchGeneration) return@onSuccess
                    val newItems =
                        when (type) {
                            // 黑名单在放进状态前过滤；取消屏蔽后要重新搜索才会出现
                            SearchType.Video ->
                                blockRepository
                                    .filterUnblocked(searchResult.videos) { it.mid }
                                    .map { SearchResultItem.VideoItem(it) }
                            SearchType.MediaBangumi, SearchType.MediaFt ->
                                searchResult.pgcs.map {
                                    SearchResultItem.PgcItem(
                                        it,
                                    )
                                }
                            SearchType.BiliUser -> searchResult.users.map { SearchResultItem.UserItem(it) }
                            SearchType.LiveRoom -> searchResult.liveRooms.map { SearchResultItem.LiveRoomItem(it) }
                        }
                    updateResult(type) {
                        val existingIds =
                            it.items
                                .mapNotNull { item ->
                                    when (item) {
                                        is SearchResultItem.VideoItem -> "v_${item.video.aid}"
                                        is SearchResultItem.PgcItem -> "p_${item.pgc.seasonId}"
                                        is SearchResultItem.UserItem -> "u_${item.user.mid}"
                                        is SearchResultItem.LiveRoomItem -> "l_${item.room.roomId}"
                                    }
                                }.toSet()
                        val dedupedNewItems =
                            newItems.filter { item ->
                                val key =
                                    when (item) {
                                        is SearchResultItem.VideoItem -> "v_${item.video.aid}"
                                        is SearchResultItem.PgcItem -> "p_${item.pgc.seasonId}"
                                        is SearchResultItem.UserItem -> "u_${item.user.mid}"
                                        is SearchResultItem.LiveRoomItem -> "l_${item.room.roomId}"
                                    }
                                key !in existingIds
                            }
                        // hasMore 由 Repository 根据 API 返回的 numPages 判断
                        val hasMore = searchResult.hasMore && dedupedNewItems.isNotEmpty()
                        it.copy(
                            items = it.items + dedupedNewItems,
                            page = searchResult.page,
                            isLoading = false,
                            hasMore = hasMore,
                            error = false,
                        )
                    }
                    logger.info {
                        "Loaded search result: type=$type, new=${newItems.size}, total=${result.items.size + newItems.size}"
                    }
                }.onFailureExceptCancellation { e ->
                    if (generation != searchGeneration) return@onFailureExceptCancellation
                    logger.warn { "Failed to load search result: type=$type, $e" }
                    updateResult(type) { it.copy(isLoading = false, error = true) }
                }
            }
        }

        /**
         * 更新筛选条件并重新搜索。
         */
        fun updateFilter(
            order: SearchFilterOrderType,
            duration: SearchFilterDuration,
        ) {
            _uiState.update {
                it.copy(selectedOrder = order, selectedDuration = duration, showFilter = false)
            }
            search(_uiState.value.keyword)
        }

        /** 显示/隐藏筛选弹窗。 */
        fun toggleFilter(show: Boolean) {
            _uiState.update { it.copy(showFilter = show) }
        }

        private fun updateResult(
            type: SearchType,
            block: (TypedSearchResult) -> TypedSearchResult,
        ) {
            _uiState.update { state ->
                val current = state.results[type] ?: return@update state
                state.copy(results = state.results.toMutableMap().apply { put(type, block(current)) })
            }
        }
    }
