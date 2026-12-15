package dev.frost819.newbv.biliapi.repositories

import bilibili.app.view.v1.ViewGrpcKt
import bilibili.app.view.v1.viewReq
import dev.frost819.newbv.biliapi.entity.ApiType
import dev.frost819.newbv.biliapi.entity.video.VideoAiSummary
import dev.frost819.newbv.biliapi.entity.video.VideoDetail
import dev.frost819.newbv.biliapi.entity.video.VideoPage
import dev.frost819.newbv.biliapi.entity.video.VideoViewPoint
import dev.frost819.newbv.biliapi.entity.video.season.SeasonDetail
import dev.frost819.newbv.biliapi.entity.video.season.SkipRanges
import dev.frost819.newbv.biliapi.grpc.utils.handleGrpcException
import dev.frost819.newbv.biliapi.http.BiliHttpApi
import dev.frost819.newbv.biliapi.http.entity.season.parseSkipRanges
import dev.frost819.newbv.biliapi.http.util.BiliAppConf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext

class VideoDetailRepository(
    private val authRepository: AuthRepository,
    private val channelRepository: ChannelRepository,
    private val favoriteRepository: FavoriteRepository,
    private val likeRepository: LikeRepository,
    private val coinRepository: CoinRepository,
) {
    private val viewStub
        get() =
            runCatching {
                ViewGrpcKt.ViewCoroutineStub(channelRepository.requireDefaultChannel())
            }.getOrNull()

    suspend fun getVideoDetail(
        aid: Long,
        preferApiType: ApiType,
        bvid: String = "",
    ): VideoDetail =
        when (preferApiType) {
            ApiType.Web -> {
                withContext(Dispatchers.IO) {
                    val videoDetailWithoutUserActions =
                        async {
                            val response =
                                BiliHttpApi.getVideoDetail(
                                    av = aid,
                                    bv = bvid.ifEmpty { null },
                                )
                            val httpVideoDetail = response.getResponseData()
                            VideoDetail.fromVideoDetail(httpVideoDetail)
                        }

                    // check liked, favoured, coined status...
                    val isFavoured =
                        async {
                            runCatching {
                                favoriteRepository.checkVideoFavoured(
                                    aid = aid,
                                    preferApiType = ApiType.Web,
                                )
                            }.onFailure {
                            }.getOrDefault(false)
                        }

                    val isLiked =
                        async {
                            runCatching {
                                likeRepository.checkVideoLiked(
                                    aid = aid,
                                    preferApiType = ApiType.Web,
                                )
                            }.onFailure {
                            }.getOrDefault(false)
                        }

                    val isCoined =
                        async {
                            runCatching {
                                coinRepository.checkVideoCoined(
                                    aid = aid,
                                    preferApiType = ApiType.Web,
                                )
                            }.onFailure {
                            }.getOrDefault(false)
                        }

                    // 播放器信息与历史进度出自同一个接口：分段看点（章节）也一并带回来
                    val playerInfo =
                        async {
                            runCatching {
                                val videoModeInfo =
                                    BiliHttpApi
                                        .getVideoMoreInfo(
                                            avid = aid,
                                            cid = videoDetailWithoutUserActions.await().cid,
                                        ).getResponseData()
                                val history =
                                    VideoDetail.History(
                                        progress = videoModeInfo.lastPlayTime / 1000,
                                        lastPlayedCid = videoModeInfo.lastPlayCid,
                                    )
                                history to videoModeInfo.viewPoints
                            }.onFailure {
                            }.getOrDefault(VideoDetail.History(0, 0) to emptyList<VideoViewPoint>())
                        }

                    videoDetailWithoutUserActions.await().let { detail ->
                        val newUserActions =
                            detail.userActions.copy(
                                favorite = isFavoured.await(),
                                like = isLiked.await(),
                                coin = isCoined.await(),
                            )
                        val (newHistory, viewPoints) = playerInfo.await()
                        detail.copy(
                            userActions = newUserActions,
                            history = newHistory,
                            viewPoints = viewPoints,
                        )
                    }
                }
            }

            ApiType.App -> {
                val viewReply =
                    runCatching {
                        viewStub?.view(
                            viewReq {
                                this.aid = aid.toLong()
                            },
                        ) ?: throw IllegalStateException("Player stub is not initialized")
                    }.onFailure { handleGrpcException(it) }.getOrThrow()
                val detail = VideoDetail.fromViewReply(viewReply)
                // gRPC view 的 reqUser 由客户端上报，服务端不会回填真实互动状态，
                // 未登录时也无从查询，因此仅在登录后按 App 通道补查，避免详情页误显示"未操作"
                if (authRepository.sessionData == null && authRepository.accessToken == null) {
                    detail
                } else {
                    fillUserActions(detail, ApiType.App)
                }
            }
        }

    /**
     * 补查当前账号对视频的点赞/投币/收藏状态。
     *
     * App gRPC 的 `view` 请求中 `reqUser` 由客户端上报，服务端不会回填，
     * 因此 App 通道需要单独查询，否则详情页会把已点赞/已投币/已收藏显示为未操作。
     *
     * 查询失败时保持 `false`，不影响详情展示。
     *
     * @param detail 已加载的视频详情
     * @param preferApiType 查询互动状态使用的接口类型
     */
    internal suspend fun fillUserActions(
        detail: VideoDetail,
        preferApiType: ApiType,
    ): VideoDetail =
        withContext(Dispatchers.IO) {
            val isFavoured =
                async {
                    runCatching {
                        favoriteRepository.checkVideoFavoured(aid = detail.aid, preferApiType = preferApiType)
                    }.getOrDefault(false)
                }
            val isLiked =
                async {
                    runCatching {
                        likeRepository.checkVideoLiked(aid = detail.aid, preferApiType = preferApiType)
                    }.getOrDefault(false)
                }
            val isCoined =
                async {
                    runCatching {
                        coinRepository.checkVideoCoined(aid = detail.aid, preferApiType = preferApiType)
                    }.getOrDefault(false)
                }
            detail.copy(
                userActions =
                    detail.userActions.copy(
                        favorite = isFavoured.await(),
                        like = isLiked.await(),
                        coin = isCoined.await(),
                    ),
            )
        }

    /**
     * 获取 UGC 视频的分 P 列表。
     *
     * @param aid 视频 AV 号
     * @param preferApiType 接口类型
     * @return 分 P 列表，只有一个分 P 时是单元素列表；请求失败时为 null。
     *   「失败」与「没有子分 P」要区分开，调用方据此决定下次是否重试
     * @throws CancellationException 协程被取消时原样抛出
     */
    suspend fun getUgcPages(
        aid: Long,
        preferApiType: ApiType,
    ): List<VideoPage>? =
        try {
            when (preferApiType) {
                ApiType.Web -> {
                    val detail =
                        BiliHttpApi
                            .getVideoInfo(
                                av = aid,
                            ).getResponseData()
                    detail.pages.map { VideoPage.fromVideoPage(it) }
                }

                ApiType.App -> {
                    val viewReply =
                        runCatching {
                            viewStub?.view(
                                viewReq {
                                    this.aid = aid
                                },
                            ) ?: throw IllegalStateException("Player stub is not initialized")
                        }.onFailure { handleGrpcException(it) }
                            .getOrThrow()

                    viewReply.pagesList.map { VideoPage.fromViewPage(it) }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        }

    /**
     * 获取视频同时观看人数的可展示文案。
     *
     * - Web：GET /x/player/online/total（无需 WBI 签名、无需登录），
     *   按 UP 主 show_switch 开关选择 total/count，关闭时返回 null
     * - App：GET https://app.bilibili.com/x/v2/view/video/online（appkey+sign 自动签名），
     *   返回服务端预格式化的 total_text（如 "8.8万+人在看"），归一化时剥离"人在看"后缀
     *
     * @param aid 视频 AV 号
     * @param cid 分 P CID
     * @param preferApiType 接口类型
     * @param bvid 视频 BV 号（可选，仅 Web 路径使用）
     * @return 可展示的纯人数文案（如 "9.4万+"，不含后缀）；UP 主关闭展示或文案为空时返回 null
     * @throws IllegalStateException 接口返回非 0 错误码或数据缺失
     */
    suspend fun getOnlineTotalText(
        aid: Long,
        cid: Long,
        preferApiType: ApiType,
        bvid: String = "",
    ): String? =
        when (preferApiType) {
            ApiType.Web ->
                withContext(Dispatchers.IO) {
                    BiliHttpApi
                        .getVideoOnlineTotal(
                            avid = aid,
                            bvid = bvid.ifEmpty { null },
                            cid = cid,
                        ).getResponseData()
                        .displayText()
                }

            ApiType.App ->
                withContext(Dispatchers.IO) {
                    // App 端返回带"人在看"后缀的完整文案（如 "1000+人在看"），
                    // 剥离后缀与 Web 端契约对齐，由 UI 层统一拼接"人正在看"
                    BiliHttpApi
                        .getAppVideoOnlineTotal(
                            aid = aid,
                            cid = cid,
                        ).getResponseData()
                        .online.totalText
                        .takeIf { it.isNotBlank() }
                        ?.removeSuffix("人在看")
                        ?.takeIf { it.isNotBlank() }
                }
        }

    suspend fun getPgcVideoDetail(
        epid: Int? = null,
        seasonId: Int? = null,
        preferApiType: ApiType,
    ): SeasonDetail {
        return when (preferApiType) {
            ApiType.Web -> {
                val webSeasonData =
                    BiliHttpApi
                        .getWebSeasonInfo(
                            epId = epid,
                            seasonId = seasonId,
                        ).getResponseData()
                val seasonDetail = SeasonDetail.fromSeasonData(webSeasonData)
                val firstEp = webSeasonData.episodes.firstOrNull() ?: return seasonDetail

                val playerIcon =
                    runCatching {
                        val videoModeInfo =
                            BiliHttpApi
                                .getVideoMoreInfo(
                                    avid = firstEp.aid,
                                    cid = firstEp.cid,
                                ).getResponseData()
                        val playerIcon = VideoDetail.PlayerIcon.fromPlayerIcon(videoModeInfo.playerIcon)
                        playerIcon
                    }.onFailure {
                    }.getOrDefault(null)
                seasonDetail.playerIcon = playerIcon
                seasonDetail
            }

            ApiType.App -> {
                val appSeasonData =
                    BiliHttpApi
                        .getAppSeasonInfo(
                            seasonId = seasonId,
                            epId = epid,
                            mobiApp = BiliAppConf.MOBI_APP,
                            accessKey = authRepository.accessToken ?: "",
                        ).getResponseData()
                SeasonDetail.fromSeasonData(appSeasonData)
            }
        }
    }

    /**
     * 获取番剧分集的片头 / 片尾时间范围，供播放器跳过。
     *
     * 走 Web 接口（App 接口没有对应字段），需要登录；未登录、接口报错或没有可跳过的内容时返回 [SkipRanges.EMPTY]。
     * 只影响「跳过片头片尾」这一个功能，任何失败都不该影响播放。
     *
     * @param epid 分集 ID
     * @param seasonId 番剧 season ID，可选；带上它服务端按整季返回
     * @return 片头 / 片尾范围
     * @throws kotlinx.coroutines.CancellationException 协程被取消时原样抛出
     */
    suspend fun getPgcSkipRanges(
        epid: Int,
        seasonId: Int? = null,
    ): SkipRanges =
        try {
            withContext(Dispatchers.IO) {
                val response = BiliHttpApi.getPgcSeasonUserStatus(seasonId = seasonId, epId = epid)
                parseSkipRanges(response.takeIf { it.code == 0 }?.data?.progress)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            SkipRanges.EMPTY
        }

    /**
     * 获取视频的 AI 总结。
     *
     * 只有 Web 接口，且必须登录（未登录接口返回 -101）。不支持 AI 摘要、没有摘要、请求出错都返回 null：
     * 它只喂播放器里的一个面板，任何失败都不该冒泡。
     *
     * @param aid 稿件 avid
     * @param bvid 稿件 bvid，可选；web 端两个都带，能带上就带
     * @param cid 视频 CID
     * @param upMid UP 主 mid，可选
     * @return AI 总结；没有或取不到时为 null
     * @throws kotlinx.coroutines.CancellationException 协程被取消时原样抛出
     */
    suspend fun getAiSummary(
        aid: Long,
        cid: Long,
        bvid: String? = null,
        upMid: Long? = null,
    ): VideoAiSummary? =
        try {
            withContext(Dispatchers.IO) {
                val response = BiliHttpApi.getVideoAiSummary(aid = aid, bvid = bvid, cid = cid, upMid = upMid)
                response.takeIf { it.code == 0 }?.data?.toSummary()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        }
}
