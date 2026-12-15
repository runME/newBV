package dev.frost819.newbv.app.data

import dev.frost819.newbv.app.entity.player.VideoListItem
import dev.frost819.newbv.app.entity.player.toVideoListItems
import dev.frost819.newbv.biliapi.entity.ApiType
import dev.frost819.newbv.biliapi.entity.video.RelatedVideo
import dev.frost819.newbv.biliapi.entity.video.VideoDetail
import dev.frost819.newbv.biliapi.entity.video.VideoPage
import dev.frost819.newbv.biliapi.entity.video.season.SkipRanges
import dev.frost819.newbv.biliapi.repositories.VideoDetailRepository
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.core.util.onFailureExceptCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** 给播放列表补分 P 时的最大并发请求数：并发太高容易触发 B 站风控。 */
private const val UGC_PAGES_CONCURRENCY = 3

/** 取整季分集的超时：它只决定选集列表能不能补上，不值得让协程一直挂着等。 */
private const val PGC_EPISODES_TIMEOUT_MS = 10_000L

/** 取片头 / 片尾范围的超时：它只决定要不要自动跳过，更不值得等。 */
private const val PGC_SKIP_RANGES_TIMEOUT_MS = 5_000L

/**
 * 视频共享状态（播放器与详情页同步）。
 *
 * 合并了交互状态（点赞/投币/收藏）与历史播放进度（cid/时间），
 * 避免多个独立 StateFlow 造成的分散读写。
 *
 * @property aid 视频 AV 号，用于校验状态归属。
 * @property liked 是否已点赞。
 * @property coined 是否已投币。
 * @property favorited 是否已收藏。
 * @property lastPlayedCid 最近播放的 CID。
 * @property lastPlayedTime 最近播放位置（秒），-1 表示已看完。
 */
data class VideoSharedState(
    val aid: Long,
    val liked: Boolean = false,
    val coined: Boolean = false,
    val favorited: Boolean = false,
    val lastPlayedCid: Long = 0L,
    val lastPlayedTime: Int = 0,
)

/**
 * 应用级视频信息共享仓库。
 *
 * 在详情页加载视频详情后，播放器页面通过本仓库获取已缓存的视频列表和详情，
 * 避免重复请求。若播放器直接打开（如从外部入口），则由 [PlayerViewModel] 自行加载。
 *
 * 生命周期：Hilt `@Singleton`，随应用进程存活。
 */
@Singleton
class VideoInfoRepository
    @Inject
    constructor(
        private val videoDetailRepository: VideoDetailRepository,
    ) {
        private val logger = Loggers.get("VideoInfoRepository")

        private val _videoList = MutableStateFlow<List<VideoListItem>>(emptyList())
        val videoList = _videoList.asStateFlow()

        private val _videoDetail = MutableStateFlow<VideoDetail?>(null)
        val videoDetail = _videoDetail.asStateFlow()

        private val _relatedVideos = MutableStateFlow<List<RelatedVideo>>(emptyList())
        val relatedVideos = _relatedVideos.asStateFlow()

        private val _videoSharedState = MutableStateFlow<VideoSharedState?>(null)

        /** 当前视频的共享状态（交互 + 历史）。 */
        val videoSharedState = _videoSharedState.asStateFlow()

        /**
         * 最近一次详情请求的 aid。
         *
         * 快速连续切换视频时，先发出的请求可能后返回；只允许最新请求写入共享状态，
         * 避免旧视频的详情/相关视频覆盖新视频（调用方都在主线程，读写无需加锁）。
         */
        private var latestDetailRequestAid = 0L

        /**
         * 查过 分 P 的视频：aid → 分 P 列表（空列表表示只有一个分 P）。
         *
         * 播放器每次切集都会补一次分 P，缓存后不必对同一个视频反复请求。
         * 请求在 IO 线程发起、列表在主线程替换，所以用并发容器。
         */
        private val ugcPagesByAid = ConcurrentHashMap<Long, List<VideoPage>>()

        /** [updateVideoDetail] 最近一次写入的时刻（毫秒），供 [isDetailFresh] 判断能否复用。 */
        private var detailUpdatedAtMs = 0L

        /** 当前时刻（毫秒），测试里替换。 */
        internal var now: () -> Long = System::currentTimeMillis

        /**
         * 更新视频详情（同步相关视频和共享状态）。
         *
         * 供详情页 ViewModel 在加载完成后调用，确保播放器页面能获取相关视频数据。
         *
         * @param detail 视频详情
         */
        fun updateVideoDetail(detail: VideoDetail) {
            detailUpdatedAtMs = now()
            _videoDetail.update { detail }
            _relatedVideos.update { detail.relatedVideos }
            _videoSharedState.update {
                VideoSharedState(
                    aid = detail.aid,
                    liked = detail.userActions.like,
                    coined = detail.userActions.coin,
                    favorited = detail.userActions.favorite,
                    lastPlayedCid = detail.history.lastPlayedCid,
                    lastPlayedTime = detail.history.progress,
                )
            }
        }

        /**
         * 加载视频详情并更新共享状态。
         *
         * @param aid 视频 AV 号
         * @param preferApiType 接口类型
         */
        suspend fun loadVideoDetail(
            aid: Long,
            preferApiType: ApiType,
            bvid: String = "",
        ) {
            latestDetailRequestAid = aid
            runCatching {
                val detail = videoDetailRepository.getVideoDetail(aid = aid, preferApiType = preferApiType, bvid = bvid)
                // 已有更新的请求：丢弃本次过期响应，避免旧视频数据覆盖新视频
                if (latestDetailRequestAid != aid) {
                    logger.info { "Discard stale video detail: aid=$aid, latest=$latestDetailRequestAid" }
                    return@runCatching
                }
                updateVideoDetail(detail)
                logger.info { "Loaded video detail: aid=$aid, related=${detail.relatedVideos.size}" }
            }.onFailureExceptCancellation { e ->
                logger.error(e) { "Failed to load video detail: aid=$aid" }
            }
        }

        /**
         * 当前缓存的详情是否就是 [aid] 的，并且写入还不超过 [maxAgeMs]。
         *
         * 播放器进详情页刚看过的视频时用它省掉一次重复加载：详情页已经把同一个视频的详情装进来了，
         * 几秒后再取一遍结果不会变，却排在取播放地址之前。共享状态里的交互与历史进度以本地的为准
         * （它们由播放器随时更新），所以复用时不动它们。
         *
         * @param aid 视频 AV 号
         * @param maxAgeMs 允许复用的最长时限（毫秒）；不大于 0 表示不复用
         */
        fun isDetailFresh(
            aid: Long,
            maxAgeMs: Long,
        ): Boolean {
            if (maxAgeMs <= 0L || _videoDetail.value?.aid != aid) return false
            return now() - detailUpdatedAtMs in 0..maxAgeMs
        }

        /**
         * 获取视频同时观看人数文案。
         *
         * 按 [preferApiType] 选择 Web/App 接口。
         * 任何失败（网络错误、接口错误、UP 主关闭展示开关）均返回 null，
         * 调用方应保持现有文案不变，绝不影响播放。
         *
         * @param aid 视频 AV 号
         * @param cid 分 P CID
         * @param preferApiType 接口类型
         * @return 可展示的人数文本；不展示或失败时为 null
         */
        suspend fun getOnlineWatchingText(
            aid: Long,
            cid: Long,
            preferApiType: ApiType,
        ): String? =
            runCatching {
                videoDetailRepository.getOnlineTotalText(
                    aid = aid,
                    cid = cid,
                    preferApiType = preferApiType,
                )
            }.onFailureExceptCancellation { e ->
                logger.error(e) { "Failed to get online total: aid=$aid, cid=$cid" }
            }.getOrNull()

        /**
         * 取某个分集所在的整季分集，作为播放器的选集列表。
         *
         * 经普通视频入口打开的番剧分集（历史里按稿件记录的条目、稍后再看、收藏、搜索）只带着 aid，
         * 播放列表里只有它自己；调用方在拿到分集 ID 后用这里的结果替换播放列表，
         * 播放器内才能选同季的其他集。
         *
         * @param epid 番剧分集 ID
         * @param preferApiType 接口类型
         * @return 正片与附加分集；请求失败、超时或这一季没有分集时为 null，调用方保持原有列表
         * @throws kotlinx.coroutines.CancellationException 协程被取消时原样抛出
         */
        suspend fun getPgcEpisodes(
            epid: Int,
            preferApiType: ApiType,
        ): List<VideoListItem>? =
            runCatching {
                withTimeout(PGC_EPISODES_TIMEOUT_MS) {
                    videoDetailRepository
                        .getPgcVideoDetail(epid = epid, preferApiType = preferApiType)
                        .toVideoListItems()
                }.takeIf { it.isNotEmpty() }
            }.onFailureExceptCancellation { e ->
                // 只影响选集列表，不影响播放；超时与风控都可能发生，用 warn 免得刷屏
                logger.warn(e) { "Failed to load pgc episodes: epid=$epid" }
            }.getOrNull()

        /**
         * 取番剧本集的片头 / 片尾范围，供播放器自动跳过。
         *
         * 只影响「跳过片头片尾」这一个功能：超时、未登录、接口报错都返回空范围，不影响播放。
         *
         * @param epid 分集 ID
         * @param seasonId 番剧 season ID，0 表示未知
         * @return 片头 / 片尾范围；取不到时为 [SkipRanges.EMPTY]
         * @throws kotlinx.coroutines.CancellationException 协程被取消时原样抛出
         */
        suspend fun getPgcSkipRanges(
            epid: Int,
            seasonId: Int = 0,
        ): SkipRanges =
            runCatching {
                withTimeout(PGC_SKIP_RANGES_TIMEOUT_MS) {
                    videoDetailRepository.getPgcSkipRanges(epid = epid, seasonId = seasonId.takeIf { it != 0 })
                }
            }.onFailureExceptCancellation { e ->
                logger.warn(e) { "Failed to load pgc skip ranges: epid=$epid" }
            }.getOrDefault(SkipRanges.EMPTY)

        /**
         * 更新视频列表。
         *
         * @param items 新的视频列表
         */
        fun updateVideoList(items: List<VideoListItem>) {
            _videoList.update { items }
            // 不在列表里的视频不再需要分 P 缓存
            ugcPagesByAid.keys.retainAll(items.mapTo(mutableSetOf()) { it.aid })
        }

        /**
         * 给播放列表里的 UGC 视频补上分 P 信息，供自动连播和列表展开使用。
         *
         * 当前视频直接复用已加载的详情；番剧分集和查过的视频不再请求，番剧分集也不挂分 P；其余视频并发请求
         * （限 [UGC_PAGES_CONCURRENCY]）。请求期间列表可能被替换，结果以合并时仍在列表里的视频为准。
         *
         * @param preferApiType 接口类型
         */
        suspend fun updateUgcPages(preferApiType: ApiType) {
            val aids = _videoList.value.mapTo(mutableSetOf()) { it.aid }
            // 详情里带有全部分 P，当前视频不用再查
            _videoDetail.value?.takeIf { it.aid in aids }?.let { detail ->
                if (!ugcPagesByAid.containsKey(detail.aid)) ugcPagesByAid[detail.aid] = detail.pages
            }

            val pendingAids =
                _videoList.value
                    .filter { it.epid == null && it.ugcPages == null && !ugcPagesByAid.containsKey(it.aid) }
                    .map { it.aid }
            if (pendingAids.isNotEmpty()) {
                val semaphore = Semaphore(UGC_PAGES_CONCURRENCY)
                coroutineScope {
                    pendingAids.forEach { aid ->
                        launch {
                            semaphore.withPermit {
                                // 请求失败时不记缓存，下次切集再试
                                fetchUgcPages(aid, preferApiType)?.let { pages -> ugcPagesByAid[aid] = pages }
                            }
                        }
                    }
                }
            }

            _videoList.update { current ->
                current.map { item ->
                    val pages = ugcPagesByAid[item.aid]
                    // 番剧分集不挂分 P：老番的合集稿件与第 1 集共用 aid，播到它时这里能拿到全季的分 P，
                    // 挂上去会让选集面板里第 1 集下面多出一份与整季分集重复的列表
                    if (item.epid == null && item.ugcPages == null && pages != null && pages.size > 1) {
                        item.copy(ugcPages = pages)
                    } else {
                        item
                    }
                }
            }
        }

        /** 查询单个视频的分 P；失败时返回 null 并记日志。 */
        private suspend fun fetchUgcPages(
            aid: Long,
            preferApiType: ApiType,
        ): List<VideoPage>? =
            runCatching {
                videoDetailRepository.getUgcPages(aid = aid, preferApiType = preferApiType)
            }.onFailureExceptCancellation { e ->
                logger.warn(e) { "Failed to load ugc pages: aid=$aid" }
            }.getOrNull()

        /**
         * 更新播放历史（仅历史字段，不影响交互状态）。
         *
         * @param progress 播放进度（秒），-1 表示已看完
         * @param lastPlayedCid 最近播放的 CID
         */
        fun updateHistory(
            progress: Int,
            lastPlayedCid: Long,
        ) {
            _videoSharedState.update { old ->
                old?.copy(lastPlayedCid = lastPlayedCid, lastPlayedTime = progress)
                    ?: VideoSharedState(aid = 0, lastPlayedCid = lastPlayedCid, lastPlayedTime = progress)
            }
        }

        /**
         * 更新视频交互状态（仅交互字段，不影响历史进度），并通知详情页与播放器。
         *
         * @param aid 视频 AV 号
         * @param liked 是否点赞
         * @param coined 是否投币
         * @param favorited 是否收藏
         */
        fun updateVideoActionState(
            aid: Long,
            liked: Boolean? = null,
            coined: Boolean? = null,
            favorited: Boolean? = null,
        ) {
            _videoSharedState.update { old ->
                val current = old?.takeIf { it.aid == aid }
                VideoSharedState(
                    aid = aid,
                    liked = liked ?: current?.liked ?: false,
                    coined = coined ?: current?.coined ?: false,
                    favorited = favorited ?: current?.favorited ?: false,
                    lastPlayedCid = current?.lastPlayedCid ?: 0L,
                    lastPlayedTime = current?.lastPlayedTime ?: 0,
                )
            }
        }

        /** 重置所有状态。 */
        fun reset() {
            latestDetailRequestAid = 0L
            detailUpdatedAtMs = 0L
            ugcPagesByAid.clear()
            _videoList.update { emptyList() }
            _videoDetail.update { null }
            _relatedVideos.update { emptyList() }
            _videoSharedState.update { null }
        }
    }
