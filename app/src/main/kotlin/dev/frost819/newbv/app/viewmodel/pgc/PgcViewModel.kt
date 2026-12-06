package dev.frost819.newbv.app.viewmodel.pgc

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.frost819.newbv.biliapi.entity.CarouselData
import dev.frost819.newbv.biliapi.entity.pgc.PgcItem
import dev.frost819.newbv.biliapi.entity.pgc.PgcType
import dev.frost819.newbv.biliapi.repositories.PgcRepository
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.core.util.onFailureExceptCancellation
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import javax.inject.Inject

private const val LOAD_TIMEOUT_MS = 10_000L

/**
 * PGC 影视分区 UI 状态。
 *
 * @property carouselItems 轮播图数据。
 * @property items 当前分区的番剧/影视列表。
 * @property loading 是否正在加载 Feed 数据。
 * @property carouselLoading 是否正在加载轮播图。
 * @property hasMore 是否还有更多数据。
 * @property error Feed 加载是否失败。
 */
data class PgcUiState(
    val carouselItems: List<CarouselData.CarouselItem> = emptyList(),
    val items: List<PgcItem> = emptyList(),
    val loading: Boolean = false,
    val carouselLoading: Boolean = false,
    val hasMore: Boolean = true,
    val error: Boolean = false,
)

/**
 * PGC 影视分区 ViewModel。
 *
 * 管理番剧/国创/电影/纪录片/电视剧/综艺的轮播图和推荐 Feed 数据加载。
 * 轮播图从 PGC 页面 HTML 解析，Feed 使用 cursor 分页。
 * 切换 Tab 时清空重新加载轮播图和 Feed。
 *
 * @param pgcRepository PGC 数据仓库。
 */
@HiltViewModel
class PgcViewModel
    @Inject
    constructor(
        private val pgcRepository: PgcRepository,
    ) : ViewModel() {
        private val logger = Loggers.get("PgcViewModel")

        private val _uiState = MutableStateFlow(PgcUiState())
        val uiState: StateFlow<PgcUiState> = _uiState.asStateFlow()

        /** 当前选中的分区。 */
        private var currentType: PgcType = PgcType.Anime

        /** 当前分区的分页游标。 */
        private var cursor: Int = 0

        /**
         * 加载代次，切换分区或刷新时加一。
         *
         * 上一轮的轮播图和 Feed 请求可能还在路上。每个请求记住自己属于哪一代，
         * 响应到达时代次已经变了就整包丢弃：否则新分区的页面上会出现上一个分区的轮播图，
         * Feed 列表里也会混进上一个分区的条目、游标被它覆盖。
         */
        private var loadGeneration = 0

        /** 进行中的轮播图请求。切换分区或刷新时取消它，省下这次请求。 */
        private var carouselJob: Job? = null

        /** 进行中的 Feed 请求。切换分区或刷新时取消它，省下这次请求。 */
        private var feedJob: Job? = null

        init {
            loadCarousel()
            loadMore()
        }

        /**
         * 切换到指定分区。
         *
         * @param type 目标分区。
         */
        fun switchType(type: PgcType) {
            if (type == currentType && _uiState.value.items.isNotEmpty()) return
            currentType = type
            reload()
        }

        /**
         * 加载轮播图数据。
         *
         * 失败时静默处理（轮播图为辅助展示，不阻塞 Feed）。
         */
        fun loadCarousel() {
            // 请求期间用户可能切换分区或刷新：记下这次请求对应的代次和分区
            val generation = loadGeneration
            val type = currentType

            carouselJob =
                viewModelScope.launch {
                    _uiState.update { it.copy(carouselLoading = true) }

                    runCatching {
                        withTimeout(LOAD_TIMEOUT_MS) { pgcRepository.getCarousel(type) }
                    }.onSuccess { carouselData ->
                        if (generation != loadGeneration) return@onSuccess
                        _uiState.update {
                            it.copy(carouselItems = carouselData.items)
                        }
                    }.onFailureExceptCancellation { error ->
                        if (generation != loadGeneration) return@onFailureExceptCancellation
                        logger.error(error) { "Failed to load PGC carousel: $type" }
                    }

                    if (generation == loadGeneration) {
                        _uiState.update { it.copy(carouselLoading = false) }
                    }
                }
        }

        /**
         * 加载更多当前分区 Feed 数据。
         *
         * 超时或失败时标记 error，不中断已有数据。
         */
        fun loadMore() {
            val current = _uiState.value
            if (current.loading || !current.hasMore) return

            val generation = loadGeneration
            val type = currentType
            val pageCursor = cursor

            feedJob =
                viewModelScope.launch {
                    _uiState.update { it.copy(loading = true, error = false) }

                    runCatching {
                        withTimeout(LOAD_TIMEOUT_MS) {
                            pgcRepository.getFeed(
                                pgcType = type,
                                cursor = pageCursor,
                            )
                        }
                    }.onSuccess { data ->
                        if (generation != loadGeneration) return@onSuccess
                        cursor = data.cursor
                        _uiState.update {
                            it.copy(
                                items = it.items + data.items,
                                hasMore = data.hasNext,
                            )
                        }
                    }.onFailureExceptCancellation { error ->
                        if (generation != loadGeneration) return@onFailureExceptCancellation
                        logger.error(error) { "Failed to load PGC feed: $type" }
                        _uiState.update { it.copy(error = true) }
                    }

                    if (generation == loadGeneration) {
                        _uiState.update { it.copy(loading = false) }
                    }
                }
        }

        /**
         * 刷新当前分区数据（轮播图 + Feed）。
         */
        fun refresh() = reload()

        /** 清空页面并重新加载轮播图和 Feed，上一轮还没回来的请求随之作废。 */
        private fun reload() {
            cursor = 0
            _uiState.value = PgcUiState()
            loadGeneration++
            carouselJob?.cancel()
            feedJob?.cancel()
            loadCarousel()
            loadMore()
        }
    }
