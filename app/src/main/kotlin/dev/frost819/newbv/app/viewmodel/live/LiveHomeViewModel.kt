package dev.frost819.newbv.app.viewmodel.live

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.frost819.newbv.app.data.AccountRepositoryImpl
import dev.frost819.newbv.app.ui.component.livecard.LiveRoomCardData
import dev.frost819.newbv.app.ui.component.livecard.formatOnlineCount
import dev.frost819.newbv.app.viewmodel.common.LatestRequest
import dev.frost819.newbv.biliapi.http.entity.live.FollowLiveRoom
import dev.frost819.newbv.biliapi.http.entity.live.LiveAreaParent
import dev.frost819.newbv.biliapi.http.entity.live.LiveRoomItem
import dev.frost819.newbv.biliapi.repositories.LiveRepository
import dev.frost819.newbv.core.util.onFailureExceptCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import javax.inject.Inject

/**
 * 直播主页 ViewModel。
 *
 * 管理三个区域的状态：我的关注、推荐分区、推荐信息流。
 *
 * 「我的关注」跟着账号走：退出登录时清空，换号后重新拉取。直播主页的 ViewModel 挂在首页的目的地上，
 * 不随退出登录重建，不盯住账号的话列表里留着的还是上一个账号关注的主播。
 */
@HiltViewModel
class LiveHomeViewModel
    @Inject
    constructor(
        private val liveRepository: LiveRepository,
        private val accountRepository: AccountRepositoryImpl,
    ) : ViewModel() {
        companion object {
            private const val LOAD_TIMEOUT_MS = 10_000L
        }

        private val _uiState = MutableStateFlow(LiveHomeUiState())
        val uiState: StateFlow<LiveHomeUiState> = _uiState.asStateFlow()

        /** 「我的关注」的请求：换号、退出登录时作废上一轮，见 [LatestRequest]。 */
        private val followRequest = LatestRequest()

        init {
            loadFollowLive()
            loadAreaList()
            loadRecommend()
            watchAccountChanges()
        }

        /**
         * 账号变了就同步「我的关注」：退出登录清空，登录或换号后重新拉取。
         *
         * 首个值与当前状态一致，[distinctUntilChanged] 之前先和现有状态比一遍，刚发出的请求才不会被取消重发。
         */
        private fun watchAccountChanges() {
            viewModelScope.launch {
                accountRepository.uiState
                    .map { it.uid to it.isLogin }
                    .distinctUntilChanged()
                    .collect { (uid, isLogin) ->
                        val current = _uiState.value
                        if (isLogin != current.followLoggedIn || (isLogin && uid != current.followUid)) {
                            loadFollowLive()
                        }
                    }
            }
        }

        /**
         * 加载关注主播正在直播的房间列表。
         *
         * 未登录时没有「关注」可言：清空列表、不请求也不报错，否则接口必然失败，界面上挂着
         * 「加载失败」还要用户去点重试。
         */
        fun loadFollowLive() {
            val isLogin = accountRepository.uiState.value.isLogin
            if (!isLogin) {
                // 上一个账号的关注列表还在路上：作废它，不然退出之后又会写回来
                followRequest.cancel()
                _uiState.update {
                    it.copy(
                        followItems = emptyList(),
                        followTotal = 0,
                        followLoading = false,
                        followError = false,
                        followLoggedIn = false,
                        followUid = 0L,
                    )
                }
                return
            }
            _uiState.update {
                it.copy(
                    followItems = emptyList(),
                    followLoading = true,
                    followError = false,
                    followLoggedIn = true,
                    followUid = accountRepository.uiState.value.uid,
                )
            }

            followRequest.restart(viewModelScope) { generation ->
                runCatching {
                    withTimeout(LOAD_TIMEOUT_MS) {
                        val result = liveRepository.getFollowLive()
                        result.rooms.filter { it.liveStatus == 1 }.map { it.toCardData() } to result.total
                    }
                }.onSuccess { (items, total) ->
                    // 请求在途中退出了登录或换了号：结果属于上一个账号，不能再写回来
                    if (!followRequest.isCurrent(generation)) return@onSuccess
                    _uiState.update {
                        it.copy(
                            followItems = items,
                            followTotal = total,
                            followLoading = false,
                            followError = false,
                        )
                    }
                }.onFailureExceptCancellation { error ->
                    if (!followRequest.isCurrent(generation)) return@onFailureExceptCancellation
                    _uiState.update {
                        it.copy(
                            followLoading = false,
                            followError = true,
                        )
                    }
                }
            }
        }

        /**
         * 加载分区列表。
         */
        fun loadAreaList() {
            if (_uiState.value.areaLoading) return

            _uiState.update { it.copy(areaLoading = true, areaError = false) }

            viewModelScope.launch {
                runCatching {
                    withTimeout(LOAD_TIMEOUT_MS) {
                        liveRepository.getLiveAreaList()
                    }
                }.onSuccess { areas ->
                    _uiState.update {
                        it.copy(
                            areaList = areas,
                            areaLoading = false,
                            areaError = false,
                        )
                    }
                }.onFailureExceptCancellation { error ->
                    _uiState.update {
                        it.copy(
                            areaLoading = false,
                            areaError = true,
                        )
                    }
                }
            }
        }

        /**
         * 加载推荐直播间列表。
         */
        fun loadRecommend() {
            _uiState.update {
                it.copy(
                    recommendItems = emptyList(),
                    recommendLoading = true,
                    recommendError = false,
                    recommendHasMore = true,
                )
            }

            viewModelScope.launch {
                runCatching {
                    withTimeout(LOAD_TIMEOUT_MS) {
                        val response = liveRepository.getLiveRecommend()
                        response.list.map { it.toCardData() }
                    }
                }.onSuccess { items ->
                    _uiState.update {
                        it.copy(
                            recommendItems = items,
                            recommendHasMore = items.isNotEmpty(),
                            recommendLoading = false,
                            recommendError = false,
                        )
                    }
                }.onFailureExceptCancellation { error ->
                    _uiState.update {
                        it.copy(
                            recommendLoading = false,
                            recommendError = true,
                        )
                    }
                }
            }
        }

        /**
         * 加载更多推荐直播间（下拉加载）。
         *
         * 推荐接口无分页参数，每次调用返回随机推荐列表。
         * 通过去重避免重复项；若连续 3 次返回全部为已存在项，则停止继续加载。
         */
        fun loadMoreRecommend() {
            if (_uiState.value.recommendLoading || !_uiState.value.recommendHasMore) return

            _uiState.update { it.copy(recommendLoading = true, recommendError = false) }

            viewModelScope.launch {
                runCatching {
                    withTimeout(LOAD_TIMEOUT_MS) {
                        val existingIds =
                            _uiState.value.recommendItems
                                .map { it.roomId }
                                .toSet()
                        val newItems = mutableListOf<LiveRoomCardData>()
                        val seenInBatch = mutableSetOf<Long>()
                        var attempts = 0
                        while (newItems.isEmpty() && attempts < 3) {
                            val response = liveRepository.getLiveRecommend()
                            response.list
                                .map { it.toCardData() }
                                .filter { it.roomId !in existingIds }
                                .filter { seenInBatch.add(it.roomId) }
                                .let { newItems.addAll(it) }
                            attempts++
                        }
                        newItems
                    }
                }.onSuccess { newItems ->
                    _uiState.update {
                        it.copy(
                            recommendItems = it.recommendItems + newItems,
                            recommendHasMore = newItems.isNotEmpty(),
                            recommendLoading = false,
                            recommendError = false,
                        )
                    }
                }.onFailureExceptCancellation { error ->
                    _uiState.update {
                        it.copy(
                            recommendLoading = false,
                            recommendError = true,
                        )
                    }
                }
            }
        }
    }

private fun FollowLiveRoom.toCardData(): LiveRoomCardData {
    val coverUrl = coverFromUser.ifBlank { keyframe }
    return LiveRoomCardData(
        roomId = roomId,
        title = title,
        uname = uname.ifBlank { nickname },
        uid = uid,
        cover = coverUrl,
        face = face,
        areaV2Name = areaV2Name,
        areaV2ParentName = areaV2ParentName,
        onlineString = formatOnlineCount(online),
        watchedString = "",
    )
}

private fun LiveRoomItem.toCardData(): LiveRoomCardData {
    val coverUrl = cover.ifBlank { keyframe.ifBlank { userCover } }
    return LiveRoomCardData(
        roomId = roomId.toLong(),
        title = title,
        uname = uname,
        uid = uid,
        cover = coverUrl,
        face = face,
        areaV2Name = areaV2Name,
        areaV2ParentName = areaV2ParentName,
        onlineString = formatOnlineCount(online),
        watchedString = watchedShow?.textSmall ?: "",
    )
}

data class LiveHomeUiState(
    val followItems: List<LiveRoomCardData> = emptyList(),
    val followLoading: Boolean = false,
    val followError: Boolean = false,
    /** 正在直播的关注人数（服务端返回，0 表示未知）。 */
    val followTotal: Int = 0,
    /** 「我的关注」最近一次是按哪个登录状态拉的：账号变了才需要重拉，见 [LiveHomeViewModel.watchAccountChanges]。 */
    val followLoggedIn: Boolean = false,
    /** 「我的关注」最近一次是按哪个账号拉的。 */
    val followUid: Long = 0L,
    val areaList: List<LiveAreaParent> = emptyList(),
    val areaLoading: Boolean = false,
    val areaError: Boolean = false,
    val recommendItems: List<LiveRoomCardData> = emptyList(),
    val recommendLoading: Boolean = false,
    val recommendError: Boolean = false,
    val recommendHasMore: Boolean = true,
)
