package dev.frost819.newbv.app.viewmodel.personal

import androidx.compose.runtime.mutableStateListOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.frost819.newbv.app.data.AccountRepositoryImpl
import dev.frost819.newbv.app.util.stableKey
import dev.frost819.newbv.app.util.withDefaultFolderSecond
import dev.frost819.newbv.app.viewmodel.common.LatestRequest
import dev.frost819.newbv.biliapi.entity.FavoriteFolderMetadata
import dev.frost819.newbv.biliapi.entity.FavoriteItem
import dev.frost819.newbv.biliapi.entity.season.FollowingSeason
import dev.frost819.newbv.biliapi.entity.season.FollowingSeasonStatus
import dev.frost819.newbv.biliapi.entity.season.FollowingSeasonType
import dev.frost819.newbv.biliapi.entity.user.HistoryItem
import dev.frost819.newbv.biliapi.entity.user.ToViewItem
import dev.frost819.newbv.biliapi.repositories.FavoriteRepository
import dev.frost819.newbv.biliapi.repositories.HistoryRepository
import dev.frost819.newbv.biliapi.repositories.SeasonRepository
import dev.frost819.newbv.biliapi.repositories.ToViewRepository
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.core.util.onFailureExceptCancellation
import dev.frost819.newbv.data.datastore.Prefs
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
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

/** PersonalViewModel 的 UI 效果（一次性事件）。 */
sealed interface PersonalUiEffect {
    data class ShowToast(
        val message: String,
    ) : PersonalUiEffect
}

/**
 * 个人页 UI 状态。
 *
 * 管理稍后再看、历史、收藏、追番四个 Tab 的数据。
 *
 * @property toViewLoading 稍后再看加载中。
 * @property toViewError 稍后再看加载失败。
 * @property historyItems 历史列表。
 * @property historyLoading 历史加载中。
 * @property historyError 历史加载失败。
 * @property historyHasMore 历史是否还有更多。
 * @property favoriteFolders 收藏夹列表。
 * @property favoriteItems 当前收藏夹视频列表。
 * @property favoriteLoading 收藏加载中。
 * @property favoriteError 收藏加载失败。
 * @property favoriteHasMore 收藏夹是否还有更多。
 * @property currentFolderId 当前选中的收藏夹 ID。
 * @property followingSeasons 追番列表。
 * @property followingLoading 追番加载中。
 * @property followingError 追番加载失败。
 * @property followingHasMore 追番是否还有更多。
 * @property followingType 追番类型筛选。
 * @property followingStatus 追番状态筛选。
 * @property isLogin 是否已登录。
 */
data class PersonalUiState(
    val toViewLoading: Boolean = false,
    val toViewError: Boolean = false,
    val historyItems: List<HistoryItem> = emptyList(),
    val historyLoading: Boolean = false,
    val historyError: Boolean = false,
    val historyHasMore: Boolean = true,
    val favoriteFolders: List<FavoriteFolderMetadata> = emptyList(),
    val favoriteItems: List<FavoriteItem> = emptyList(),
    val favoriteLoading: Boolean = false,
    val favoriteError: Boolean = false,
    val favoriteHasMore: Boolean = true,
    val currentFolderId: Long = -1L,
    val followingSeasons: List<FollowingSeason> = emptyList(),
    val followingLoading: Boolean = false,
    val followingError: Boolean = false,
    val followingHasMore: Boolean = true,
    val followingType: FollowingSeasonType = FollowingSeasonType.Bangumi,
    val followingStatus: FollowingSeasonStatus = FollowingSeasonStatus.All,
    val isLogin: Boolean = false,
)

/**
 * 个人页 ViewModel。
 *
 * 管理稍后再看、历史、收藏、追番四个 Tab 的数据加载、分页、刷新。
 * 使用 [StateFlow] 暴露状态，UI 通过 [uiState] 观察。
 *
 * @property toViewRepository 稍后再看仓库。
 * @property historyRepository 历史仓库。
 * @property favoriteRepository 收藏仓库。
 * @property seasonRepository 追番仓库。
 * @property accountRepository 账户仓库（退出登录、换号时清掉上一个账号的数据）。
 */
@HiltViewModel
class PersonalViewModel
    @Inject
    constructor(
        private val toViewRepository: ToViewRepository,
        private val historyRepository: HistoryRepository,
        private val favoriteRepository: FavoriteRepository,
        private val seasonRepository: SeasonRepository,
        private val accountRepository: AccountRepositoryImpl,
    ) : ViewModel() {
        private val logger = Loggers.get("PersonalViewModel")

        private val _effect = MutableSharedFlow<PersonalUiEffect>()
        val effect = _effect.asSharedFlow()

        private fun prefApiType(): BiliApiType =
            when (Prefs.apiType) {
                DataApiType.Web -> BiliApiType.Web
                DataApiType.App -> BiliApiType.App
            }

        private val _uiState = MutableStateFlow(PersonalUiState())
        val uiState: StateFlow<PersonalUiState> = _uiState.asStateFlow()

        val toViewItems = mutableStateListOf<ToViewItem>()

        private var historyCursor: Long = 0L
        private var favoritePageNumber: Int = 1
        private var followingPageNumber: Int = 1
        private var followingTotal: Int = 0

        /** 当前账号：与账号仓库的状态比对，识别退出登录和换号。 */
        private var currentUid: Long = 0L

        /**
         * 各数据源的「最新一轮」：刷新、换号、退出登录时作废进行中的加载（见 [LatestRequest]）。
         *
         * 必须声明在 init 之前：init 里就会触发加载，这些字段在那之前得先初始化好。
         * 收藏夹两级请求与历史同步只取消不够——请求在不可取消的调用段里仍然可能返回，
         * 没有代次校验，上一个夹子的视频、上一个账号的收藏夹、刷新前的历史第一页都会混进当前状态。
         */
        private val toViewRequest = LatestRequest()
        private val historyRequest = LatestRequest()
        private val followingRequest = LatestRequest()
        private val favoriteFolderRequest = LatestRequest()
        private val favoriteItemRequest = LatestRequest()
        private val historySyncRequest = LatestRequest()

        init {
            _uiState.update { it.copy(isLogin = Prefs.isLogin) }
            if (Prefs.isLogin) {
                currentUid = Prefs.uid
                loadToView()
                loadHistory()
                loadFavoriteFolders()
                loadFollowingSeasons()
            }
            viewModelScope.launch {
                var previous: Pair<Long, Boolean>? = null
                accountRepository.uiState
                    .map { it.uid to it.isLogin }
                    .distinctUntilChanged()
                    .collect { (uid, isLogin) ->
                        val before = previous
                        previous = uid to isLogin
                        if (before == null) {
                            // 首个值只是起点：init 已经按它加载过了，不是换号
                            currentUid = if (isLogin) uid else 0L
                            return@collect
                        }
                        when {
                            // 退出登录：上一个账号的稍后再看、历史、收藏不能留在共用一台电视的界面上
                            !isLogin && before.second -> onLoggedOut()
                            // 登录或换号：清掉原有的列表，按新账号重新加载
                            isLogin && uid != before.first -> onAccountSwitched(uid)
                        }
                    }
            }
        }

        // region ToView

        /**
         * 加载稍后再看列表。
         *
         * 稍后再看接口不支持分页，一次性加载全部。
         */
        fun loadToView() {
            loadToView(force = false)
        }

        private fun loadToView(force: Boolean) {
            if (!force && _uiState.value.toViewLoading) return
            toViewRequest.restart(viewModelScope) { generation ->
                _uiState.update { it.copy(toViewLoading = true, toViewError = false) }

                val result =
                    runCatching {
                        withTimeout(LOAD_TIMEOUT_MS) {
                            toViewRepository.getToView(
                                cursor = 0,
                                preferApiType = prefApiType(),
                            )
                        }
                    }.onFailureExceptCancellation { error ->
                        logger.error(error) { "Failed to load toview" }
                        if (toViewRequest.isCurrent(generation)) {
                            _uiState.update { it.copy(toViewError = true) }
                        }
                    }

                // 刷新、换号、退出登录会开始新一轮：上一个账号的稍后再看不能再落回来
                if (!toViewRequest.isCurrent(generation)) return@restart
                result.getOrNull()?.let { data ->
                    toViewItems.clear()
                    toViewItems.addAll(data.data)
                }
                _uiState.update { it.copy(toViewLoading = false) }
            }
        }

        /**
         * 删除稍后再看项（原地移除，保持焦点不丢失）。
         *
         * @param aid 视频 AV 号。
         */
        fun delToView(
            aid: Long,
            viewed: Boolean = false,
        ) {
            viewModelScope.launch {
                runCatching {
                    toViewRepository.delToView(
                        aid = aid,
                        viewed = viewed,
                        preferApiType = prefApiType(),
                    )
                    toViewItems.removeAll { it.oid == aid }
                    _effect.emit(PersonalUiEffect.ShowToast("已移除稍后再看"))
                }.onFailureExceptCancellation { error ->
                    logger.error(error) { "Failed to delete toview $aid" }
                    _effect.emit(PersonalUiEffect.ShowToast("移除失败: ${error.message ?: "未知错误"}"))
                }
            }
        }

        /**
         * 刷新稍后再看列表。
         */
        fun refreshToView() {
            toViewItems.clear()
            _uiState.update { it.copy(toViewError = false) }
            loadToView(force = true)
        }

        // endregion

        // region History

        /**
         * 加载更多历史记录。
         *
         * 使用 cursor 分页，首次加载 cursor=0。
         * 超过 [LOAD_TIMEOUT_MS] 未返回时标记为加载失败。
         */
        fun loadHistory() {
            loadHistory(force = false)
        }

        private fun loadHistory(force: Boolean) {
            if (!force && (_uiState.value.historyLoading || !_uiState.value.historyHasMore)) return
            historyRequest.restart(viewModelScope) { generation ->
                _uiState.update { it.copy(historyLoading = true, historyError = false) }

                val result =
                    runCatching {
                        withTimeout(LOAD_TIMEOUT_MS) {
                            historyRepository.getHistories(
                                cursor = historyCursor,
                                preferApiType = prefApiType(),
                            )
                        }
                    }.onFailureExceptCancellation { error ->
                        logger.error(error) { "Failed to load history" }
                        if (historyRequest.isCurrent(generation)) {
                            _uiState.update { it.copy(historyError = true) }
                        }
                    }

                // 刷新、换号、退出登录会开始新一轮：旧一轮的游标与记录都不能再落地
                if (!historyRequest.isCurrent(generation)) return@restart
                result.getOrNull()?.let { data ->
                    historyCursor = data.cursor
                    _uiState.update {
                        it.copy(
                            historyItems = it.historyItems + data.data,
                            historyHasMore = data.cursor != 0L,
                        )
                    }
                }
                _uiState.update { it.copy(historyLoading = false) }
            }
        }

        /**
         * 刷新历史记录。
         *
         * 清空后从第一页重新加载，列表恢复服务端顺序。
         */
        fun refreshHistory() {
            // 进行中的翻页属于旧的一轮：不取消的话，它会带着旧游标回来，把刚重置的游标改回去
            historySyncRequest.cancel()
            historyCursor = 0L
            _uiState.update {
                it.copy(historyItems = emptyList(), historyHasMore = true, historyError = false)
            }
            loadHistory(force = true)
        }

        /**
         * 增量同步历史记录。
         *
         * 拉取第一页并与已加载列表原地合并（见 [mergeHistory]），不清空列表，
         * 焦点与滚动位置不受影响。用于看完视频返回历史页时自动补上新记录：
         * 页面内 ViewModel 不会重建，init 里的加载不会重跑。
         *
         * 同步进行中或历史正在翻页时忽略本次调用；失败静默处理，不打扰当前浏览。
         */
        fun syncHistory() {
            if (historySyncRequest.isActive || _uiState.value.historyLoading) return
            historySyncRequest.restart(viewModelScope) { generation ->
                val firstPage =
                    runCatching {
                        withTimeout(LOAD_TIMEOUT_MS) {
                            historyRepository.getHistories(
                                cursor = 0L,
                                preferApiType = prefApiType(),
                            )
                        }
                    }.onFailureExceptCancellation { error ->
                        logger.warn(error) { "Failed to sync history" }
                    }.getOrNull() ?: return@restart

                // 刷新、换号、退出登录会作废这次同步：旧的第一页不能合并进刚清空或换了账号的列表
                if (!historySyncRequest.isCurrent(generation)) return@restart

                val current = _uiState.value
                val merged = mergeHistory(current.historyItems, firstPage.data)
                if (merged == current.historyItems) return@restart

                // 列表原本为空（首次加载失败或当时还没有记录）：以第一页为准建立分页游标
                val startsFromFirstPage = current.historyItems.isEmpty()
                if (startsFromFirstPage) {
                    historyCursor = firstPage.cursor
                }
                _uiState.update {
                    it.copy(
                        historyItems = merged,
                        historyHasMore =
                            if (startsFromFirstPage) {
                                firstPage.cursor != 0L
                            } else {
                                it.historyHasMore
                            },
                    )
                }
            }
        }

        // endregion

        // region Favorite

        /**
         * 加载收藏夹列表。
         *
         * 加载完成后自动加载第一个收藏夹的视频列表。
         * 加载过程中重复调用会被忽略；需要重新加载请用 [refreshFavorite]。
         */
        fun loadFavoriteFolders() {
            if (favoriteFolderRequest.isActive) return
            favoriteFolderRequest.restart(viewModelScope) { generation ->
                _uiState.update { it.copy(favoriteLoading = true, favoriteError = false) }

                val folders =
                    runCatching {
                        withTimeout(LOAD_TIMEOUT_MS) {
                            val mid = Prefs.uid
                            favoriteRepository.getAllFavoriteFolderMetadataList(
                                mid = mid,
                                preferApiType = prefApiType(),
                            )
                        }
                    }.onFailureExceptCancellation { error ->
                        logger.error(error) { "Failed to load favorite folders" }
                        if (favoriteFolderRequest.isCurrent(generation)) {
                            _uiState.update { it.copy(favoriteError = true) }
                        }
                    }.getOrNull()

                // 刷新、换号、退出登录会开始新一轮：上一个账号的收藏夹不能再落回来
                if (!favoriteFolderRequest.isCurrent(generation)) return@restart
                // 默认收藏夹挪到第二位，用户自己建的第一个收藏夹排第一并默认打开
                val ordered = folders?.withDefaultFolderSecond()
                if (ordered != null) {
                    _uiState.update {
                        it.copy(
                            favoriteFolders = ordered,
                            currentFolderId = ordered.firstOrNull()?.id ?: it.currentFolderId,
                        )
                    }
                }
                _uiState.update { it.copy(favoriteLoading = false) }

                // 必须先清掉 loading 标志再加载列表：生产环境 viewModelScope 基于 Main.immediate，
                // 收藏夹请求返回后协程经主线程消息队列恢复，这一步里 launch 出的嵌套协程会内联
                // 执行到第一个挂起点，标志未清时列表加载会被防重入判断直接拦掉，收藏页一直停在空白
                ordered?.firstOrNull()?.let { loadFavoriteItems(it.id, forceRefresh = true) }
            }
        }

        /**
         * 加载收藏夹视频列表。
         *
         * 同一收藏夹正在加载时忽略重复触发；切换到其他收藏夹则取消进行中的请求，
         * 并按代次核对（见 [favoriteItemRequest]），旧收藏夹的响应不会混进新收藏夹的内容。
         *
         * @param folderId 收藏夹 ID。
         * @param forceRefresh 是否强制刷新（切换收藏夹时为 true）。
         */
        fun loadFavoriteItems(
            folderId: Long,
            forceRefresh: Boolean = false,
        ) {
            if (favoriteItemRequest.isActive && folderId == _uiState.value.currentFolderId && !forceRefresh) return
            favoriteItemRequest.restart(viewModelScope) { generation ->
                val current = _uiState.value

                // 这是新收藏夹的首屏：清掉上一个夹子的内容，页码从头数
                val startsFromFirstPage = forceRefresh || folderId != current.currentFolderId
                if (startsFromFirstPage) {
                    favoritePageNumber = 1
                    _uiState.update {
                        it.copy(
                            favoriteItems = emptyList(),
                            favoriteHasMore = true,
                            favoriteError = false,
                            currentFolderId = folderId,
                        )
                    }
                }

                // 不是首屏且已经到底：没有下一页可加载（首屏不受上一个夹子的 hasMore 影响）
                if (!startsFromFirstPage && !current.favoriteHasMore) return@restart

                _uiState.update { it.copy(favoriteLoading = true, favoriteError = false) }

                // 页码在发请求时记下：切到别的收藏夹时它会被重置，回来时不能再按新夹子的页码递增
                val pageNumber = favoritePageNumber
                val result =
                    runCatching {
                        withTimeout(LOAD_TIMEOUT_MS) {
                            favoriteRepository.getFavoriteFolderData(
                                mediaId = folderId,
                                pageNumber = pageNumber,
                                preferApiType = prefApiType(),
                            )
                        }
                    }.onFailureExceptCancellation { error ->
                        logger.error(error) { "Failed to load favorite items for folder $folderId" }
                        if (favoriteItemRequest.isCurrent(generation)) {
                            _uiState.update { it.copy(favoriteError = true) }
                        }
                    }

                // 切换收藏夹、刷新、换号、退出登录会开始新一轮：上一个夹子的视频不能混进当前夹子
                if (!favoriteItemRequest.isCurrent(generation)) return@restart
                result.getOrNull()?.let { data ->
                    favoritePageNumber = pageNumber + 1
                    val videoItems =
                        data.medias.filter {
                            it.type ==
                                dev.frost819.newbv.biliapi.entity.FavoriteItemType.Video
                        }
                    _uiState.update {
                        it.copy(
                            favoriteItems = it.favoriteItems + videoItems,
                            favoriteHasMore = data.hasMore,
                        )
                    }
                }
                _uiState.update { it.copy(favoriteLoading = false) }
            }
        }

        /**
         * 刷新收藏：清空数据并重新加载收藏夹列表。
         *
         * 进行中的加载会被取消并作废，避免其响应写回已清空的状态。
         */
        fun refreshFavorite() {
            favoriteItemRequest.cancel()
            favoriteFolderRequest.cancel()
            _uiState.update {
                it.copy(
                    favoriteFolders = emptyList(),
                    favoriteItems = emptyList(),
                    favoriteHasMore = true,
                    favoriteError = false,
                    currentFolderId = -1L,
                    favoriteLoading = false,
                )
            }
            loadFavoriteFolders()
        }

        // endregion

        // region FollowingSeason

        /**
         * 加载更多追番列表。
         *
         * 使用页码分页，每页 30 条。
         */
        fun loadFollowingSeasons() {
            loadFollowingSeasons(force = false)
        }

        private fun loadFollowingSeasons(force: Boolean) {
            if (!force && (_uiState.value.followingLoading || !_uiState.value.followingHasMore)) return
            followingRequest.restart(viewModelScope) { generation ->
                _uiState.update { it.copy(followingLoading = true, followingError = false) }

                // 筛选条件与页码在发请求时记下：回来时用户可能已经换了筛选
                val type = _uiState.value.followingType
                val status = _uiState.value.followingStatus
                val pageNumber = followingPageNumber
                val result =
                    runCatching {
                        withTimeout(LOAD_TIMEOUT_MS) {
                            seasonRepository.getFollowingSeasons(
                                type = type,
                                status = status,
                                pageNumber = pageNumber,
                                preferApiType = prefApiType(),
                            )
                        }
                    }.onFailureExceptCancellation { error ->
                        logger.error(error) { "Failed to load following seasons" }
                        if (followingRequest.isCurrent(generation)) {
                            _uiState.update { it.copy(followingError = true) }
                        }
                    }

                // 切筛选、刷新、换号、退出登录会开始新一轮：旧筛选的结果不能落到新筛选的列表上
                if (!followingRequest.isCurrent(generation)) return@restart
                result.getOrNull()?.let { data ->
                    followingPageNumber = pageNumber + 1
                    followingTotal = data.total
                    _uiState.update {
                        it.copy(
                            followingSeasons = it.followingSeasons + data.list,
                            followingHasMore = it.followingSeasons.size + data.list.size < data.total,
                        )
                    }
                }
                _uiState.update { it.copy(followingLoading = false) }
            }
        }

        /**
         * 设置追番筛选条件并重新加载。
         *
         * @param type 类型（Bangumi/Cinema）。
         * @param status 状态（All/Want/Watching/Watched）。
         */
        fun setFollowingFilter(
            type: FollowingSeasonType,
            status: FollowingSeasonStatus,
        ) {
            followingPageNumber = 1
            followingTotal = 0
            _uiState.update {
                it.copy(
                    followingType = type,
                    followingStatus = status,
                    followingSeasons = emptyList(),
                    followingHasMore = true,
                    followingError = false,
                )
            }
            // 上一个筛选的请求还在路上：作废它，不然它的结果会落进新筛选的列表
            loadFollowingSeasons(force = true)
        }

        /**
         * 刷新追番列表。
         */
        fun refreshFollowingSeasons() {
            followingPageNumber = 1
            followingTotal = 0
            _uiState.update {
                it.copy(
                    followingSeasons = emptyList(),
                    followingHasMore = true,
                    followingError = false,
                )
            }
            loadFollowingSeasons(force = true)
        }

        /** 退出登录：清掉当前账号的全部数据，并作废还在路上的请求。 */
        private fun onLoggedOut() {
            currentUid = 0L
            cancelAccountRequests()
            toViewItems.clear()
            _uiState.update {
                it.copy(
                    isLogin = false,
                    toViewLoading = false,
                    toViewError = false,
                    historyItems = emptyList(),
                    historyLoading = false,
                    historyError = false,
                    favoriteFolders = emptyList(),
                    favoriteItems = emptyList(),
                    favoriteLoading = false,
                    favoriteError = false,
                    currentFolderId = -1L,
                    followingSeasons = emptyList(),
                    followingLoading = false,
                    followingError = false,
                )
            }
        }

        /**
         * 换号：清掉上一个账号的列表，按新账号重新加载。
         *
         * @param uid 新账号的 UID
         */
        private fun onAccountSwitched(uid: Long) {
            currentUid = uid
            cancelAccountRequests()
            toViewItems.clear()
            _uiState.update {
                it.copy(
                    isLogin = true,
                    historyItems = emptyList(),
                    followingSeasons = emptyList(),
                )
            }
            loadToView(force = true)
            loadHistory(force = true)
            refreshFavorite()
            loadFollowingSeasons(force = true)
        }

        /** 作废进行中的请求并重置分页位置：之后落地的只能是新一轮的结果。 */
        private fun cancelAccountRequests() {
            toViewRequest.cancel()
            historyRequest.cancel()
            followingRequest.cancel()
            historySyncRequest.cancel()
            favoriteFolderRequest.cancel()
            favoriteItemRequest.cancel()
            historyCursor = 0L
            favoritePageNumber = 1
            followingPageNumber = 1
            followingTotal = 0
        }

        // endregion

        /**
         * 刷新指定 Tab 的数据。
         *
         * @param tab 目标 Tab。
         */
        fun refresh(tab: dev.frost819.newbv.data.datastore.PersonalTopNavItem) {
            when (tab) {
                dev.frost819.newbv.data.datastore.PersonalTopNavItem.ToView -> refreshToView()
                dev.frost819.newbv.data.datastore.PersonalTopNavItem.History -> refreshHistory()
                dev.frost819.newbv.data.datastore.PersonalTopNavItem.Favorite -> refreshFavorite()
                dev.frost819.newbv.data.datastore.PersonalTopNavItem.FollowingSeason -> refreshFollowingSeasons()
            }
        }
    }

/**
 * 合并历史第一页与已加载列表。
 *
 * 已有记录保持原位置（焦点所在卡片不动），字段取第一页的最新值（如观看进度）；
 * 第一页里尚未加载过的记录按服务端顺序插到最前面。
 *
 * @param current 已加载的历史列表
 * @param firstPage 服务端返回的第一页
 * @return 合并后的列表；没有变化时返回 [current] 本身
 */
internal fun mergeHistory(
    current: List<HistoryItem>,
    firstPage: List<HistoryItem>,
): List<HistoryItem> {
    val currentKeys = current.mapTo(HashSet()) { it.stableKey }
    val freshByKey = firstPage.associateBy { it.stableKey }
    val merged =
        firstPage.filter { it.stableKey !in currentKeys } +
            current.map { freshByKey[it.stableKey] ?: it }
    return if (merged == current) current else merged
}
