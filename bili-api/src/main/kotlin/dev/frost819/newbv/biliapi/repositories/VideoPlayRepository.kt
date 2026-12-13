package dev.frost819.newbv.biliapi.repositories

import bilibili.app.playerunite.v1.PlayViewUniteReply
import bilibili.app.playerunite.v1.PlayViewUniteReq
import bilibili.app.playerunite.v1.PlayerGrpcKt
import bilibili.app.playerunite.v1.playViewUniteReq
import bilibili.community.service.dm.v1.DMGrpcKt
import bilibili.community.service.dm.v1.dmSegMobileReq
import bilibili.community.service.dm.v1.dmViewReq
import bilibili.pgc.gateway.player.v2.PlayViewReply
import bilibili.pgc.gateway.player.v2.playViewReq
import bilibili.playershared.dashVideoOrNull
import bilibili.playershared.videoVod
import dev.frost819.newbv.biliapi.entity.ApiType
import dev.frost819.newbv.biliapi.entity.CodeType
import dev.frost819.newbv.biliapi.entity.PlayData
import dev.frost819.newbv.biliapi.entity.PlayUrlFlags
import dev.frost819.newbv.biliapi.entity.danmaku.DanmakuMask
import dev.frost819.newbv.biliapi.entity.danmaku.DanmakuMaskType
import dev.frost819.newbv.biliapi.entity.danmaku.DanmakuMeta
import dev.frost819.newbv.biliapi.entity.danmaku.toDanmakuMeta
import dev.frost819.newbv.biliapi.entity.video.HeartbeatVideoType
import dev.frost819.newbv.biliapi.entity.video.Subtitle
import dev.frost819.newbv.biliapi.entity.video.VideoShot
import dev.frost819.newbv.biliapi.grpc.utils.handleGrpcException
import dev.frost819.newbv.biliapi.http.BiliHttpApi
import dev.frost819.newbv.biliapi.http.entity.BiliResponse
import dev.frost819.newbv.biliapi.http.entity.danmaku.DanmakuData
import dev.frost819.newbv.biliapi.http.entity.danmaku.toDanmakuDataList
import dev.frost819.newbv.biliapi.http.entity.video.PlayUrlV2Data
import dev.frost819.newbv.biliapi.http.entity.video.VideoMoreInfo
import dev.frost819.newbv.biliapi.util.BiliLogger
import dev.frost819.newbv.biliapi.util.onFailureExceptCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import bilibili.pgc.gateway.player.v2.PlayURLGrpcKt as PgcPlayURLGrpcKt

/** playurl 接口「请求错误」的业务码：番剧接口带智能修复标志位的请求被服务端拒绝时返回它。 */
private const val CODE_BAD_REQUEST = -400

/** `/x/player/wbi/v2` 的复用时限：响应带着账号相关的内容（登录后才下发的 AI 字幕等），不能留久。 */
private const val VIDEO_MORE_INFO_TTL_MS = 60_000L

/** 最近一次取到的 `/x/player/wbi/v2` 响应，以及它是哪个分 P、什么时候取的。 */
private class CachedVideoMoreInfo(
    val aid: Long,
    val cid: Long,
    val fetchedAtMs: Long,
    val data: VideoMoreInfo,
)

class VideoPlayRepository(
    private val authRepository: AuthRepository,
    private val channelRepository: ChannelRepository,
) {
    private val logger = BiliLogger

    /**
     * `/x/player/wbi/v2` 的复用：字幕列表与弹幕蒙版都要它，同一个视频里两处同时各发一次只是重复。
     *
     * 持锁取数：先到的那一个在路上时，后到的等它回来直接用结果。只留最近一个分 P，
     * 到 [VIDEO_MORE_INFO_TTL_MS] 为止；失败的请求不缓存。
     */
    private val videoMoreInfoMutex = Mutex()
    private var cachedVideoMoreInfo: CachedVideoMoreInfo? = null

    /** 当前时刻（毫秒），测试里替换。 */
    internal var now: () -> Long = System::currentTimeMillis

    /**
     * 取 `/x/player/wbi/v2`，同一个分 P 在时限内复用上一次的结果。
     *
     * @param aid 视频 AV 号
     * @param cid 分 P CID
     */
    private suspend fun fetchVideoMoreInfo(
        aid: Long,
        cid: Long,
    ): VideoMoreInfo =
        videoMoreInfoMutex.withLock {
            val cached = cachedVideoMoreInfo
            if (cached != null && cached.aid == aid && cached.cid == cid) {
                val ageMs = now() - cached.fetchedAtMs
                if (ageMs in 0 until VIDEO_MORE_INFO_TTL_MS) return@withLock cached.data
            }
            val data =
                BiliHttpApi
                    .getVideoMoreInfo(
                        avid = aid,
                        cid = cid,
                    ).getResponseData()
            cachedVideoMoreInfo = CachedVideoMoreInfo(aid = aid, cid = cid, fetchedAtMs = now(), data = data)
            data
        }

    private val playerStub
        get() =
            runCatching {
                PlayerGrpcKt.PlayerCoroutineStub(channelRepository.requireDefaultChannel())
            }.getOrNull()
    private val pgcPlayUrlStub
        get() =
            runCatching {
                PgcPlayURLGrpcKt.PlayURLCoroutineStub(channelRepository.requireDefaultChannel())
            }.getOrNull()
    private val danmakuStub
        get() =
            runCatching {
                DMGrpcKt.DMCoroutineStub(channelRepository.requireDefaultChannel())
            }.getOrNull()

    /**
     * 服务端是否拒绝过智能修复标志位。
     *
     * 拒绝过一次后在进程内保持为 true，之后不再携带该标志位，见 [fetchWithRemasterFallback]。
     */
    @Volatile
    internal var remasterFlagRejected = false
        private set

    /**
     * 获取视频播放数据。
     *
     * 这个接口不需要「智能修复」标志位，请求里 `fnval` 始终是 4048：
     *
     * - App 接口（gRPC `PlayViewUnite`）在 `fnval=4048` 下就会下发 qn=100 的修复流，带上标志位
     *   （`12240`）返回的流逐项相同（2026-12-13 实测）。
     * - Web 接口（`/x/player/playurl`）带上标志位一律返回 `-400`，未登录和已登录的大会员账号
     *   都一样；番剧分集的修复流只从番剧接口下发，见 [getPgcPlayData]。
     *
     * 响应里带了修复流时由 [PlayData.remasterVideos] 分流。
     *
     * @param aid 视频 AV 号
     * @param cid 视频 CID
     * @param preferApiType 优先使用的接口类型
     */
    suspend fun getPlayData(
        aid: Long,
        cid: Long,
        preferApiType: ApiType,
    ): PlayData =
        when (preferApiType) {
            ApiType.Web -> {
                val playUrlData =
                    BiliHttpApi
                        .getVideoPlayUrl(
                            av = aid,
                            cid = cid,
                            fnval = PlayUrlFlags.FNVAL_ALL_DASH,
                            qn = 127,
                            fnver = 0,
                            fourk = 1,
                        ).getResponseData()

                PlayData.fromPlayUrlData(playUrlData)
            }

            ApiType.App -> {
                withContext(Dispatchers.IO) {
                    val codecTypes =
                        listOf(
                            CodeType.Code264,
                            CodeType.Code265,
                            CodeType.CodeAv1,
                        )
                    val replies =
                        codecTypes
                            .map { codecType ->
                                async {
                                    val playUniteReply =
                                        runCatching {
                                            playerStub?.playViewUnite(playViewUniteRequest(aid, cid, codecType))
                                                ?: throw IllegalStateException("Player stub is not initialized")
                                        }.onFailureExceptCancellation { error ->
                                            // 单个编码失败不抛出：记下分类后的原因，交由上层按整体结果降级
                                            logger.warn(classifiedGrpcError(error)) {
                                                "get play data failed: " +
                                                    "[aid=$aid, cid=$cid, codec=$codecType, api=$preferApiType]"
                                            }
                                        }.getOrNull()
                                    playUniteReply
                                }
                            }.awaitAll()
                    val result =
                        replies
                            .map {
                                it?.let { PlayData.fromPlayViewUniteReply(it) }
                            }.reduce { acc, playData ->
                                acc?.let { playData?.let { acc + playData } ?: acc } ?: playData
                            } ?: throw IllegalStateException("All codec types are failed to get play data")
                    result
                }
            }
        }

    /**
     * App 普通视频接口（`PlayViewUnite`）的取流请求。
     *
     * `fnval` 固定为 [PlayUrlFlags.FNVAL_ALL_DASH]，不带智能修复标志位，原因见 [getPlayData]。
     *
     * @param codecType 请求的编码；服务端返回它在这一编码下能给的最接近的一种
     */
    private fun playViewUniteRequest(
        aid: Long,
        cid: Long,
        codecType: CodeType,
    ): PlayViewUniteReq =
        playViewUniteReq {
            vod =
                videoVod {
                    this.aid = aid
                    this.cid = cid
                    fnval = PlayUrlFlags.FNVAL_ALL_DASH
                    qn = 127
                    fnver = 0
                    fourk = true
                    forceHost = 2
                    preferCodecType = codecType.toPlayerSharedCodeType()
                }
        }

    /**
     * 把 gRPC 异常换成分类后的异常，日志里能直接看出是鉴权、风控还是网络问题。
     *
     * [handleGrpcException] 只做分类并且必定抛出，这里只是借它完成分类。
     *
     * @param error 原始 gRPC 异常。
     * @return 分类后的 [dev.frost819.newbv.biliapi.grpc.utils.BiliGrpcException]，分类失败时返回原异常。
     */
    private fun classifiedGrpcError(error: Throwable): Throwable =
        runCatching { handleGrpcException(error) }.exceptionOrNull() ?: error

    /**
     * 带「智能修复」标志位请求番剧的播放地址，服务端不接受时退回普通请求。
     *
     * 只有番剧接口（Web）用它，原因见 [getPlayData]。实测这个接口带上标志位时，未登录的请求也返回
     * `code=0`，只是不给可播放的修复流；但没有修复流权限的登录账号是否会被以 `CODE_BAD_REQUEST`
     * 拒绝，没有条件验证。所以标志位仍然只在已登录时带，并且被拒一次就记住（[remasterFlagRejected]），
     * 本进程内不再携带，避免每个视频都多发一次注定失败的请求。
     *
     * 风控（-352）、未登录（-101）、网络异常、取消都不重试，按原样抛出：这类失败换成
     * 普通请求也好不了，重发只会放大风控。
     *
     * @param requestRemaster 调用方是否希望拿到智能修复流。
     * @param request 以给定 `fnval` 发出请求，返回原始响应体（不提取数据）。
     * @return 响应数据。
     */
    private suspend fun <T> fetchWithRemasterFallback(
        requestRemaster: Boolean,
        request: suspend (fnval: Int) -> BiliResponse<T>,
    ): T {
        val flagged = requestRemaster && !remasterFlagRejected && BiliHttpApi.sessData.isNotEmpty()
        if (!flagged) return request(PlayUrlFlags.FNVAL_ALL_DASH).getResponseData()

        val response = request(PlayUrlFlags.FNVAL_ALL_DASH_WITH_REMASTER)
        if (response.code != CODE_BAD_REQUEST) return response.getResponseData()

        remasterFlagRejected = true
        logger.warn {
            "playurl rejected the remaster flag (code=$CODE_BAD_REQUEST); " +
                "falling back and disabling the flag for this process"
        }
        return request(PlayUrlFlags.FNVAL_ALL_DASH).getResponseData()
    }

    /**
     * 获取番剧播放数据。
     *
     * DRM 番剧（响应里的 `is_drm`）在不声明 DRM 能力时，两个接口都只给到 720P 的明文流，
     * 大会员也一样。两个接口的应对不同：
     * - Web：请求里声明 DRM 能力，服务端即下发全清晰度的明文流，
     *   见 [PlayUrlFlags.DRM_TECH_TYPE_WIDEVINE]
     * - App：`PlayViewReq` 没有对应的字段，改为借用 Web 接口取流，见 [upgradeDrmFromWeb]
     *
     * 智能修复流（qn=100）在两个接口上的取法也不同（2026-12-13 实测，已登录的大会员账号）：
     *
     * - **Web**：`/pgc/player/web/v2/playurl` 带上标志位（`fnval=12240`）才下发修复流，
     *   见 [fetchWithRemasterFallback]。
     * - **App**：gRPC `PlayView` 不下发修复流。带不带标志位、`qn` 取 127 还是 100，返回的流逐项相同，
     *   只是在 `video_info.quality` 里把 100 报成最高画质。同一集改用普通视频接口
     *   （`PlayViewUnite`）按 aid + cid 请求就能拿到，所以在它报了 100 却没有下发时，
     *   由 [fetchRemasterFromUnite] 补上。
     *
     * @param aid 视频 AV 号，可为空
     * @param cid 视频 CID，可为空
     * @param epid 分集 ID
     * @param preferCodec 偏好的编码
     * @param preferApiType 优先使用的接口类型
     * @param requestRemaster 是否请求智能修复流。App 接口下要同时有 [aid] 和 [cid] 才能补修复流
     */
    suspend fun getPgcPlayData(
        aid: Long?,
        cid: Long?,
        epid: Int,
        preferCodec: CodeType = CodeType.NoCode,
        preferApiType: ApiType,
        requestRemaster: Boolean = false,
    ): PlayData {
        logger.debug {
            "get pgc play data: " +
                "[aid=$aid, cid=$cid, epid=$epid, preferCodec=$preferCodec, preferApiType=$preferApiType]"
        }
        return when (preferApiType) {
            ApiType.Web -> fetchPgcFromWeb(aid, cid, epid, requestRemaster)

            ApiType.App ->
                withContext(Dispatchers.IO) {
                    fetchPgcFromApp(aid, cid, epid, requestRemaster)
                }
        }
    }

    /**
     * 经 Web 接口取番剧播放数据。
     *
     * 请求始终声明 DRM 能力：DRM 番剧不声明只给到 720P，对普通番剧没有影响。
     * 万一服务端因此下发了加密流——本端解不了密——退回不带声明的请求。
     */
    private suspend fun fetchPgcFromWeb(
        aid: Long?,
        cid: Long?,
        epid: Int,
        requestRemaster: Boolean,
    ): PlayData {
        var playUrlData = fetchPgcPlayUrl(aid, cid, epid, requestRemaster, declareDrm = true)
        if (playUrlData.videoInfo.isDrmProtected) {
            logger.warn { "pgc playurl returned DRM-protected streams; retrying without the DRM flag" }
            playUrlData = fetchPgcPlayUrl(aid, cid, epid, requestRemaster, declareDrm = false)
        }
        return PlayData.fromPlayUrlV2Data(playUrlData)
    }

    /**
     * 请求番剧播放地址（`/pgc/player/web/v2/playurl`）。
     *
     * @param declareDrm 是否声明 DRM 能力，见 [PlayUrlFlags.DRM_TECH_TYPE_WIDEVINE]
     */
    private suspend fun fetchPgcPlayUrl(
        aid: Long?,
        cid: Long?,
        epid: Int,
        requestRemaster: Boolean,
        declareDrm: Boolean,
    ): PlayUrlV2Data =
        fetchWithRemasterFallback(requestRemaster) { fnval ->
            BiliHttpApi.getPgcVideoPlayUrlV2(
                av = aid,
                cid = cid,
                epid = epid,
                fnval = fnval,
                qn = 127,
                fnver = 0,
                fourk = 1,
                drmTechType = if (declareDrm) PlayUrlFlags.DRM_TECH_TYPE_WIDEVINE else null,
            )
        }

    /**
     * 经 App gRPC 接口取番剧播放数据：按编码各请求一次后合并。
     *
     * DRM 番剧在这里只拿得到 720P，拿到后再借 Web 接口补全清晰度（见 [upgradeDrmFromWeb]）。
     *
     * @param requestRemaster 是否请求智能修复流，见 [fetchRemasterFromUnite]
     */
    private suspend fun fetchPgcFromApp(
        aid: Long?,
        cid: Long?,
        epid: Int,
        requestRemaster: Boolean,
    ): PlayData {
        val codecTypes =
            listOf(
                CodeType.Code264,
                CodeType.Code265,
                CodeType.CodeAv1,
            )
        val replies =
            coroutineScope {
                codecTypes
                    .map { codecType ->
                        val req =
                            playViewReq {
                                this.epid = epid.toLong()
                                cid?.let { this.cid = it }
                                qn = 127
                                fnver = 0
                                fnval = PlayUrlFlags.FNVAL_ALL_DASH
                                fourk = true
                                forceHost = 0
                                download = 0
                                preferCodecType = codecType.toPgcPlayUrlCodeType()
                            }
                        async {
                            val playReply =
                                runCatching {
                                    pgcPlayUrlStub?.playView(req)
                                        ?: throw IllegalStateException("Pgc play url stub is not initialized")
                                }.onFailureExceptCancellation { error ->
                                    // 单个编码失败不抛出：记下分类后的原因，交由上层按整体结果降级
                                    logger.warn(classifiedGrpcError(error)) {
                                        "get pgc play data failed: " +
                                            "[aid=$aid, cid=$cid, epid=$epid, codec=$codecType]"
                                    }
                                }.getOrNull()
                            playReply
                        }
                    }.awaitAll()
            }
        val playData =
            replies
                .map {
                    it?.let { PlayData.fromPgcPlayViewReply(it) }
                }.reduce { acc, playData ->
                    acc?.let { playData?.let { acc + playData } ?: acc } ?: playData
                } ?: throw IllegalStateException("All codec types are failed to get play data")

        val isDrm = replies.any { it != null && it.business.isDrm }
        val drmTechType = replies.firstOrNull { it != null }?.business?.drmTechType
        logger.debug {
            "pgc app play data: [isDrm=$isDrm, topQuality=${playData.topQuality}, drmTechType=$drmTechType]"
        }
        val result = if (isDrm) upgradeDrmFromWeb(aid, cid, epid, playData) else playData
        if (!requestRemaster || !lacksRemaster(result, replies)) return result
        return result.withRemasterSupplement(aid, cid, codecTypes)
    }

    /**
     * 番剧接口报了「智能修复」是最高画质（[PlayUrlFlags.REMASTER_QUALITY]），却没有下发这一条流。
     *
     * @param replies 番剧接口三种编码的回复，任何一回复了就算。
     */
    private fun lacksRemaster(
        result: PlayData,
        replies: List<PlayViewReply?>,
    ): Boolean =
        result.remasterVideos.isEmpty() &&
            replies.any { it?.videoInfo?.quality == PlayUrlFlags.REMASTER_QUALITY }

    /**
     * 在番剧接口的结果上补智能修复流；没有可补的流时原样返回。
     *
     * 借 Web 取到的流是 Web 签发的：App 签发的修复流并进去，拉流时请求头对不上会取不到，这种结果不补。
     */
    private suspend fun PlayData.withRemasterSupplement(
        aid: Long?,
        cid: Long?,
        codecTypes: List<CodeType>,
    ): PlayData {
        if (aid == null || cid == null || urlSignedBy != ApiType.App) return this
        val supplement = fetchRemasterFromUnite(aid, cid, codecTypes) ?: return this
        // 只并入视频流，音频、试看状态等仍以番剧接口的为准
        return copy(
            dashVideos = dashVideos + supplement.dashVideos,
            codec = codec + supplement.codec,
        )
    }

    /**
     * 从普通视频接口取番剧分集的智能修复流。
     *
     * 番剧接口（gRPC `PlayView`）不下发修复流，见 [getPgcPlayData]。三种编码各请求一次，与 [getPlayData]
     * 的 App 分支一致：修复流在 AVC 的请求里是 AVC、在 HEVC 的请求里是 HEVC，AV1 的请求拿到的也是
     * HEVC 那条，所以同一个编码只留一条。任何一次失败只是少一种编码，不影响播放。
     *
     * @return 只含修复流的播放数据；没有拿到可播放的修复流时为 null。
     */
    private suspend fun fetchRemasterFromUnite(
        aid: Long,
        cid: Long,
        codecTypes: List<CodeType>,
    ): PlayData? =
        coroutineScope {
            codecTypes
                .map { codecType ->
                    async {
                        val reply =
                            runCatching {
                                playerStub?.playViewUnite(playViewUniteRequest(aid, cid, codecType))
                                    ?: throw IllegalStateException("Player stub is not initialized")
                            }.onFailureExceptCancellation { error ->
                                // 单个编码失败不抛出：只是少一种编码的修复流，不影响播放
                                logger.warn(classifiedGrpcError(error)) {
                                    "get pgc remaster failed: [aid=$aid, cid=$cid, codec=$codecType]"
                                }
                            }.getOrNull()
                        reply
                    }
                }.awaitAll()
                .mapNotNull { reply -> reply?.let { remasterOnly(it) } }
                .reduceOrNull { acc, playData -> acc + playData }
        }

    /**
     * 取出 [PlayViewUniteReply] 里可播放的修复流。
     *
     * 只认 DASH 的流：回复里只有试看流（`segmentVideo`）时不是 DASH，不能当修复流用。
     *
     * @return 只含修复流的播放数据；没有可播放的修复流时为 null。
     */
    private fun remasterOnly(reply: PlayViewUniteReply): PlayData? {
        if (reply.vodInfo.streamListList.none { it.dashVideoOrNull != null }) return null
        val playData = PlayData.fromPlayViewUniteReply(reply)
        val remaster = playData.remasterVideos.filter { it.baseUrl.isNotBlank() }
        if (remaster.isEmpty()) return null
        return PlayData(
            dashVideos = remaster,
            dashAudios = emptyList(),
            codec = playData.codec.filterKeys { it == PlayUrlFlags.REMASTER_QUALITY },
            urlSignedBy = ApiType.App,
        )
    }

    /**
     * DRM 番剧借用 Web 接口取全清晰度的流。
     *
     * App 接口对 DRM 番剧只给到 720P，而 `PlayViewReq` 没有可用的 DRM 声明字段；Web 接口声明后
     * 下发的是明文流（见 [PlayUrlFlags.DRM_TECH_TYPE_WIDEVINE]）。只在 Web 的结果确实有更高
     * 清晰度时采用。取不到（风控、网络等）不影响播放，保留 App 接口的结果。
     *
     * 不请求智能修复：这里只为补清晰度。带修复流的 DRM 番剧没有样本，这条路径没有验证过。
     */
    private suspend fun upgradeDrmFromWeb(
        aid: Long?,
        cid: Long?,
        epid: Int,
        appPlayData: PlayData,
    ): PlayData {
        // 未登录时 Web 拿不到比 App 更高的清晰度，不必多一次请求
        if (BiliHttpApi.sessData.isEmpty()) return appPlayData

        val webPlayData =
            runCatching { fetchPgcFromWeb(aid, cid, epid, requestRemaster = false) }
                .onFailureExceptCancellation { error ->
                    logger.warn(error) {
                        "failed to fetch DRM pgc play data from the web api; " +
                            "keeping the app-api result: [aid=$aid, cid=$cid, epid=$epid]"
                    }
                }.getOrNull()
                ?: return appPlayData

        val appTopQuality = appPlayData.topQuality ?: return appPlayData
        val webTopQuality = webPlayData.topQuality ?: return appPlayData
        logger.debug { "drm pgc play data: [appTopQuality=$appTopQuality, webTopQuality=$webTopQuality]" }
        return if (webTopQuality > appTopQuality) webPlayData else appPlayData
    }

    suspend fun getSubtitle(
        aid: Long,
        cid: Long,
        preferApiType: ApiType,
    ): List<Subtitle> =
        when (preferApiType) {
            ApiType.Web -> {
                val response = fetchVideoMoreInfo(aid = aid, cid = cid)
                response.subtitle
                    ?.subtitles
                    ?.map { Subtitle.fromSubtitleItem(it) }
                    ?: emptyList()
            }

            ApiType.App -> {
                val dmViewReply =
                    runCatching {
                        danmakuStub?.dmView(
                            dmViewReq {
                                pid = aid
                                oid = cid
                                type = 1
                            },
                        )
                    }.onFailure { handleGrpcException(it) }.getOrThrow()
                dmViewReply
                    ?.subtitle
                    ?.subtitlesList
                    ?.map { Subtitle.fromSubtitleItem(it) }
                    ?: emptyList()
            }
        }

    suspend fun sendHeartbeat(
        aid: Long,
        cid: Long,
        time: Int,
        type: HeartbeatVideoType = HeartbeatVideoType.Video,
        subType: Int? = null,
        epid: Int? = null,
        seasonId: Int? = null,
        preferApiType: ApiType,
    ) {
        val result =
            when (preferApiType) {
                ApiType.Web ->
                    BiliHttpApi.sendHeartbeat(
                        avid = aid,
                        cid = cid,
                        playedTime = time,
                        type = type.value,
                        subType = subType,
                        epid = epid,
                        sid = seasonId,
                        csrf = authRepository.biliJct,
                    )

                ApiType.App ->
                    BiliHttpApi.sendHeartbeatApp(
                        avid = aid,
                        cid = cid,
                        playedTime = time,
                        type = type.value,
                        subType = subType,
                        epid = epid,
                        sid = seasonId,
                        mid = authRepository.mid,
                        accessKey = authRepository.accessToken,
                    )
            }
        logger.debug { "send heartbeat result: $result" }
    }

    /**
     * 获取弹幕元数据（分段配置）。
     *
     * 固定走 Web dm/view 通道：App gRPC 的 DmViewReply 不含 dmSge 字段，
     * 且该接口未登录可用，单一数据源最简（参考 blbl 项目做法）。
     *
     * @param aid 视频 AV 号
     * @param cid 视频 CID
     * @return 弹幕元数据（分段大小、分段总数、弹幕是否关闭）
     * @throws Exception 网络失败或响应解析失败时抛出，由调用方决定兜底策略
     */
    suspend fun getDanmakuMeta(
        aid: Long,
        cid: Long,
    ): DanmakuMeta = BiliHttpApi.getDanmakuView(cid = cid, avid = aid).toDanmakuMeta()

    /**
     * 获取指定 6 分钟分段的弹幕。
     *
     * @param aid 视频 AV 号
     * @param cid 视频 CID
     * @param segmentIndex 从 1 开始的分段索引
     * @param preferApiType 优先使用的接口类型
     * @return 该分段的弹幕列表
     */
    suspend fun getDanmakuSegment(
        aid: Long,
        cid: Long,
        segmentIndex: Int,
        preferApiType: ApiType,
    ): List<DanmakuData> =
        when (preferApiType) {
            // 下载与 protobuf 解析都在 IO 线程上做：调用方是 viewModelScope（主线程），
            // 一段弹幕多的有上万条，解出来再映射要几十毫秒，放在主线程上会顶掉正在跑的动画
            ApiType.Web ->
                withContext(Dispatchers.IO) {
                    BiliHttpApi.getDanmakuSeg(
                        cid = cid,
                        avid = aid,
                        segmentIndex = segmentIndex,
                    )
                }

            ApiType.App ->
                withContext(Dispatchers.IO) {
                    val reply =
                        runCatching {
                            danmakuStub?.dmSegMobile(
                                dmSegMobileReq {
                                    pid = aid
                                    oid = cid
                                    type = 1
                                    this.segmentIndex = segmentIndex.toLong()
                                },
                            ) ?: throw IllegalStateException("Danmaku stub is not initialized")
                        }.onFailure { handleGrpcException(it) }.getOrThrow()
                    reply.toDanmakuDataList()
                }
        }

    suspend fun getDanmakuMask(
        aid: Long,
        cid: Long,
        preferApiType: ApiType,
    ): DanmakuMask? {
        val danmakuMaskUrl =
            when (preferApiType) {
                ApiType.Web -> fetchVideoMoreInfo(aid = aid, cid = cid).dmMask?.maskUrl

                ApiType.App -> {
                    val dmViewReply =
                        runCatching {
                            danmakuStub?.dmView(
                                dmViewReq {
                                    pid = aid
                                    oid = cid
                                    type = 1
                                },
                            )
                        }.onFailure { handleGrpcException(it) }.getOrThrow()
                    dmViewReply?.mask?.maskUrl
                }
            } ?: return null

        val maskUrl =
            when (preferApiType) {
                ApiType.Web -> danmakuMaskUrl.replace("mobmask", "webmask")
                ApiType.App -> danmakuMaskUrl.replace("webmask", "mobmask")
            }
        val danmakuMaskType =
            when (preferApiType) {
                ApiType.Web -> DanmakuMaskType.WebMask
                ApiType.App -> DanmakuMaskType.MobMask
            }
        // 蒙版流是阻塞式 InputStream，且解析要按段做 gzip 解压（纯 CPU + 阻塞读），
        // 统一切到 IO 线程，保证调用方可在主线程安全调用而不卡 UI
        return withContext(Dispatchers.IO) {
            // 直接拿流，不缓冲到 ByteArray；流只在块内有效，解析必须在块里做完
            BiliHttpApi.downloadAsStream(maskUrl) { maskStream ->
                DanmakuMask.fromStream(maskStream, danmakuMaskType)
            }
        }
    }

    suspend fun getVideoShot(
        aid: Long,
        cid: Long,
        preferApiType: ApiType,
    ): VideoShot? {
        val videoShortResponse =
            when (preferApiType) {
                ApiType.Web -> BiliHttpApi.getWebVideoShot(aid = aid, cid = cid)
                ApiType.App -> BiliHttpApi.getAppVideoShot(aid = aid, cid = cid)
            }
        val videoShot = VideoShot.fromVideoShot(videoShortResponse.getResponseData())
        return videoShot
    }
}
