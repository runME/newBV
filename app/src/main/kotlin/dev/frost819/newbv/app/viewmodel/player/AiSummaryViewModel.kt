package dev.frost819.newbv.app.viewmodel.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.frost819.newbv.app.data.VideoInfoRepository
import dev.frost819.newbv.app.viewmodel.common.LatestRequest
import dev.frost819.newbv.biliapi.entity.video.VideoAiSummary
import dev.frost819.newbv.biliapi.repositories.VideoDetailRepository
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.core.util.onFailureExceptCancellation
import dev.frost819.newbv.data.datastore.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeout
import javax.inject.Inject

/** AI 总结请求的超时（毫秒）。 */
private const val AI_SUMMARY_TIMEOUT_MS = 10_000L

/**
 * AI 总结面板的状态。
 *
 * @property loading 正在请求
 * @property error 请求失败（超时、接口报错），面板上给「重试」
 * @property loginRequired 当前没登录：接口必须带登录态，直接提示去登录、不发请求
 * @property loaded 请求成功过；此时 [summary] 为 null 表示这个视频没有 AI 总结
 * @property summary 服务端生成的总结；没有或还没请求到时为 null
 */
data class AiSummaryUiState(
    val loading: Boolean = false,
    val error: Boolean = false,
    val loginRequired: Boolean = false,
    val loaded: Boolean = false,
    val summary: VideoAiSummary? = null,
)

/**
 * 播放器里的 AI 总结：按需向 B 站要当前视频的总结与分段提纲。
 *
 * 只在用户打开「AI 总结」面板时才请求（接口要登录态、还要 WBI 签名，没人在看就别白耗），
 * 同一个视频只请求一次，刷新 / 重试走 [refresh]。换视频由界面调 [reset]。
 * 请求用 [LatestRequest]：连续切换视频时迟到的旧总结不会盖到新视频上（AGENTS.md §6.4.3）。
 *
 * @param videoDetailRepository 详情仓库，AI 总结的接口在它上面
 * @param videoInfoRepository 应用级详情缓存，BV 号从这里取（接口与 web 端一样 aid、bvid 都带）
 */
@HiltViewModel
class AiSummaryViewModel
    @Inject
    constructor(
        private val videoDetailRepository: VideoDetailRepository,
        private val videoInfoRepository: VideoInfoRepository,
    ) : ViewModel() {
        private val logger = Loggers.get("AiSummaryViewModel")
        private val request = LatestRequest()
        private val _uiState = MutableStateFlow(AiSummaryUiState())
        val uiState = _uiState.asStateFlow()

        /** 已经为哪个视频请求过（aid to cid），同视频重复打开面板不再请求。 */
        private var requestedFor: Pair<Long, Long>? = null

        /**
         * 为当前视频加载 AI 总结。
         *
         * 正在加载、或这个视频已经成功加载过时直接返回；失败过的再打开会重新请求。
         *
         * @param aid 稿件 AV 号
         * @param cid 分 P
         * @param upMid UP 主 mid，可选
         */
        fun load(
            aid: Long,
            cid: Long,
            upMid: Long? = null,
        ) {
            if (aid <= 0L || cid <= 0L) return
            if (!Prefs.isLogin) {
                // 没登录接口必回 -101：别把它说成「暂无总结」，也不白请求
                request.cancel()
                requestedFor = null
                _uiState.value = AiSummaryUiState(loginRequired = true)
                return
            }
            val key = aid to cid
            if (request.isActive || requestedFor == key && _uiState.value.loaded) return
            requestedFor = key
            start(aid = aid, cid = cid, upMid = upMid)
        }

        /**
         * 强制重新请求（面板上的刷新 / 重试）。
         *
         * @param aid 稿件 AV 号
         * @param cid 分 P
         * @param upMid UP 主 mid，可选
         */
        fun refresh(
            aid: Long,
            cid: Long,
            upMid: Long? = null,
        ) {
            if (aid <= 0L || cid <= 0L) return
            if (!Prefs.isLogin) {
                request.cancel()
                requestedFor = null
                _uiState.value = AiSummaryUiState(loginRequired = true)
                return
            }
            requestedFor = aid to cid
            start(aid = aid, cid = cid, upMid = upMid)
        }

        /** 换视频：作废在途请求、清空面板。 */
        fun reset() {
            request.cancel()
            requestedFor = null
            _uiState.value = AiSummaryUiState()
        }

        private fun start(
            aid: Long,
            cid: Long,
            upMid: Long?,
        ) {
            // 防重入的 loading 必须在 restart 之前同步落下（LatestRequest 的协程要到下次调度才跑）；
            // 上一次可能是「需要登录」的提示，登录后再试要把它清掉
            _uiState.update { it.copy(loading = true, error = false, loginRequired = false) }
            val bvid =
                videoInfoRepository.videoDetail.value
                    ?.takeIf { it.aid == aid }
                    ?.bvid
            request.restart(viewModelScope) { generation ->
                runCatching {
                    withTimeout(AI_SUMMARY_TIMEOUT_MS) {
                        videoDetailRepository.getAiSummary(aid = aid, cid = cid, bvid = bvid, upMid = upMid)
                    }
                }.onSuccess { summary ->
                    if (!request.isCurrent(generation)) return@onSuccess
                    _uiState.update { it.copy(loading = false, loaded = true, summary = summary) }
                }.onFailureExceptCancellation { error ->
                    if (!request.isCurrent(generation)) return@onFailureExceptCancellation
                    logger.warn(error) { "Failed to load AI summary: aid=$aid" }
                    _uiState.update { it.copy(loading = false, error = true) }
                }
            }
        }
    }
