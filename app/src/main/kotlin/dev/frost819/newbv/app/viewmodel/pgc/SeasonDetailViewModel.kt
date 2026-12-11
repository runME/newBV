package dev.frost819.newbv.app.viewmodel.pgc

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.frost819.newbv.app.data.VideoInfoRepository
import dev.frost819.newbv.app.entity.player.toVideoListItems
import dev.frost819.newbv.app.viewmodel.common.SingleFlightGuard
import dev.frost819.newbv.app.viewmodel.common.launchSingleFlight
import dev.frost819.newbv.biliapi.entity.ApiType
import dev.frost819.newbv.biliapi.entity.video.season.Episode
import dev.frost819.newbv.biliapi.entity.video.season.SeasonDetail
import dev.frost819.newbv.biliapi.repositories.UserRepository
import dev.frost819.newbv.biliapi.repositories.VideoDetailRepository
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.core.util.onFailureExceptCancellation
import dev.frost819.newbv.data.datastore.Prefs
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import javax.inject.Inject

private const val LOAD_TIMEOUT_MS = 15_000L

/**
 * 番剧详情页 UI 状态。
 *
 * @property seasonDetail 番剧详情数据，加载成功后非 null。
 * @property loading 是否正在加载。
 * @property error 是否加载失败。
 * @property errorTip 错误提示文本。
 * @property isFollowing 是否已追番。
 * @property historyLastPlayedCid 最近播放的分集 CID（来自本地共享状态或服务端观看记录）。
 * @property historyLastPlayedTime 最近播放位置（秒）。
 */
data class SeasonDetailUiState(
    val seasonDetail: SeasonDetail? = null,
    val loading: Boolean = false,
    val error: Boolean = false,
    val errorTip: String = "",
    val isFollowing: Boolean = false,
    val historyLastPlayedCid: Long = 0L,
    val historyLastPlayedTime: Int = 0,
)

/**
 * 番剧详情页一次性 UI 事件。
 */
sealed interface SeasonDetailUiEffect {
    /** 显示 Toast 消息。 */
    data class ShowToast(
        val message: String,
    ) : SeasonDetailUiEffect

    /** 跳转到播放器。 */
    data class NavigateToPlayer(
        val aid: Long,
        val cid: Long,
        val title: String,
        val cover: String,
        val epid: Int?,
    ) : SeasonDetailUiEffect
}

/**
 * 番剧详情页 ViewModel。
 *
 * 管理番剧详情数据加载、追番/取消追番操作、播放跳转逻辑。
 *
 * @param videoDetailRepository 视频详情仓库（含 PGC 详情获取）。
 * @param userRepository 用户仓库（含追番操作）。
 * @param videoInfoRepository 视频共享状态仓库（同步播放历史与播放列表）。
 * @param savedStateHandle Navigation 参数（读取 [PgcFeatureRoute.seasonId] 或 [PgcFeatureRoute.epid]）。
 */
@HiltViewModel
class SeasonDetailViewModel
    @Inject
    constructor(
        private val videoDetailRepository: VideoDetailRepository,
        private val userRepository: UserRepository,
        private val videoInfoRepository: VideoInfoRepository,
        savedStateHandle: SavedStateHandle,
    ) : ViewModel() {
        private val logger = Loggers.get("SeasonDetailViewModel")

        /** 写操作的单飞守卫：同一个操作还在进行时忽略新的点击（连按、长按重复触发）。 */
        private val actionGuard = SingleFlightGuard()

        private val seasonId: Int = savedStateHandle.get<Long>("seasonId")?.toInt() ?: 0
        private val epid: Int? = savedStateHandle.get<Long>("epid")?.toInt()?.takeIf { it != 0 }

        private val _uiState = MutableStateFlow(SeasonDetailUiState())
        val uiState: StateFlow<SeasonDetailUiState> = _uiState.asStateFlow()

        private fun prefApiType(): ApiType =
            if (Prefs.apiType == dev.frost819.newbv.data.datastore.ApiType.App) ApiType.App else ApiType.Web

        private val _uiEffect = MutableSharedFlow<SeasonDetailUiEffect>()
        val uiEffect: SharedFlow<SeasonDetailUiEffect> = _uiEffect.asSharedFlow()

        init {
            loadSeasonDetail()
            // 与 UGC 详情页一致：监听播放器写入的共享历史，返回详情页后实时回显"上次看到"
            viewModelScope.launch {
                videoInfoRepository.videoSharedState.collect { shared ->
                    val cid = shared?.lastPlayedCid ?: return@collect
                    val detail = _uiState.value.seasonDetail ?: return@collect
                    // 仅在 CID 属于本季分集时才采纳，避免其它视频的播放记录串入
                    if (cid == 0L || !containsCid(detail, cid)) return@collect
                    _uiState.update {
                        it.copy(
                            historyLastPlayedCid = cid,
                            historyLastPlayedTime = shared.lastPlayedTime,
                        )
                    }
                }
            }
        }

        /**
         * 加载番剧详情数据。
         *
         * 获取番剧信息并读取用户追番状态。
         * 超时或失败时标记 error，不崩溃。
         */
        fun loadSeasonDetail() {
            // 正在加载时不重复请求（连续点重试）
            if (_uiState.value.loading) return
            viewModelScope.launch {
                _uiState.update {
                    it.copy(loading = true, error = false, errorTip = "")
                }

                runCatching {
                    withTimeout(LOAD_TIMEOUT_MS) {
                        val detail =
                            videoDetailRepository.getPgcVideoDetail(
                                epid = epid,
                                seasonId = seasonId.takeIf { it != 0 },
                                preferApiType = prefApiType(),
                            )
                        applyLoadedSeason(detail)
                    }
                }.onFailureExceptCancellation { error ->
                    logger.error(error) { "Failed to load season detail: seasonId=$seasonId, epid=$epid" }
                    _uiState.update {
                        it.copy(
                            error = true,
                            errorTip = error.localizedMessage ?: "加载失败",
                        )
                    }
                }

                _uiState.update { it.copy(loading = false) }
            }
        }

        /**
         * 切换追番状态。
         */
        fun toggleFollow() {
            val currentDetail = _uiState.value.seasonDetail ?: return
            val isFollowing = _uiState.value.isFollowing
            val preferApiType = prefApiType()
            viewModelScope.launchSingleFlight(actionGuard, Action.Follow) {
                runCatching {
                    if (isFollowing) {
                        userRepository.delSeasonFollow(
                            seasonId = currentDetail.seasonId,
                            preferApiType = preferApiType,
                        )
                    } else {
                        userRepository.addSeasonFollow(
                            seasonId = currentDetail.seasonId,
                            preferApiType = preferApiType,
                        )
                    }
                }.onSuccess { toast ->
                    _uiState.update { it.copy(isFollowing = !isFollowing) }
                    if (toast.isNotEmpty()) {
                        _uiEffect.emit(SeasonDetailUiEffect.ShowToast(toast))
                    }
                }.onFailureExceptCancellation { error ->
                    logger.error(error) { "Failed to toggle season follow" }
                    _uiEffect.emit(
                        SeasonDetailUiEffect.ShowToast(
                            "${if (isFollowing) "取消追番" else "追番"}失败: ${error.message ?: "未知错误"}",
                        ),
                    )
                }
            }
        }

        /** 受单飞保护的操作。 */
        private enum class Action {
            Follow,
        }

        /**
         * 点击播放按钮。
         *
         * 续播 [SeasonDetailUiState.historyLastPlayedCid] 对应的分集，没有记录时播放第一集。
         */
        fun onPlay() {
            val detail = _uiState.value.seasonDetail ?: return

            val lastCid = _uiState.value.historyLastPlayedCid
            if (lastCid != 0L) {
                findEpisodeByCid(detail, lastCid)?.let {
                    emitNavigateToPlayer(it)
                    return
                }
            }

            val firstEp = detail.episodes.firstOrNull()
            if (firstEp != null) {
                emitNavigateToPlayer(firstEp)
            }
        }

        /**
         * 点击某个分集播放。
         */
        fun onPlayEpisode(episode: Episode) {
            emitNavigateToPlayer(episode)
        }

        /**
         * 切换到同系列的其他季。
         */
        fun onSwitchSeason(targetSeasonId: Int) {
            viewModelScope.launch {
                _uiState.update {
                    it.copy(loading = true, error = false, errorTip = "")
                }

                runCatching {
                    withTimeout(LOAD_TIMEOUT_MS) {
                        val detail =
                            videoDetailRepository.getPgcVideoDetail(
                                seasonId = targetSeasonId,
                                preferApiType = prefApiType(),
                            )
                        applyLoadedSeason(detail)
                    }
                }.onFailureExceptCancellation { error ->
                    logger.error(error) { "Failed to switch season: $targetSeasonId" }
                    _uiState.update {
                        it.copy(
                            error = true,
                            errorTip = error.localizedMessage ?: "加载失败",
                        )
                    }
                }

                _uiState.update { it.copy(loading = false) }
            }
        }

        /** 在正片和附加分集中查找指定 epid 的分集。 */
        private fun findEpisodeById(
            detail: SeasonDetail,
            epId: Int,
        ): Episode? = detail.allEpisodes.firstOrNull { it.epid == epId }

        /** 在正片和附加分集中查找指定 cid 的分集。 */
        private fun findEpisodeByCid(
            detail: SeasonDetail,
            cid: Long,
        ): Episode? = detail.allEpisodes.firstOrNull { it.cid == cid }

        /** 判断 cid 是否属于本季的某个分集。 */
        private fun containsCid(
            detail: SeasonDetail,
            cid: Long,
        ): Boolean = detail.allEpisodes.any { it.cid == cid }

        /** 服务端观看记录对应的分集 cid；无记录或找不到时为 0。 */
        private fun serverLastPlayedCid(detail: SeasonDetail): Long =
            detail.userStatus.progress?.let { findEpisodeById(detail, it.lastEpId)?.cid } ?: 0L

        /**
         * 写入加载成功的番剧详情，并定下续播位置（[SeasonDetailUiState.historyLastPlayedCid]）。
         *
         * 经由分集 ID 进来时（历史里的番剧条目、视频详情页转来）取用户点的那一集，否则取服务端观看记录——
         * 用户是点着这一集进来的，服务端记录未必与它一致。
         * 共享的播放记录（[VideoInfoRepository.videoSharedState]）属于这一季时再覆盖它：那是本会话内
         * 播放器刚写入的，或者视频详情页跳转前写入的稿件历史。对它的订阅只在记录变化时触发，
         * 而记录可能早于订阅就写好了，所以这里主动读一次当前值。
         */
        private fun applyLoadedSeason(detail: SeasonDetail) {
            val serverCid = serverLastPlayedCid(detail)
            val resumeCid =
                epid?.let { epId -> findEpisodeById(detail, epId)?.cid }
                    ?: serverCid
            _uiState.update {
                it.copy(
                    seasonDetail = detail,
                    isFollowing = detail.userStatus.follow,
                    historyLastPlayedCid = resumeCid,
                    // 续播的仍是服务端记录的那一集时才用得上它的进度，别的集的进度不能套过来
                    historyLastPlayedTime =
                        detail.userStatus.progress
                            ?.takeIf { resumeCid == serverCid }
                            ?.lastTime ?: 0,
                )
            }

            val shared = videoInfoRepository.videoSharedState.value ?: return
            if (shared.lastPlayedCid == 0L || !containsCid(detail, shared.lastPlayedCid)) return
            _uiState.update {
                it.copy(
                    historyLastPlayedCid = shared.lastPlayedCid,
                    historyLastPlayedTime = shared.lastPlayedTime,
                )
            }
        }

        private fun emitNavigateToPlayer(episode: Episode) {
            // 与 UGC 详情页一致：跳转播放器前填充播放列表，使播放器内选集列表可用
            _uiState.value.seasonDetail?.let { detail ->
                videoInfoRepository.updateVideoList(detail.toVideoListItems())
            }

            viewModelScope.launch {
                _uiEffect.emit(
                    SeasonDetailUiEffect.NavigateToPlayer(
                        aid = episode.aid,
                        cid = episode.cid,
                        title = episode.displayTitle,
                        cover = episode.cover,
                        epid = episode.epid,
                    ),
                )
            }
        }
    }
