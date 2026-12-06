package dev.frost819.newbv.app.viewmodel.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.frost819.newbv.app.ui.action.player.SubtitleSettingAction
import dev.frost819.newbv.app.ui.state.player.SubtitleState
import dev.frost819.newbv.biliapi.entity.ApiType
import dev.frost819.newbv.biliapi.entity.video.Subtitle
import dev.frost819.newbv.biliapi.repositories.VideoPlayRepository
import dev.frost819.newbv.bilisubtitle.SubtitleParser
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.core.util.onFailureExceptCancellation
import dev.frost819.newbv.data.datastore.Prefs
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import javax.inject.Inject
import dev.frost819.newbv.data.datastore.ApiType as DataApiType

/** 字幕列表请求、字幕文件下载的超时（毫秒）。 */
private const val LOAD_TIMEOUT_MS = 10_000L

/**
 * 字幕 ViewModel。
 *
 * 管理字幕列表加载、字幕轨道选择、字幕显示配置（字号/透明度/间距）。
 *
 * @param videoPlayRepository 字幕数据仓库
 * @param httpClient 共享 HTTP 客户端（用于下载字幕文件）
 */
@HiltViewModel
class SubtitleViewModel
    @Inject
    constructor(
        private val videoPlayRepository: VideoPlayRepository,
        private val httpClient: HttpClient,
    ) : ViewModel() {
        private val logger = Loggers.get("SubtitleViewModel")

        private val _subtitleState =
            MutableStateFlow(
                SubtitleState(
                    fontSize = Prefs.defaultSubtitleFontSize,
                    opacity = Prefs.defaultSubtitleBackgroundOpacity,
                    bottomPadding = Prefs.defaultSubtitleBottomPadding,
                ),
            )
        val subtitleState = _subtitleState.asStateFlow()

        private val _subtitleList = MutableStateFlow<List<Subtitle>>(emptyList())
        val subtitleList = _subtitleList.asStateFlow()

        private val _subtitleId = MutableStateFlow(-1L)
        val subtitleId = _subtitleId.asStateFlow()

        private val _subtitleData =
            MutableStateFlow<List<dev.frost819.newbv.bilisubtitle.entity.SubtitleItem>>(emptyList())
        val subtitleData = _subtitleData.asStateFlow()

        /** 字幕请求与解析所在的调度器。测试时替换成测试调度器。 */
        internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

        /** 下载字幕文件正文。测试时替换，避免测试依赖真实网络线程。 */
        internal var subtitleDownloader: suspend (url: String) -> String = { url ->
            httpClient.get(url).bodyAsText()
        }

        /** 当前字幕列表所属的视频（aid to cid），用来丢弃上一个视频迟到的列表。 */
        private var subtitleVideoKey: Pair<Long, Long>? = null

        /** 用户最后选择的字幕轨道。下载期间又选了别的轨道（或关了字幕）时，旧轨道的结果作废。 */
        private var requestedSubtitleId: Long = -1L

        /** 进行中的字幕列表请求。 */
        private var subtitleListJob: Job? = null

        /** 进行中的字幕文件下载。 */
        private var subtitleDataJob: Job? = null

        /**
         * 加载字幕列表。
         *
         * @param aid 视频 AV 号
         * @param cid 视频 CID
         */
        fun loadSubtitleList(
            aid: Long,
            cid: Long,
        ) {
            val videoKey = aid to cid
            subtitleVideoKey = videoKey
            subtitleListJob?.cancel()

            subtitleListJob =
                viewModelScope.launch(ioDispatcher) {
                    runCatching {
                        withTimeout(LOAD_TIMEOUT_MS) {
                            val apiType = if (Prefs.apiType == DataApiType.App) ApiType.App else ApiType.Web
                            videoPlayRepository.getSubtitle(aid = aid, cid = cid, preferApiType = apiType)
                        }
                    }.onSuccess { list ->
                        // 快速切集时上一个视频的列表可能后到，不是当前视频的就丢掉
                        if (subtitleVideoKey != videoKey) return@onSuccess
                        _subtitleList.update { list }
                        logger.info { "Update subtitle size: ${list.size}" }
                    }.onFailureExceptCancellation { e ->
                        if (subtitleVideoKey != videoKey) return@onFailureExceptCancellation
                        logger.warn { "Update subtitle failed: $e" }
                    }
                }
        }

        /**
         * 切换视频时清空字幕数据。
         *
         * 调用后应接着 [loadSubtitleList] 加载新视频的字幕。
         */
        fun clearSubtitle() {
            // 上一个视频的请求不要再回来改状态
            subtitleVideoKey = null
            requestedSubtitleId = -1L
            subtitleListJob?.cancel()
            subtitleDataJob?.cancel()
            _subtitleList.update { emptyList() }
            _subtitleId.update { -1L }
            _subtitleData.update { emptyList() }
        }

        /**
         * 选择并加载字幕轨道。
         *
         * @param id 字幕 ID，-1 表示关闭字幕
         */
        fun selectSubtitle(id: Long) {
            requestedSubtitleId = id
            subtitleDataJob?.cancel()
            if (id == -1L) {
                _subtitleId.update { -1L }
                _subtitleData.update { emptyList() }
                return
            }

            subtitleDataJob =
                viewModelScope.launch(ioDispatcher) {
                    val subtitle = _subtitleList.value.find { it.id == id }
                    if (subtitle == null) {
                        logger.warn { "Subtitle $id is not in the list" }
                        return@launch
                    }

                    runCatching {
                        val responseText =
                            withTimeout(LOAD_TIMEOUT_MS) {
                                subtitleDownloader(subtitle.url)
                            }
                        SubtitleParser.fromBccString(responseText)
                    }.onSuccess { data ->
                        if (requestedSubtitleId != id) return@onSuccess
                        _subtitleId.update { id }
                        _subtitleData.update { data }
                    }.onFailureExceptCancellation { e ->
                        logger.warn { "Load subtitle failed: $e" }
                    }
                }
        }

        /** 切换字幕开关。 */
        fun toggleSubtitle() {
            if (_subtitleId.value != -1L) {
                selectSubtitle(-1L)
                return
            }
            _subtitleList.value.firstOrNull { it.id != -1L }?.let { selectSubtitle(it.id) }
        }

        /**
         * 更新字幕显示配置。
         *
         * 同时更新内存状态和 Prefs 持久化。
         */
        fun updateSubtitleState(action: SubtitleSettingAction) {
            val old = _subtitleState.value
            val new =
                when (action) {
                    is SubtitleSettingAction.SetFontSize -> old.copy(fontSize = action.sp)
                    is SubtitleSettingAction.SetOpacity -> old.copy(opacity = action.opacity)
                    is SubtitleSettingAction.SetBottomPadding -> old.copy(bottomPadding = action.dp)
                }
            if (old == new) return
            _subtitleState.update { new }

            when (action) {
                is SubtitleSettingAction.SetFontSize -> Prefs.defaultSubtitleFontSize = action.sp
                is SubtitleSettingAction.SetOpacity -> Prefs.defaultSubtitleBackgroundOpacity = action.opacity
                is SubtitleSettingAction.SetBottomPadding -> Prefs.defaultSubtitleBottomPadding = action.dp
            }
        }
    }
