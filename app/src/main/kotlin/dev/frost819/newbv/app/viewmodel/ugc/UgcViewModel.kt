package dev.frost819.newbv.app.viewmodel.ugc

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.frost819.newbv.biliapi.entity.ugc.UgcItem
import dev.frost819.newbv.biliapi.entity.ugc.UgcTypeV2
import dev.frost819.newbv.biliapi.entity.ugc.region.UgcFeedPage
import dev.frost819.newbv.biliapi.repositories.UgcRepository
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
 * UGC 分区 UI 状态。
 *
 * @property items 当前分区的视频列表。
 * @property loading 是否正在加载。
 * @property hasMore 是否还有更多数据。
 * @property error 是否加载失败。
 */
data class UgcUiState(
    val items: List<UgcItem> = emptyList(),
    val loading: Boolean = false,
    val hasMore: Boolean = true,
    val error: Boolean = false,
)

/**
 * UGC 分区 ViewModel。
 *
 * 管理分区顶部导航切换和数据加载。每个分区独立维护分页状态，
 * 切换 Tab 时保留已加载数据（不重新请求）。
 *
 * @property ugcRepository UGC 分区数据仓库。
 */
@HiltViewModel
class UgcViewModel
    @Inject
    constructor(
        private val ugcRepository: UgcRepository,
    ) : ViewModel() {
        private val logger = Loggers.get("UgcViewModel")

        private val _uiState = MutableStateFlow(UgcUiState())
        val uiState: StateFlow<UgcUiState> = _uiState.asStateFlow()

        /** 当前选中的分区。 */
        private var currentType: UgcTypeV2 = UgcTypeV2.Douga

        /** 当前分区的下一页游标。 */
        private var nextPage: UgcFeedPage = UgcFeedPage()

        /**
         * 加载代次，切换分区或刷新时加一。
         *
         * 上一轮的请求可能还在路上。每个请求记住自己属于哪一代，响应到达时代次已经变了就整包丢弃：
         * 否则旧分区的视频会追加进新分区的列表，游标也会被旧分区的覆盖。
         */
        private var loadGeneration = 0

        /** 进行中的加载请求。切换分区或刷新时取消它，省下这次请求。 */
        private var loadJob: Job? = null

        init {
            loadMore()
        }

        /**
         * 切换到指定分区。
         *
         * 如果该分区已有数据则不重新加载，否则触发首次加载。
         *
         * @param type 目标分区。
         */
        fun switchType(type: UgcTypeV2) {
            if (type == currentType && _uiState.value.items.isNotEmpty()) return
            currentType = type
            reload()
        }

        /**
         * 加载更多当前分区视频。
         *
         * 超时或失败时标记 error，不中断已有数据。
         */
        fun loadMore() {
            val current = _uiState.value
            if (current.loading || !current.hasMore) return

            // 请求期间用户可能切换分区或刷新：记下这次请求对应的代次、分区和页游标
            val generation = loadGeneration
            val type = currentType
            val page = nextPage

            loadJob =
                viewModelScope.launch {
                    _uiState.update { it.copy(loading = true, error = false) }

                    runCatching {
                        withTimeout(LOAD_TIMEOUT_MS) {
                            ugcRepository.getRegionFeedRcmd(
                                ugcType = type,
                                page = page,
                            )
                        }
                    }.onSuccess { data ->
                        if (generation != loadGeneration) return@onSuccess
                        nextPage = data.nextPage
                        _uiState.update {
                            it.copy(
                                items = it.items + data.items,
                                hasMore = data.hasNext,
                            )
                        }
                    }.onFailureExceptCancellation { error ->
                        if (generation != loadGeneration) return@onFailureExceptCancellation
                        logger.error(error) { "Failed to load UGC region: $type" }
                        _uiState.update { it.copy(error = true) }
                    }

                    // 旧代次的请求不能把新一轮的 loading 清掉，否则列表页脚会提前停止转圈
                    if (generation == loadGeneration) {
                        _uiState.update { it.copy(loading = false) }
                    }
                }
        }

        /**
         * 刷新当前分区数据。
         */
        fun refresh() = reload()

        /** 清空列表并从第一页重新加载，上一轮还没回来的请求随之作废。 */
        private fun reload() {
            nextPage = UgcFeedPage()
            _uiState.value = UgcUiState()
            loadGeneration++
            loadJob?.cancel()
            loadMore()
        }
    }
