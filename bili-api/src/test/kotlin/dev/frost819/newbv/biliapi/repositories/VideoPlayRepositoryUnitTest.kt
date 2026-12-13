package dev.frost819.newbv.biliapi.repositories

import bilibili.app.playerunite.v1.PlayViewUniteReply
import bilibili.app.playerunite.v1.PlayViewUniteReq
import bilibili.app.playerunite.v1.PlayerGrpcKt
import bilibili.app.playerunite.v1.playViewUniteReply
import bilibili.pgc.gateway.player.v2.PlayURLGrpcKt
import bilibili.pgc.gateway.player.v2.PlayViewReply
import bilibili.pgc.gateway.player.v2.PlayViewReq
import bilibili.pgc.gateway.player.v2.dashItem
import bilibili.pgc.gateway.player.v2.dashVideo
import bilibili.pgc.gateway.player.v2.playViewBusinessInfo
import bilibili.pgc.gateway.player.v2.playViewReply
import bilibili.pgc.gateway.player.v2.stream
import bilibili.pgc.gateway.player.v2.streamInfo
import bilibili.pgc.gateway.player.v2.videoInfo
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.biliapi.entity.ApiType
import dev.frost819.newbv.biliapi.entity.CodeType
import dev.frost819.newbv.biliapi.entity.PlayData
import dev.frost819.newbv.biliapi.entity.PlayUrlFlags
import dev.frost819.newbv.biliapi.entity.video.HeartbeatVideoType
import dev.frost819.newbv.biliapi.http.BiliHttpApi
import dev.frost819.newbv.biliapi.http.entity.BiliResponse
import dev.frost819.newbv.biliapi.http.entity.RiskControlException
import dev.frost819.newbv.biliapi.http.entity.danmaku.DanmakuData
import dev.frost819.newbv.biliapi.http.entity.video.Dash
import dev.frost819.newbv.biliapi.http.entity.video.DashData
import dev.frost819.newbv.biliapi.http.entity.video.DashDolby
import dev.frost819.newbv.biliapi.http.entity.video.DashFlac
import dev.frost819.newbv.biliapi.http.entity.video.Durl
import dev.frost819.newbv.biliapi.http.entity.video.PlayUrlData
import dev.frost819.newbv.biliapi.http.entity.video.PlayUrlV2Data
import dev.frost819.newbv.biliapi.http.entity.video.SegmentBase
import dev.frost819.newbv.biliapi.http.entity.video.SupportFormat
import dev.frost819.newbv.biliapi.http.entity.video.VideoMoreInfo
import dev.frost819.newbv.biliapi.http.entity.video.VideoShot
import io.grpc.BindableService
import io.grpc.Status
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import io.mockk.MockKMatcherScope
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import bilibili.playershared.CodeType as SharedCodeType
import bilibili.playershared.dashItem as sharedDashItem
import bilibili.playershared.dashVideo as sharedDashVideo
import bilibili.playershared.responseUrl as sharedResponseUrl
import bilibili.playershared.segmentVideo as sharedSegmentVideo
import bilibili.playershared.stream as sharedStream
import bilibili.playershared.streamInfo as sharedStreamInfo
import bilibili.playershared.vodInfo as sharedVodInfo

/**
 * [VideoPlayRepository] 的单元测试。
 *
 * 通过 MockK 模拟 [BiliHttpApi] 单例，验证 Web 路径下的播放数据获取、
 * PGC 播放数据、字幕、心跳、弹幕蒙版、视频截图等功能。
 * gRPC 路径在通道为 null 时走 stub 为 null 的降级逻辑；取流逻辑（请求了什么、合并了什么）
 * 用进程内的假服务覆盖，见 [withFakeGrpcServer]。
 */
class VideoPlayRepositoryUnitTest {
    private lateinit var repository: VideoPlayRepository
    private lateinit var authRepository: AuthRepository
    private lateinit var channelRepository: ChannelRepository

    companion object {
        private const val AID = 993403941L
        private const val CID = 1051761130L
        private const val EPID = 469110
        private const val BILI_JCT = "test-bili-jct"
        private const val ACCESS_TOKEN = "test-access-token"
    }

    @BeforeEach
    fun setUp() {
        mockkObject(BiliHttpApi)
        authRepository = AuthRepository()
        authRepository.biliJct = BILI_JCT
        authRepository.accessToken = ACCESS_TOKEN
        channelRepository = ChannelRepository()
        repository = VideoPlayRepository(authRepository, channelRepository)
    }

    @AfterEach
    fun tearDown() {
        unmockkObject(BiliHttpApi)
    }

    // ------------------------------------------------------------------
    // getPlayData - Web
    // ------------------------------------------------------------------

    @Test
    fun `getPlayData Web returns PlayData with dash videos`() =
        runTest {
            val playUrlData = fakePlayUrlDataWithDash()
            coEvery {
                BiliHttpApi.getVideoPlayUrl(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
            } returns
                BiliResponse(code = 0, message = "", data = playUrlData)

            val result = repository.getPlayData(aid = AID, cid = CID, preferApiType = ApiType.Web)

            assertThat(result.dashVideos).hasSize(1)
            assertThat(result.dashVideos[0].quality).isEqualTo(80)
            assertThat(result.dashVideos[0].baseUrl).isEqualTo("https://video.example.com/80.m4s")
            assertThat(result.dashVideos[0].codecId).isEqualTo(7)
            assertThat(result.dashAudios).hasSize(1)
            assertThat(result.dashAudios[0].baseUrl).isEqualTo("https://audio.example.com/30280.m4s")
            assertThat(result.needPay).isFalse()
        }

    @Test
    fun `getPlayData Web maps preview durl when dash is null`() =
        runTest {
            val playUrlData = fakePlayUrlDataWithDurlOnly()
            coEvery {
                BiliHttpApi.getVideoPlayUrl(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
            } returns
                BiliResponse(code = 0, message = "", data = playUrlData)

            val result = repository.getPlayData(aid = AID, cid = CID, preferApiType = ApiType.Web)

            assertThat(result.dashVideos).hasSize(1)
            assertThat(result.dashVideos[0].baseUrl).isEqualTo("https://video.example.com/preview.flv")
            assertThat(result.dashVideos[0].quality).isEqualTo(80)
            assertThat(result.needPay).isTrue()
        }

    @Test
    fun `getPlayData Web maps dolby and flac audio`() =
        runTest {
            val playUrlData = fakePlayUrlDataWithDolbyAndFlac()
            coEvery {
                BiliHttpApi.getVideoPlayUrl(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
            } returns
                BiliResponse(code = 0, message = "", data = playUrlData)

            val result = repository.getPlayData(aid = AID, cid = CID, preferApiType = ApiType.Web)

            assertThat(result.dolby).isNotNull()
            assertThat(result.dolby!!.codecId).isEqualTo(30250)
            assertThat(result.flac).isNotNull()
            assertThat(result.flac!!.codecId).isEqualTo(30251)
        }

    @Test
    fun `getPlayData Web maps codec map from supportFormats`() =
        runTest {
            val playUrlData = fakePlayUrlDataWithDash()
            coEvery {
                BiliHttpApi.getVideoPlayUrl(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
            } returns
                BiliResponse(code = 0, message = "", data = playUrlData)

            val result = repository.getPlayData(aid = AID, cid = CID, preferApiType = ApiType.Web)

            assertThat(result.codec).containsKey(80)
            assertThat(result.codec[80]).containsExactly("avc1.640032,mp4a.40.2")
        }

    @Test
    fun `getPlayData Web passes fnval 4048 and qn 127`() =
        runTest {
            coEvery {
                BiliHttpApi.getVideoPlayUrl(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
            } returns
                BiliResponse(code = 0, message = "", data = fakePlayUrlDataWithDash())

            repository.getPlayData(aid = AID, cid = CID, preferApiType = ApiType.Web)

            coVerify {
                BiliHttpApi.getVideoPlayUrl(
                    av = eq(AID),
                    cid = eq(CID),
                    fnval = eq(4048),
                    qn = eq(127),
                    fnver = eq(0),
                    fourk = eq(1),
                )
            }
        }

    // ------------------------------------------------------------------
    // getPlayData - Web（不请求智能修复）
    // ------------------------------------------------------------------

    @Test
    fun `getPlayData Web keeps fnval 4048 even when logged in`() =
        runTest {
            every { BiliHttpApi.sessData } returns "test-sessdata"
            coEvery {
                BiliHttpApi.getVideoPlayUrl(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
            } returns
                BiliResponse(code = 0, message = "", data = fakePlayUrlDataWithDash())

            repository.getPlayData(aid = AID, cid = CID, preferApiType = ApiType.Web)

            // 普通视频接口带上修复标志位一律 -400，登录了也不带；番剧分集的修复流从番剧接口取
            coVerify(exactly = 1) {
                BiliHttpApi.getVideoPlayUrl(
                    eq(AID),
                    any(),
                    eq(CID),
                    eq(127),
                    eq(4048),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                )
            }
            coVerify(exactly = 0) {
                BiliHttpApi.getVideoPlayUrl(
                    any(),
                    any(),
                    any(),
                    any(),
                    eq(12240),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                )
            }
        }

    @Test
    fun `getPlayData Web throws RiskControlException on code -352`() =
        runTest {
            coEvery {
                BiliHttpApi.getVideoPlayUrl(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
            } returns
                BiliResponse(code = -352, message = "risk control", data = null)

            assertThrows<RiskControlException> {
                repository.getPlayData(aid = AID, cid = CID, preferApiType = ApiType.Web)
            }
        }

    // ------------------------------------------------------------------
    // getPlayData - App (channel is null, stub is null)
    // ------------------------------------------------------------------

    @Test
    fun `getPlayData App throws when all codec types fail with null channel`() =
        runTest {
            assertThrows<IllegalStateException> {
                repository.getPlayData(aid = AID, cid = CID, preferApiType = ApiType.App)
            }
        }

    // ------------------------------------------------------------------
    // getPlayData - App（gRPC 走进程内假服务）
    // ------------------------------------------------------------------

    @Test
    fun `getPlayData App requests fnval 4048 and returns the remaster stream delivered without the flag`() =
        withFakePlayerServer({ request -> uniteReply(request.vod.preferCodecType) }) { channelRepository, unite ->
            val result = appRepository(channelRepository).getPlayData(aid = AID, cid = CID, preferApiType = ApiType.App)

            // App 普通视频接口在默认请求下就下发修复流
            assertThat(result.remasters()).containsExactly("7:remaster-avc.m4s", "12:remaster-hevc.m4s")
            assertThat(
                result.regularVideos.map { "${it.quality}:${it.codecId}" },
            ).containsExactly("64:7", "64:12", "64:13")
            // 三种编码各请求一次，都是不带标志位的普通请求
            assertThat(unite.requests).hasSize(3)
            unite.requests.forEach { request ->
                assertThat(request.vod.aid).isEqualTo(AID)
                assertThat(request.vod.cid).isEqualTo(CID)
                assertThat(request.vod.fnval).isEqualTo(4048)
            }
        }

    // ------------------------------------------------------------------
    // getPgcPlayData - Web
    // ------------------------------------------------------------------

    @Test
    fun `getPgcPlayData Web returns PlayData from PlayUrlV2Data`() =
        runTest {
            val playUrlV2Data = fakePlayUrlV2Data()
            coEvery {
                BiliHttpApi.getPgcVideoPlayUrlV2(
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                )
            } returns
                BiliResponse(code = 0, message = "", data = playUrlV2Data)

            val result =
                repository.getPgcPlayData(
                    aid = AID,
                    cid = CID,
                    epid = EPID,
                    preferApiType = ApiType.Web,
                )

            assertThat(result.dashVideos).hasSize(1)
            assertThat(result.dashVideos[0].quality).isEqualTo(80)
            assertThat(result.needPay).isFalse()
        }

    @Test
    fun `getPgcPlayData Web passes fnval 4048, qn 127 and the DRM flag`() =
        runTest {
            coEvery {
                BiliHttpApi.getPgcVideoPlayUrlV2(
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                )
            } returns
                BiliResponse(code = 0, message = "", data = fakePlayUrlV2Data())

            val result =
                repository.getPgcPlayData(aid = AID, cid = CID, epid = EPID, preferApiType = ApiType.Web)

            // DRM 番剧不声明 DRM 能力只给到 720P，声明后放行到 1080P 高码率 / HDR 真彩；对普通番剧没有影响
            coVerify {
                BiliHttpApi.getPgcVideoPlayUrlV2(
                    av = eq(AID),
                    cid = eq(CID),
                    epid = eq(EPID),
                    fnval = eq(4048),
                    qn = eq(127),
                    fnver = eq(0),
                    fourk = eq(1),
                    drmTechType = eq(PlayUrlFlags.DRM_TECH_TYPE_WIDEVINE),
                )
            }
            assertThat(result.urlSignedBy).isEqualTo(ApiType.Web)
        }

    @Test
    fun `getPgcPlayData Web with requestRemaster sends fnval 12240 when logged in`() =
        runTest {
            every { BiliHttpApi.sessData } returns "test-sessdata"
            coEvery {
                BiliHttpApi.getPgcVideoPlayUrlV2(
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                )
            } returns
                BiliResponse(code = 0, message = "", data = fakePlayUrlV2Data())

            repository.getPgcPlayData(
                aid = AID,
                cid = CID,
                epid = EPID,
                preferApiType = ApiType.Web,
                requestRemaster = true,
            )

            coVerify(exactly = 1) {
                BiliHttpApi.getPgcVideoPlayUrlV2(
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    eq(12240),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                )
            }
        }

    @Test
    fun `getPgcPlayData Web with requestRemaster skips the flag when not logged in`() =
        runTest {
            every { BiliHttpApi.sessData } returns ""
            stubPgcPlayUrlV2(ok(fakePlayUrlV2Data()))

            repository.getPgcPlayData(
                aid = AID,
                cid = CID,
                epid = EPID,
                preferApiType = ApiType.Web,
                requestRemaster = true,
            )

            // 匿名带上标志位也拿不到可播放的修复流：直接发普通请求
            coVerify(exactly = 1) { pgcPlayUrlCallWithFnval(4048) }
            coVerify(exactly = 0) { pgcPlayUrlCallWithFnval(12240) }
        }

    @Test
    fun `getPgcPlayData Web falls back to fnval 4048 after the server rejects the flag`() =
        runTest {
            every { BiliHttpApi.sessData } returns "test-sessdata"
            stubPgcPlayUrlV2(BiliResponse(code = -400, message = "请求错误", data = null), ok(fakePlayUrlV2Data()))

            val result =
                repository.getPgcPlayData(
                    aid = AID,
                    cid = CID,
                    epid = EPID,
                    preferApiType = ApiType.Web,
                    requestRemaster = true,
                )

            assertThat(result.dashVideos).hasSize(1)
            coVerify(exactly = 1) { pgcPlayUrlCallWithFnval(12240) }
            coVerify(exactly = 1) { pgcPlayUrlCallWithFnval(4048) }
        }

    @Test
    fun `getPgcPlayData Web remembers the rejected flag and stops sending it`() =
        runTest {
            every { BiliHttpApi.sessData } returns "test-sessdata"
            stubPgcPlayUrlV2(
                BiliResponse(code = -400, message = "请求错误", data = null),
                ok(fakePlayUrlV2Data()),
                ok(fakePlayUrlV2Data()),
            )

            // 第二集仍然请求智能修复：服务端已经拒绝过，不该再发一次注定失败的请求
            repository.getPgcPlayData(
                aid = AID,
                cid = CID,
                epid = EPID,
                preferApiType = ApiType.Web,
                requestRemaster = true,
            )
            repository.getPgcPlayData(
                aid = AID,
                cid = CID,
                epid = EPID + 1,
                preferApiType = ApiType.Web,
                requestRemaster = true,
            )

            coVerify(exactly = 1) { pgcPlayUrlCallWithFnval(12240) }
            coVerify(exactly = 2) { pgcPlayUrlCallWithFnval(4048) }
        }

    @Test
    fun `getPgcPlayData Web does not retry when the flagged request hits risk control`() =
        runTest {
            every { BiliHttpApi.sessData } returns "test-sessdata"
            stubPgcPlayUrlV2(BiliResponse(code = -352, message = "risk control", data = null))

            assertThrows<RiskControlException> {
                repository.getPgcPlayData(
                    aid = AID,
                    cid = CID,
                    epid = EPID,
                    preferApiType = ApiType.Web,
                    requestRemaster = true,
                )
            }

            // 风控换成普通请求也好不了，重发只会放大风控
            verifyPgcPlayUrlCalls(times = 1)
        }

    // ------------------------------------------------------------------
    // getPgcPlayData - App (channel is null, stub is null)
    // ------------------------------------------------------------------

    @Test
    fun `getPgcPlayData App throws when all codec types fail with null channel`() =
        runTest {
            assertThrows<IllegalStateException> {
                repository.getPgcPlayData(aid = AID, cid = CID, epid = EPID, preferApiType = ApiType.App)
            }
        }

    // ------------------------------------------------------------------
    // getPgcPlayData - Web（DRM 番剧）
    // ------------------------------------------------------------------

    @Test
    fun `getPgcPlayData Web retries without the DRM flag when served encrypted streams`() =
        runTest {
            // 第一条响应带 widevine_pssh：本端解不了密，必须换一份不带声明的请求
            stubPgcPlayUrlV2(ok(fakePlayUrlV2Data().withWidevinePssh()), ok(fakePlayUrlV2Data()))

            val result =
                repository.getPgcPlayData(aid = AID, cid = CID, epid = EPID, preferApiType = ApiType.Web)

            assertThat(result.dashVideos.single().baseUrl).isEqualTo("https://video.example.com/80.m4s")
            coVerify(exactly = 1) {
                BiliHttpApi.getPgcVideoPlayUrlV2(
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    eq(PlayUrlFlags.DRM_TECH_TYPE_WIDEVINE),
                    any(),
                )
            }
            coVerify(exactly = 1) {
                BiliHttpApi.getPgcVideoPlayUrlV2(
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    isNull(),
                    any(),
                )
            }
        }

    @Test
    fun `getPgcPlayData Web retries when the response only carries drm_type`() =
        runTest {
            val drmTyped =
                fakePlayUrlV2Data().let { it.copy(videoInfo = it.videoInfo.copy(drmType = "widevine")) }
            stubPgcPlayUrlV2(ok(drmTyped), ok(fakePlayUrlV2Data()))

            repository.getPgcPlayData(aid = AID, cid = CID, epid = EPID, preferApiType = ApiType.Web)

            verifyPgcPlayUrlCalls(times = 2)
        }

    @Test
    fun `getPgcPlayData Web does not retry when the streams are clear`() =
        runTest {
            stubPgcPlayUrlV2(ok(fakePlayUrlV2Data()))

            repository.getPgcPlayData(aid = AID, cid = CID, epid = EPID, preferApiType = ApiType.Web)

            verifyPgcPlayUrlCalls(times = 1)
        }

    // ------------------------------------------------------------------
    // getPgcPlayData - App（DRM 番剧借用 Web 取流；gRPC 走进程内假服务）
    // ------------------------------------------------------------------

    @Test
    fun `getPgcPlayData App borrows web streams for a DRM bangumi`() =
        withFakePgcServer(appReply(qn = 64)) { channelRepository, server ->
            every { BiliHttpApi.sessData } returns "test-sessdata"
            // Web 借来的流最高 1080P，高于 App 给的 720P
            stubPgcPlayUrlV2(ok(fakePlayUrlV2Data()))

            val result =
                appRepository(channelRepository).getPgcPlayData(
                    aid = AID,
                    cid = CID,
                    epid = EPID,
                    preferApiType = ApiType.App,
                )

            assertThat(result.dashVideos.single().baseUrl).isEqualTo("https://video.example.com/80.m4s")
            assertThat(result.urlSignedBy).isEqualTo(ApiType.Web)
            // 借 Web 取流时同样声明 DRM 能力
            coVerify(exactly = 1) {
                BiliHttpApi.getPgcVideoPlayUrlV2(
                    eq(AID),
                    any(),
                    eq(EPID),
                    eq(CID),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    eq(PlayUrlFlags.DRM_TECH_TYPE_WIDEVINE),
                    any(),
                )
            }
            // 三种编码各请求一次
            assertThat(server.requests).hasSize(3)
            assertThat(server.requests.map { it.preferCodecType })
                .containsExactlyElementsIn(
                    listOf(CodeType.Code264, CodeType.Code265, CodeType.CodeAv1).map { it.toPgcPlayUrlCodeType() },
                )
        }

    @Test
    fun `getPgcPlayData App keeps the app streams when the web offers no higher quality`() =
        withFakePgcServer(appReply(qn = 80)) { channelRepository, _ ->
            every { BiliHttpApi.sessData } returns "test-sessdata"
            // 同样是 1080P：没有更高清晰度可拿，App 签发的地址更稳妥
            stubPgcPlayUrlV2(ok(fakePlayUrlV2Data()))

            val result = fetchPgcFromApp(channelRepository)

            assertThat(result.dashVideos.single().baseUrl).isEqualTo("https://app.example.com/video-80.m4s")
            assertThat(result.urlSignedBy).isEqualTo(ApiType.App)
        }

    @Test
    fun `getPgcPlayData App keeps the app streams when the web request fails`() =
        withFakePgcServer(appReply(qn = 64)) { channelRepository, _ ->
            every { BiliHttpApi.sessData } returns "test-sessdata"
            coEvery { anyPgcPlayUrlCall() } throws RuntimeException("risk control")

            val result = fetchPgcFromApp(channelRepository)

            // Web 被风控不影响播放：退回 App 的 720P
            assertThat(result.dashVideos.single().baseUrl).isEqualTo("https://app.example.com/video-64.m4s")
            assertThat(result.urlSignedBy).isEqualTo(ApiType.App)
        }

    @Test
    fun `getPgcPlayData App skips the web request when not logged in`() =
        withFakePgcServer(appReply(qn = 64)) { channelRepository, _ ->
            every { BiliHttpApi.sessData } returns ""

            val result = fetchPgcFromApp(channelRepository)

            // 匿名时 Web 拿不到比 App 更高的清晰度，不必多一次请求
            assertThat(result.dashVideos.single().baseUrl).isEqualTo("https://app.example.com/video-64.m4s")
            verifyPgcPlayUrlCalls(times = 0)
        }

    @Test
    fun `getPgcPlayData App never consults the web for a non-DRM bangumi`() =
        withFakePgcServer(appReply(qn = 112, drm = false)) { channelRepository, _ ->
            every { BiliHttpApi.sessData } returns "test-sessdata"

            val result = fetchPgcFromApp(channelRepository)

            assertThat(result.dashVideos.single().baseUrl).isEqualTo("https://app.example.com/video-112.m4s")
            verifyPgcPlayUrlCalls(times = 0)
        }

    // ------------------------------------------------------------------
    // getPgcPlayData - App（补智能修复流；gRPC 走进程内假服务）
    // ------------------------------------------------------------------

    @Test
    fun `getPgcPlayData App supplements the remaster stream from PlayViewUnite`() =
        withFakePlayServers(
            // 番剧接口报了最高画质 100，却只下发 720P / 480P / 360P
            pgcReply(topQuality = 100),
            { request -> uniteReply(request.vod.preferCodecType) },
        ) { channelRepository, pgc, unite ->
            val result = requestPgcRemaster(channelRepository)

            assertThat(result.remasters()).containsExactly("7:remaster-avc.m4s", "12:remaster-hevc.m4s")
            // 普通流、音频、编码表里番剧接口给的部分都原样保留
            assertThat(result.regularVideos.map { it.baseUrl }).containsExactlyElementsIn(pgcVideoUrls)
            assertThat(result.dashAudios.map { it.baseUrl }).containsExactly("https://cdn.test/pgc/audio.m4s")
            assertThat(result.codec[100]).containsExactly("avc1", "hev1")
            assertThat(result.codec[64]).containsExactly("avc1")
            assertThat(result.needPay).isFalse()
            assertThat(result.urlSignedBy).isEqualTo(ApiType.App)
            assertThat(pgc.requests).hasSize(3)
            // 三种编码各向普通视频接口请求一次，要的是同一集，不带标志位
            assertThat(unite.requests).hasSize(3)
            unite.requests.forEach { request ->
                assertThat(request.vod.aid).isEqualTo(AID)
                assertThat(request.vod.cid).isEqualTo(CID)
                assertThat(request.vod.fnval).isEqualTo(4048)
            }
        }

    @Test
    fun `getPgcPlayData App does not call PlayViewUnite when the pgc reply does not report quality 100`() =
        withFakePlayServers(
            pgcReply(topQuality = 64),
            { request -> uniteReply(request.vod.preferCodecType) },
        ) { channelRepository, _, unite ->
            val result = requestPgcRemaster(channelRepository)

            assertThat(result.remasterVideos).isEmpty()
            assertThat(unite.requests).isEmpty()
        }

    @Test
    fun `getPgcPlayData App does not call PlayViewUnite when the caller does not request remaster`() =
        withFakePlayServers(
            pgcReply(topQuality = 100),
            { request -> uniteReply(request.vod.preferCodecType) },
        ) { channelRepository, _, unite ->
            fetchPgcFromApp(channelRepository)

            assertThat(unite.requests).isEmpty()
        }

    @Test
    fun `getPgcPlayData App does not call PlayViewUnite without aid or cid`() =
        withFakePlayServers(
            pgcReply(topQuality = 100),
            { request -> uniteReply(request.vod.preferCodecType) },
        ) { channelRepository, _, unite ->
            val repository = appRepository(channelRepository)
            repository.getPgcPlayData(
                aid = null,
                cid = CID,
                epid = EPID,
                preferApiType = ApiType.App,
                requestRemaster = true,
            )
            repository.getPgcPlayData(
                aid = AID,
                cid = null,
                epid = EPID,
                preferApiType = ApiType.App,
                requestRemaster = true,
            )

            // 普通视频接口只认 aid + cid，缺一个就没法请求
            assertThat(unite.requests).isEmpty()
        }

    @Test
    fun `getPgcPlayData App does not call PlayViewUnite when the pgc reply already delivers the remaster stream`() =
        withFakePlayServers(
            pgcReply(topQuality = 100, withRemaster = true),
            { request -> uniteReply(request.vod.preferCodecType) },
        ) { channelRepository, _, unite ->
            val result = requestPgcRemaster(channelRepository)

            assertThat(result.remasters()).containsExactly("7:pgc/remaster.m4s")
            assertThat(unite.requests).isEmpty()
        }

    @Test
    fun `getPgcPlayData App keeps the pgc result when PlayViewUnite fails`() =
        withFakePlayServers(
            pgcReply(topQuality = 100),
            { throw Status.UNAVAILABLE.asException() },
        ) { channelRepository, _, unite ->
            val result = requestPgcRemaster(channelRepository)

            // 补不到修复流不影响播放：番剧接口的结果原样返回
            assertThat(result.dashVideos.map { it.baseUrl }).containsExactlyElementsIn(pgcVideoUrls)
            assertThat(result.dashAudios).hasSize(1)
            assertThat(result.urlSignedBy).isEqualTo(ApiType.App)
            assertThat(unite.requests).hasSize(3)
        }

    @Test
    fun `getPgcPlayData App keeps the other codecs when only some PlayViewUnite requests fail`() =
        withFakePlayServers(
            pgcReply(topQuality = 100),
            { request ->
                // 实测 HEVC 的修复流是有的；这里让 AVC 那一次失败，验证失败只少一种编码
                if (request.vod.preferCodecType == SharedCodeType.CODE264) throw Status.UNAVAILABLE.asException()
                uniteReply(request.vod.preferCodecType)
            },
        ) { channelRepository, _, unite ->
            val result = requestPgcRemaster(channelRepository)

            assertThat(result.remasters()).containsExactly("12:remaster-hevc.m4s")
            assertThat(result.codec[100]).containsExactly("hev1")
        }

    @Test
    fun `getPgcPlayData App ignores a remaster stream that has no address`() =
        withFakePlayServers(
            pgcReply(topQuality = 100),
            { request -> uniteReply(request.vod.preferCodecType, remasterUrl = "") },
        ) { channelRepository, _, unite ->
            val result = requestPgcRemaster(channelRepository)

            assertThat(result.remasterVideos).isEmpty()
            // 普通视频接口的普通流不能跟着并进来
            assertThat(result.dashVideos.map { it.baseUrl }).containsExactlyElementsIn(pgcVideoUrls)
            assertThat(result.codec.keys).doesNotContain(100)
        }

    @Test
    fun `getPgcPlayData App does not take the preview stream as remaster`() =
        withFakePlayServers(
            pgcReply(topQuality = 100),
            { unitePreviewReply() },
        ) { channelRepository, _, unite ->
            val result = requestPgcRemaster(channelRepository)

            // 试看流不是 DASH，不能当修复流用；试看状态仍以番剧接口的为准
            assertThat(result.remasterVideos).isEmpty()
            assertThat(result.needPay).isFalse()
            assertThat(result.dashVideos.map { it.baseUrl }).containsExactlyElementsIn(pgcVideoUrls)
        }

    @Test
    fun `getPgcPlayData App does not supplement a result borrowed from the web api`() =
        withFakePlayServers(
            // DRM 番剧：App 只给到 720P，借 Web 取到更高的清晰度后，结果换成 Web 签发的
            pgcReply(topQuality = 100, drm = true),
            { request -> uniteReply(request.vod.preferCodecType) },
        ) { channelRepository, _, unite ->
            every { BiliHttpApi.sessData } returns "test-sessdata"
            stubPgcPlayUrlV2(ok(fakePlayUrlV2Data()))

            val result = requestPgcRemaster(channelRepository)

            assertThat(result.urlSignedBy).isEqualTo(ApiType.Web)
            // App 签发的修复流并进 Web 签发的结果，拉流时请求头对不上，不去补
            assertThat(unite.requests).isEmpty()
        }

    // ------------------------------------------------------------------
    // getSubtitle - Web
    // ------------------------------------------------------------------

    @Test
    fun `getSubtitle Web maps subtitle items`() =
        runTest {
            val videoMoreInfo = fakeVideoMoreInfoWithSubtitles()
            coEvery { BiliHttpApi.getVideoMoreInfo(any(), any()) } returns
                BiliResponse(code = 0, message = "", data = videoMoreInfo)

            val result = repository.getSubtitle(aid = AID, cid = CID, preferApiType = ApiType.Web)

            assertThat(result).hasSize(2)
            assertThat(result[0].lang).isEqualTo("zh-Hans")
            assertThat(result[0].langDoc).isEqualTo("中文（简体）")
            assertThat(result[0].type).isEqualTo(dev.frost819.newbv.biliapi.entity.video.SubtitleType.CC)
            assertThat(result[1].lang).isEqualTo("ai-zh")
            assertThat(result[1].type).isEqualTo(dev.frost819.newbv.biliapi.entity.video.SubtitleType.AI)
        }

    @Test
    fun `getSubtitle Web returns empty list when subtitle is null`() =
        runTest {
            coEvery { BiliHttpApi.getVideoMoreInfo(any(), any()) } returns
                BiliResponse(code = 0, message = "", data = fakeVideoMoreInfoNoSubtitle())

            val result = repository.getSubtitle(aid = AID, cid = CID, preferApiType = ApiType.Web)

            assertThat(result).isEmpty()
        }

    @Test
    fun `getSubtitle Web returns empty list when subtitles list is empty`() =
        runTest {
            val videoMoreInfo =
                fakeVideoMoreInfoNoSubtitle().copy(
                    subtitle =
                        VideoMoreInfo.Subtitle(
                            allowSubmit = false,
                            lan = "",
                            lanDoc = "",
                            subtitles = emptyList(),
                        ),
                )
            coEvery { BiliHttpApi.getVideoMoreInfo(any(), any()) } returns
                BiliResponse(code = 0, message = "", data = videoMoreInfo)

            val result = repository.getSubtitle(aid = AID, cid = CID, preferApiType = ApiType.Web)

            assertThat(result).isEmpty()
        }

    // ------------------------------------------------------------------
    // getSubtitle - App (channel is null, stub is null)
    // ------------------------------------------------------------------

    @Test
    fun `getSubtitle App returns empty list when danmakuStub is null`() =
        runTest {
            val result = repository.getSubtitle(aid = AID, cid = CID, preferApiType = ApiType.App)

            assertThat(result).isEmpty()
        }

    // ------------------------------------------------------------------
    // sendHeartbeat
    // ------------------------------------------------------------------

    @Test
    fun `sendHeartbeat Web calls BiliHttpApi sendHeartbeat with csrf`() =
        runTest {
            coEvery {
                BiliHttpApi.sendHeartbeat(
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                )
            } returns
                "{\"code\":0}"

            repository.sendHeartbeat(
                aid = AID,
                cid = CID,
                time = 60,
                preferApiType = ApiType.Web,
            )

            coVerify {
                BiliHttpApi.sendHeartbeat(
                    avid = eq(AID),
                    cid = eq(CID),
                    playedTime = eq(60),
                    type = eq(HeartbeatVideoType.Video.value),
                    csrf = eq(BILI_JCT),
                )
            }
        }

    @Test
    fun `sendHeartbeat App uses HTTP App API not gRPC`() =
        runTest {
            coEvery {
                BiliHttpApi.sendHeartbeatApp(
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                )
            } returns "{\"code\":0}"

            repository.sendHeartbeat(aid = AID, cid = CID, time = 30, preferApiType = ApiType.App)

            coVerify {
                BiliHttpApi.sendHeartbeatApp(
                    avid = eq(AID),
                    cid = eq(CID),
                    playedTime = eq(30),
                    type = eq(HeartbeatVideoType.Video.value),
                    accessKey = any(),
                )
            }
        }

    @Test
    fun `sendHeartbeat Web uses null csrf when biliJct is null`() =
        runTest {
            authRepository.biliJct = null
            coEvery {
                BiliHttpApi.sendHeartbeat(
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                )
            } returns
                "{\"code\":0}"

            repository.sendHeartbeat(aid = AID, cid = CID, time = 10, preferApiType = ApiType.Web)

            coVerify {
                BiliHttpApi.sendHeartbeat(
                    avid = eq(AID),
                    cid = eq(CID),
                    playedTime = eq(10),
                    type = eq(HeartbeatVideoType.Video.value),
                    csrf = isNull(),
                )
            }
        }

    @Test
    fun `sendHeartbeat Web passes season type and subType`() =
        runTest {
            coEvery {
                BiliHttpApi.sendHeartbeat(
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                )
            } returns
                "{\"code\":0}"

            repository.sendHeartbeat(
                aid = AID,
                cid = CID,
                time = 100,
                type = HeartbeatVideoType.Season,
                subType = 4,
                epid = 706666,
                seasonId = 39707,
                preferApiType = ApiType.Web,
            )

            coVerify {
                BiliHttpApi.sendHeartbeat(
                    avid = eq(AID),
                    cid = eq(CID),
                    playedTime = eq(100),
                    type = eq(HeartbeatVideoType.Season.value),
                    subType = eq(4),
                    epid = eq(706666),
                    sid = eq(39707),
                    csrf = eq(BILI_JCT),
                )
            }
        }

    @Test
    fun `sendHeartbeat App passes accessKey from auth`() =
        runTest {
            coEvery {
                BiliHttpApi.sendHeartbeatApp(
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                )
            } returns "{\"code\":0}"

            repository.sendHeartbeat(aid = AID, cid = CID, time = 5, preferApiType = ApiType.App)

            coVerify {
                BiliHttpApi.sendHeartbeatApp(
                    avid = eq(AID),
                    cid = eq(CID),
                    playedTime = eq(5),
                    type = eq(HeartbeatVideoType.Video.value),
                    accessKey = eq(ACCESS_TOKEN),
                )
            }
        }

    // ------------------------------------------------------------------
    // /x/player/wbi/v2 的复用
    // ------------------------------------------------------------------

    @Test
    fun `subtitle list and danmaku mask share one more-info request`() =
        runTest {
            // 字幕与蒙版在同一时刻各要一次：持锁取数，后到的等先到的回来直接用结果
            val gate = CompletableDeferred<Unit>()
            coEvery { BiliHttpApi.getVideoMoreInfo(avid = AID, cid = CID) } coAnswers {
                gate.await()
                BiliResponse(code = 0, message = "", data = fakeVideoMoreInfoWithSubtitles())
            }

            val subtitles = async { repository.getSubtitle(aid = AID, cid = CID, preferApiType = ApiType.Web) }
            val mask = async { repository.getDanmakuMask(aid = AID, cid = CID, preferApiType = ApiType.Web) }
            runCurrent()
            gate.complete(Unit)
            val subtitleList = subtitles.await()
            assertThat(mask.await()).isNull()

            assertThat(subtitleList).hasSize(2)
            coVerify(exactly = 1) { BiliHttpApi.getVideoMoreInfo(avid = AID, cid = CID) }
        }

    @Test
    fun `more-info is requested again for another part or once it is stale`() =
        runTest {
            var nowMs = 1_000L
            repository.now = { nowMs }
            coEvery { BiliHttpApi.getVideoMoreInfo(any(), any()) } returns
                BiliResponse(code = 0, message = "", data = fakeVideoMoreInfoNoSubtitle())

            repository.getSubtitle(aid = AID, cid = CID, preferApiType = ApiType.Web)
            // 同一个分 P、还在时限内：复用
            repository.getDanmakuMask(aid = AID, cid = CID, preferApiType = ApiType.Web)
            coVerify(exactly = 1) { BiliHttpApi.getVideoMoreInfo(avid = AID, cid = CID) }

            // 别的分 P：各取各的
            repository.getSubtitle(aid = AID, cid = CID + 1, preferApiType = ApiType.Web)
            coVerify(exactly = 1) { BiliHttpApi.getVideoMoreInfo(avid = AID, cid = CID + 1) }

            // 到点失效：换号之后不能沿用上一个账号的（登录后才下发的 AI 字幕）
            nowMs += 60_001L
            repository.getSubtitle(aid = AID, cid = CID + 1, preferApiType = ApiType.Web)
            coVerify(exactly = 2) { BiliHttpApi.getVideoMoreInfo(avid = AID, cid = CID + 1) }
        }

    @Test
    fun `a failed more-info request is not cached`() =
        runTest {
            coEvery { BiliHttpApi.getVideoMoreInfo(any(), any()) } throws IOException("timeout")
            val first =
                runCatching { repository.getSubtitle(aid = AID, cid = CID, preferApiType = ApiType.Web) }
            assertThat(first.isFailure).isTrue()

            coEvery { BiliHttpApi.getVideoMoreInfo(any(), any()) } returns
                BiliResponse(code = 0, message = "", data = fakeVideoMoreInfoWithSubtitles())
            val retry = repository.getDanmakuMask(aid = AID, cid = CID, preferApiType = ApiType.Web)

            assertThat(retry).isNull()
            coVerify(exactly = 2) { BiliHttpApi.getVideoMoreInfo(avid = AID, cid = CID) }
        }

    // ------------------------------------------------------------------
    // getDanmakuMask - Web
    // ------------------------------------------------------------------

    @Test
    fun `getDanmakuMask Web returns null when dmMask is null`() =
        runTest {
            coEvery { BiliHttpApi.getVideoMoreInfo(any(), any()) } returns
                BiliResponse(code = 0, message = "", data = fakeVideoMoreInfoNoSubtitle())

            val result = repository.getDanmakuMask(aid = AID, cid = CID, preferApiType = ApiType.Web)

            assertThat(result).isNull()
        }

    // ------------------------------------------------------------------
    // getDanmakuMask - App (channel is null, stub is null)
    // ------------------------------------------------------------------

    @Test
    fun `getDanmakuMask App returns null when danmakuStub is null`() =
        runTest {
            val result = repository.getDanmakuMask(aid = AID, cid = CID, preferApiType = ApiType.App)

            assertThat(result).isNull()
        }

    // ------------------------------------------------------------------
    // getVideoShot - Web
    // ------------------------------------------------------------------

    @Test
    fun `getVideoShot Web returns null when pvData is null and images empty`() =
        runTest {
            val videoShot =
                dev.frost819.newbv.biliapi.http.entity.video.VideoShot(
                    pvData = null,
                    image = emptyList(),
                )
            coEvery { BiliHttpApi.getWebVideoShot(any(), any(), any(), any()) } returns
                BiliResponse(code = 0, message = "", data = videoShot)

            val result = repository.getVideoShot(aid = AID, cid = CID, preferApiType = ApiType.Web)

            assertThat(result).isNull()
        }

    @Test
    fun `getVideoShot Web returns null when image download fails`() =
        runTest {
            val videoShot =
                dev.frost819.newbv.biliapi.http.entity.video.VideoShot(
                    pvData = "https://pv.example.com/data.bin",
                    image = listOf("https://img.example.com/shot.jpg"),
                )
            coEvery { BiliHttpApi.getWebVideoShot(any(), any(), any(), any()) } returns
                BiliResponse(code = 0, message = "", data = videoShot)
            coEvery { BiliHttpApi.download(any()) } throws RuntimeException("network error")

            val result = repository.getVideoShot(aid = AID, cid = CID, preferApiType = ApiType.Web)

            assertThat(result).isNull()
        }

    // ------------------------------------------------------------------
    // getVideoShot - App
    // ------------------------------------------------------------------

    @Test
    @Disabled("Video shots are Web-only")
    fun `getVideoShot App returns null when pvData is null and images empty`() =
        runTest {
            val videoShot =
                dev.frost819.newbv.biliapi.http.entity.video.VideoShot(
                    pvData = null,
                    image = emptyList(),
                )
            coEvery { BiliHttpApi.getAppVideoShot(any(), any()) } returns
                BiliResponse(code = 0, message = "", data = videoShot)

            val result = repository.getVideoShot(aid = AID, cid = CID, preferApiType = ApiType.App)

            assertThat(result).isNull()
        }

    @Test
    fun `getVideoShot Web calls getWebVideoShot with aid and cid`() =
        runTest {
            coEvery { BiliHttpApi.getWebVideoShot(any(), any(), any(), any()) } returns
                BiliResponse(
                    code = 0,
                    message = "",
                    data =
                        dev.frost819.newbv.biliapi.http.entity.video
                            .VideoShot(),
                )

            repository.getVideoShot(aid = AID, cid = CID, preferApiType = ApiType.Web)

            coVerify {
                BiliHttpApi.getWebVideoShot(aid = eq(AID), cid = eq(CID))
            }
        }

    @Test
    @Disabled("Video shots are Web-only")
    fun `getVideoShot App calls getAppVideoShot with aid and cid`() =
        runTest {
            coEvery { BiliHttpApi.getAppVideoShot(any(), any()) } returns
                BiliResponse(
                    code = 0,
                    message = "",
                    data =
                        dev.frost819.newbv.biliapi.http.entity.video
                            .VideoShot(),
                )

            repository.getVideoShot(aid = AID, cid = CID, preferApiType = ApiType.App)

            coVerify {
                BiliHttpApi.getAppVideoShot(aid = eq(AID), cid = eq(CID))
            }
        }

    // ------------------------------------------------------------------
    // getDanmakuSegment
    // ------------------------------------------------------------------

    @Test
    fun `getDanmakuSegment Web calls HTTP seg API with aid cid and segmentIndex`() =
        runTest {
            val fake = listOf(fakeDanmakuData(61.5f), fakeDanmakuData(62f))
            coEvery {
                BiliHttpApi.getDanmakuSeg(cid = any(), avid = any(), segmentIndex = any())
            } returns fake

            val result =
                repository.getDanmakuSegment(
                    aid = AID,
                    cid = CID,
                    segmentIndex = 1,
                    preferApiType = ApiType.Web,
                )

            assertThat(result).hasSize(2)
            assertThat(result[0].dmid).isEqualTo(fake[0].dmid)
            coVerify {
                BiliHttpApi.getDanmakuSeg(
                    cid = eq(CID),
                    avid = eq(AID),
                    segmentIndex = eq(1),
                )
            }
        }

    @Test
    fun `getDanmakuSegment App throws when danmakuStub is null`() =
        runTest {
            assertThrows<IllegalStateException> {
                repository.getDanmakuSegment(
                    aid = AID,
                    cid = CID,
                    segmentIndex = 1,
                    preferApiType = ApiType.App,
                )
            }
        }

    @Test
    fun `getDanmakuSegment Web propagates network error`() =
        runTest {
            coEvery {
                BiliHttpApi.getDanmakuSeg(cid = any(), avid = any(), segmentIndex = any())
            } throws RuntimeException("network error")

            assertThrows<RuntimeException> {
                repository.getDanmakuSegment(
                    aid = AID,
                    cid = CID,
                    segmentIndex = 2,
                    preferApiType = ApiType.Web,
                )
            }
        }

    // ------------------------------------------------------------------
    // 测试夹具
    // ------------------------------------------------------------------

    private fun fakeDanmakuData(time: Float): DanmakuData =
        DanmakuData(
            time = time,
            type = 1,
            size = 25,
            color = 0xFFFFFF,
            timestamp = 1700000000,
            pool = 0,
            midHash = "hash",
            dmid = (time * 1000).toLong(),
            level = 5,
            text = "seg danmaku",
        )

    private fun fakePlayUrlDataWithDash(): PlayUrlData =
        PlayUrlData(
            from = "server",
            result = "suee",
            message = "",
            quality = 80,
            format = "flv",
            timeLength = 300000,
            acceptFormat = "flv,flv720,flv480",
            videoCodecId = 7,
            seekParam = "start",
            seekType = "offset",
            dash =
                Dash(
                    duration = 300,
                    minBufferTime = 1.5f,
                    video =
                        listOf(
                            DashData(
                                id = 80,
                                baseUrl = "https://video.example.com/80.m4s",
                                backupUrl = listOf("https://backup.example.com/80.m4s"),
                                bandwidth = 500000,
                                mimeType = "video/mp4",
                                codecs = "avc1.640032",
                                width = 1920,
                                height = 1080,
                                frameRate = "60",
                                sar = "1:1",
                                startWithSap = 1,
                                segmentBase = SegmentBase(initialization = "0-1000", indexRange = "1001-2000"),
                                codecId = 7,
                            ),
                        ),
                    audio =
                        listOf(
                            DashData(
                                id = 30280,
                                baseUrl = "https://audio.example.com/30280.m4s",
                                backupUrl = emptyList(),
                                bandwidth = 128000,
                                mimeType = "audio/mp4",
                                codecs = "mp4a.40.2",
                                width = 0,
                                height = 0,
                                frameRate = "",
                                sar = "",
                                startWithSap = 0,
                                segmentBase = SegmentBase(initialization = "0-500", indexRange = "501-1000"),
                                codecId = 0,
                            ),
                        ),
                    dolby = DashDolby(),
                    flac = null,
                ),
            supportFormats =
                listOf(
                    SupportFormat(
                        quality = 80,
                        format = "flv",
                        newDescription = "1080P",
                        description = "1080P",
                        displayDesc = "1080P",
                        superScript = "",
                        codecs = listOf("avc1.640032,mp4a.40.2"),
                    ),
                ),
        )

    private fun fakePlayUrlDataWithDolbyAndFlac(): PlayUrlData =
        PlayUrlData(
            from = "server",
            result = "suee",
            message = "",
            quality = 80,
            format = "flv",
            timeLength = 300000,
            acceptFormat = "flv",
            videoCodecId = 7,
            seekParam = "start",
            seekType = "offset",
            dash =
                Dash(
                    duration = 300,
                    minBufferTime = 1.5f,
                    video =
                        listOf(
                            DashData(
                                id = 80,
                                baseUrl = "https://video.example.com/80.m4s",
                                backupUrl = emptyList(),
                                bandwidth = 500000,
                                mimeType = "video/mp4",
                                codecs = "avc1.640032",
                                width = 1920,
                                height = 1080,
                                frameRate = "60",
                                sar = "1:1",
                                startWithSap = 1,
                                segmentBase = SegmentBase(initialization = "0-1000", indexRange = "1001-2000"),
                                codecId = 7,
                            ),
                        ),
                    audio =
                        listOf(
                            DashData(
                                id = 30280,
                                baseUrl = "https://audio.example.com/30280.m4s",
                                backupUrl = emptyList(),
                                bandwidth = 128000,
                                mimeType = "audio/mp4",
                                codecs = "mp4a.40.2",
                                width = 0,
                                height = 0,
                                frameRate = "",
                                sar = "",
                                startWithSap = 0,
                                segmentBase = SegmentBase(initialization = "0-500", indexRange = "501-1000"),
                                codecId = 0,
                            ),
                        ),
                    dolby =
                        DashDolby(
                            audio =
                                listOf(
                                    DashData(
                                        id = 30250,
                                        baseUrl = "https://audio.example.com/dolby.m4s",
                                        backupUrl = emptyList(),
                                        bandwidth = 256000,
                                        mimeType = "audio/mp4",
                                        codecs = "ec-3",
                                        width = 0,
                                        height = 0,
                                        frameRate = "",
                                        sar = "",
                                        startWithSap = 0,
                                        segmentBase = SegmentBase(initialization = "0-500", indexRange = "501-1000"),
                                        codecId = 0,
                                    ),
                                ),
                            type = 2,
                        ),
                    flac =
                        DashFlac(
                            display = true,
                            audio =
                                DashData(
                                    id = 30251,
                                    baseUrl = "https://audio.example.com/flac.m4s",
                                    backupUrl = emptyList(),
                                    bandwidth = 320000,
                                    mimeType = "audio/mp4",
                                    codecs = "fLaC",
                                    width = 0,
                                    height = 0,
                                    frameRate = "",
                                    sar = "",
                                    startWithSap = 0,
                                    segmentBase = SegmentBase(initialization = "0-500", indexRange = "501-1000"),
                                    codecId = 0,
                                ),
                        ),
                ),
            supportFormats = emptyList(),
        )

    private fun fakePlayUrlDataWithDurlOnly(): PlayUrlData =
        PlayUrlData(
            from = "server",
            result = "suee",
            message = "",
            quality = 80,
            format = "flv",
            timeLength = 300000,
            acceptFormat = "flv",
            videoCodecId = 7,
            seekParam = "start",
            seekType = "offset",
            durl =
                listOf(
                    Durl(
                        order = 1,
                        length = 300000,
                        size = 1000000,
                        ahead = "",
                        vhead = "",
                        url = "https://video.example.com/preview.flv",
                        backupUrl = listOf("https://backup.example.com/preview.flv"),
                    ),
                ),
            dash = null,
            supportFormats = emptyList(),
        )

    private fun fakePlayUrlV2Data(): PlayUrlV2Data {
        val videoInfo = fakePlayUrlDataWithDash()
        return PlayUrlV2Data(
            expInfo = PlayUrlV2Data.ExpInfo(buyVipDonatedSeason = 0),
            playCheck = PlayUrlV2Data.PlayCheck(playDetail = ""),
            playViewBusinessInfo =
                PlayUrlV2Data.PlayViewBusinessInfo(
                    episodeInfo =
                        PlayUrlV2Data.PlayViewBusinessInfo.EpisodeInfo(
                            aid = AID,
                            bvid = "BV1xx",
                            cid = CID,
                            deliveryBusinessFragmentVideo = false,
                            deliveryFragmentVideo = false,
                            epId = EPID,
                            epStatus = 0,
                            interaction =
                                PlayUrlV2Data.PlayViewBusinessInfo.EpisodeInfo.Interaction(
                                    interaction = false,
                                ),
                            longTitle = "EP1",
                            title = "第一集",
                        ),
                    seasonInfo =
                        PlayUrlV2Data.PlayViewBusinessInfo.SeasonInfo(
                            seasonId = 39707,
                            seasonType = 1,
                        ),
                    userStatus =
                        PlayUrlV2Data.PlayViewBusinessInfo.UserStatus(
                            followInfo =
                                PlayUrlV2Data.PlayViewBusinessInfo.UserStatus.FollowInfo(
                                    follow = 0,
                                    followStatus = 0,
                                ),
                            isLogin = 1,
                            payInfo =
                                PlayUrlV2Data.PlayViewBusinessInfo.UserStatus.PayInfo(
                                    payCheck = 0,
                                    payPackPaid = 0,
                                    sponsor = 0,
                                ),
                            vipInfo =
                                PlayUrlV2Data.PlayViewBusinessInfo.UserStatus.VipInfo(
                                    realVip = false,
                                ),
                            watchProgress =
                                PlayUrlV2Data.PlayViewBusinessInfo.UserStatus.WatchProgress(
                                    currentWatchProgress = 0,
                                    lastEpId = 0,
                                    lastTime = 0,
                                ),
                        ),
                ),
            videoInfo = videoInfo,
            viewInfo =
                PlayUrlV2Data.ViewInfo(
                    aiRepairQnTrialInfo = PlayUrlV2Data.ViewInfo.AiRepairQnTrialInfo(trialAble = false),
                    endPage = PlayUrlV2Data.ViewInfo.EndPage(hide = true),
                    extToast = kotlinx.serialization.json.JsonPrimitive(""),
                    qnTrialInfo = PlayUrlV2Data.ViewInfo.QnTrialInfo(trialAble = false),
                    report =
                        PlayUrlV2Data.ViewInfo.Report(
                            epId = "$EPID",
                            epStatus = "0",
                            seasonId = "39707",
                            seasonStatus = "0",
                            seasonType = "1",
                            vipStatus = "0",
                            vipType = "0",
                        ),
                ),
        )
    }

    private fun fakeVideoMoreInfoWithSubtitles(): VideoMoreInfo =
        fakeVideoMoreInfoNoSubtitle().copy(
            subtitle =
                VideoMoreInfo.Subtitle(
                    allowSubmit = false,
                    lan = "",
                    lanDoc = "",
                    subtitles =
                        listOf(
                            VideoMoreInfo.SubtitleItem(
                                id = 1L,
                                lan = "zh-Hans",
                                lanDoc = "中文（简体）",
                                isLock = false,
                                subtitleUrl = "https://subtitle.example.com/zh-Hans.json",
                                type = 0,
                                idStr = "1",
                                aiType = 0,
                                aiStatus = 0,
                            ),
                            VideoMoreInfo.SubtitleItem(
                                id = 2L,
                                lan = "ai-zh",
                                lanDoc = "AI中文",
                                isLock = false,
                                subtitleUrl = "https://subtitle.example.com/ai-zh.json",
                                type = 1,
                                idStr = "2",
                                aiType = 1,
                                aiStatus = 1,
                            ),
                        ),
                ),
        )

    private fun fakeVideoMoreInfoNoSubtitle(): VideoMoreInfo =
        VideoMoreInfo(
            aid = AID,
            bvid = "BV1xx",
            allowBp = false,
            noShare = false,
            cid = CID,
            maxLimit = 0,
            pageNo = 1,
            hasNext = false,
            ipInfo =
                VideoMoreInfo.IpInfo(
                    ip = "",
                    zoneIp = "",
                    zoneId = 0,
                    country = "",
                    province = "",
                    city = "",
                ),
            loginMid = 0L,
            loginMidHash = "",
            isOwner = false,
            name = "UP主",
            permission = "",
            levelInfo =
                dev.frost819.newbv.biliapi.http.entity.user.LevelInfo(
                    currentLevel = 0,
                    currentMin = 0,
                    currentExp = 0,
                    nextExp = 0,
                ),
            vip =
                dev.frost819.newbv.biliapi.http.entity.user.Vip(
                    type = 0,
                    status = 0,
                    dueDate = 0L,
                    vipPayType = 0,
                    themeType = 0,
                    label =
                        dev.frost819.newbv.biliapi.http.entity.user.Vip.Label(
                            path = "",
                            text = "",
                            labelTheme = "",
                            textColor = "",
                            bgStyle = 0,
                            bgColor = "",
                            borderColor = "",
                        ),
                    avatarSubscript = 0,
                    nicknameColor = "",
                    role = 0,
                    avatarSubscriptUrl = "",
                    tvVipStatus = 0,
                    tvVipPayType = 0,
                ),
            answerStatue = 0,
            blockTime = 0,
            role = "",
            lastPlayTime = 0,
            lastPlayCid = 0L,
            nowTime = 0,
            onlineCount = 0,
            dmMask = null,
            subtitle = null,
            playerIcon = null,
            viewPoints = kotlinx.serialization.json.JsonArray(emptyList()),
            isUgcPayPreview = false,
            previewToast = "",
            pcdnLoader = null,
            options = VideoMoreInfo.Options(is360 = false, withoutVip = false),
            guideAttention = kotlinx.serialization.json.JsonArray(emptyList()),
            jumpCard = kotlinx.serialization.json.JsonArray(emptyList()),
            operationCard = kotlinx.serialization.json.JsonArray(emptyList()),
            onlineSwitch =
                VideoMoreInfo.OnlineSwitch(
                    enableGrayDashPlayback = "",
                    newBroadcast = "",
                    realtimeDm = "",
                    subtitleSubmitSwitch = "",
                ),
            fawkes = VideoMoreInfo.Fawkes(configVersion = 0, ffVersion = 0),
            showSwitch = VideoMoreInfo.ShowSwitch(longProgress = false),
            toastBlock = false,
        )

    // ------------------------------------------------------------------
    // 测试夹具：DRM 番剧
    // ------------------------------------------------------------------

    private fun ok(data: PlayUrlV2Data): BiliResponse<PlayUrlV2Data> = BiliResponse(code = 0, message = "", data = data)

    /** 用 App 接口取一次番剧播放数据。 */
    private suspend fun fetchPgcFromApp(channelRepository: ChannelRepository): PlayData =
        appRepository(channelRepository).getPgcPlayData(
            aid = AID,
            cid = CID,
            epid = EPID,
            preferApiType = ApiType.App,
        )

    private fun appRepository(channelRepository: ChannelRepository) =
        VideoPlayRepository(authRepository, channelRepository)

    /**
     * 对 `/pgc/player/web/v2/playurl` 的一次调用，实参全部匹配任意值。
     *
     * 只能在 MockK 的 block（`coEvery` / `coVerify`）里调用：在别处调用会真的打到被 mock 的接口上。
     */
    private suspend fun MockKMatcherScope.anyPgcPlayUrlCall(): BiliResponse<PlayUrlV2Data> =
        BiliHttpApi.getPgcVideoPlayUrlV2(
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
        )

    /** 让 `/pgc/player/web/v2/playurl` 按顺序返回 [responses]（最后一个可以重复给出）。 */
    private suspend fun stubPgcPlayUrlV2(vararg responses: BiliResponse<PlayUrlV2Data>) {
        coEvery { anyPgcPlayUrlCall() } returnsMany responses.toList()
    }

    /**
     * 断言 `/pgc/player/web/v2/playurl` 被调用的次数。
     *
     * 12 个形参都给了匹配器：只写一部分的话，其余形参按默认值（null）去匹配，`exactly = 0` 会空转成立。
     */
    private fun verifyPgcPlayUrlCalls(times: Int) {
        coVerify(exactly = times) { anyPgcPlayUrlCall() }
    }

    /** 给首条视频流加上 Widevine PSSH，模拟服务端下发的加密流。 */
    private fun PlayUrlV2Data.withWidevinePssh(): PlayUrlV2Data =
        copy(
            videoInfo =
                videoInfo.copy(
                    dash =
                        requireNotNull(videoInfo.dash).let { dash ->
                            dash.copy(video = dash.video.map { it.copy(widevinePssh = "AAAAT3Bzc2g") })
                        },
                ),
        )

    /** App 接口的 PlayView 响应：一条 [qn] 档的 AVC 视频流加一条伴音流。 */
    private fun appReply(
        qn: Int,
        drm: Boolean = true,
    ): PlayViewReply =
        playViewReply {
            videoInfo =
                videoInfo {
                    streamList +=
                        stream {
                            info = streamInfo { quality = qn }
                            dashVideo =
                                dashVideo {
                                    baseUrl = "https://app.example.com/video-$qn.m4s"
                                    bandwidth = 1_000_000
                                    codecid = 7
                                    width = 1280
                                    height = 720
                                    frameRate = "25"
                                }
                        }
                    dashAudio +=
                        dashItem {
                            id = 30280
                            baseUrl = "https://app.example.com/audio.m4s"
                            bandwidth = 100_000
                        }
                }
            business = playViewBusinessInfo { isDrm = drm }
        }

    /**
     * 番剧接口（gRPC `PlayView`）的应答：`video_info.quality` 报 [topQuality]，下发 720P / 480P / 360P 的
     * AVC 流；[withRemaster] 为 true 时多一条修复流。
     */
    private fun pgcReply(
        topQuality: Int,
        withRemaster: Boolean = false,
        drm: Boolean = false,
    ): PlayViewReply =
        playViewReply {
            videoInfo =
                videoInfo {
                    quality = topQuality
                    (if (withRemaster) listOf(100, 64, 32, 16) else listOf(64, 32, 16)).forEach { q ->
                        streamList +=
                            stream {
                                info = streamInfo { quality = q }
                                dashVideo =
                                    dashVideo {
                                        baseUrl =
                                            "https://cdn.test/pgc/" + (if (q == 100) "remaster" else "video-$q") +
                                            ".m4s"
                                        bandwidth = 1_000_000
                                        codecid = 7
                                        width = 1280
                                        height = 720
                                        frameRate = "30"
                                    }
                            }
                    }
                    dashAudio +=
                        dashItem {
                            id = 30280
                            baseUrl = "https://cdn.test/pgc/audio.m4s"
                            bandwidth = 500_000
                        }
                }
            business =
                playViewBusinessInfo {
                    isPreview = false
                    isDrm = drm
                }
        }

    /** 番剧接口下发的三条普通流的地址。 */
    private val pgcVideoUrls =
        listOf(
            "https://cdn.test/pgc/video-64.m4s",
            "https://cdn.test/pgc/video-32.m4s",
            "https://cdn.test/pgc/video-16.m4s",
        )

    /**
     * 普通视频接口（gRPC `PlayViewUnite`）对番剧分集的应答，按实测的行为构造：
     * 修复流在 AVC 的请求里是 AVC、在 HEVC 和 AV1 的请求里是 HEVC；普通流是请求的那一种编码。
     */
    private fun uniteReply(
        codec: SharedCodeType,
        remasterUrl: String =
            "https://cdn.test/remaster-" +
                (if (codec == SharedCodeType.CODE264) "avc" else "hevc") +
                ".m4s",
    ): PlayViewUniteReply {
        val regularCodec =
            when (codec) {
                SharedCodeType.CODE264 -> 7
                SharedCodeType.CODE265 -> 12
                SharedCodeType.CODEAV1 -> 13
                else -> 0
            }
        return playViewUniteReply {
            vodInfo =
                sharedVodInfo {
                    streamList +=
                        sharedStream {
                            streamInfo = sharedStreamInfo { quality = 100 }
                            dashVideo =
                                sharedDashVideo {
                                    baseUrl = remasterUrl
                                    bandwidth = 900_000
                                    codecid = if (codec == SharedCodeType.CODE264) 7 else 12
                                    width = 720
                                    height = 576
                                }
                        }
                    streamList +=
                        sharedStream {
                            streamInfo = sharedStreamInfo { quality = 64 }
                            dashVideo =
                                sharedDashVideo {
                                    baseUrl = "https://cdn.test/unite/video-$regularCodec.m4s"
                                    bandwidth = 800_000
                                    codecid = regularCodec
                                    width = 1280
                                    height = 720
                                }
                        }
                    dashAudio +=
                        sharedDashItem {
                            id = 30280
                            baseUrl = "https://cdn.test/unite/audio.m4s"
                            bandwidth = 500_000
                        }
                }
        }
    }

    /** 普通视频接口只给试看流（`segmentVideo`）时的应答：不是 DASH，不能当修复流用。 */
    private fun unitePreviewReply(): PlayViewUniteReply =
        playViewUniteReply {
            vodInfo =
                sharedVodInfo {
                    streamList +=
                        sharedStream {
                            streamInfo = sharedStreamInfo { quality = 100 }
                            segmentVideo =
                                sharedSegmentVideo {
                                    segment +=
                                        sharedResponseUrl {
                                            url = "https://cdn.test/unite/preview.mp4"
                                            backupUrl += "https://cdn.test/unite/preview-backup.mp4"
                                        }
                                }
                        }
                }
        }

    /** 修复流一览：「编码:地址的主机之后那段」，用来同时核对编码和地址。 */
    private fun PlayData.remasters(): List<String> =
        remasterVideos.map { "${it.codecId}:${it.baseUrl.removePrefix("https://cdn.test/")}" }

    /** 进程内的 PGC PlayView 假服务：记录收到的请求，每次都返回同一个响应。 */
    private class FakePgcPlayUrlServer(
        private val reply: PlayViewReply,
    ) : PlayURLGrpcKt.PlayURLCoroutineImplBase() {
        val requests = CopyOnWriteArrayList<PlayViewReq>()

        override suspend fun playView(request: PlayViewReq): PlayViewReply {
            requests += request
            return reply
        }
    }

    /** 进程内的 PlayViewUnite 假服务：记录收到的请求，按请求的编码给出应答。 */
    private class FakePlayerServer(
        private val respond: suspend (PlayViewUniteReq) -> PlayViewUniteReply,
    ) : PlayerGrpcKt.PlayerCoroutineImplBase() {
        val requests = CopyOnWriteArrayList<PlayViewUniteReq>()

        override suspend fun playViewUnite(request: PlayViewUniteReq): PlayViewUniteReply {
            requests += request
            return respond(request)
        }
    }

    /** 起一个进程内的 gRPC 假服务，并把仓库的 gRPC channel 指向它。 */
    private fun withFakeGrpcServer(
        vararg services: BindableService,
        block: suspend (ChannelRepository) -> Unit,
    ): TestResult =
        runTest {
            val serverName = "play-url-${System.nanoTime()}"
            val server =
                InProcessServerBuilder
                    .forName(serverName)
                    .directExecutor()
                    .apply { services.forEach { addService(it) } }
                    .build()
                    .start()
            val channel = InProcessChannelBuilder.forName(serverName).directExecutor().build()
            try {
                val channelRepository = mockk<ChannelRepository>()
                every { channelRepository.requireDefaultChannel() } returns channel
                block(channelRepository)
            } finally {
                channel.shutdownNow()
                server.shutdownNow()
            }
        }

    /** 只起番剧 PlayView 假服务，并把仓库的 gRPC channel 指向它。 */
    private fun withFakePgcServer(
        reply: PlayViewReply,
        block: suspend (ChannelRepository, FakePgcPlayUrlServer) -> Unit,
    ): TestResult {
        val service = FakePgcPlayUrlServer(reply)
        return withFakeGrpcServer(service) { channelRepository -> block(channelRepository, service) }
    }

    /** 只起普通视频 PlayViewUnite 假服务，并把仓库的 gRPC channel 指向它。 */
    private fun withFakePlayerServer(
        respond: suspend (PlayViewUniteReq) -> PlayViewUniteReply,
        block: suspend (ChannelRepository, FakePlayerServer) -> Unit,
    ): TestResult {
        val service = FakePlayerServer(respond)
        return withFakeGrpcServer(service) { channelRepository -> block(channelRepository, service) }
    }

    /** 番剧 PlayView 与普通视频 PlayViewUnite 两个假服务一起起，并把仓库的 gRPC channel 指向它们。 */
    private fun withFakePlayServers(
        pgcPlayViewReply: PlayViewReply,
        respond: suspend (PlayViewUniteReq) -> PlayViewUniteReply,
        block: suspend (ChannelRepository, FakePgcPlayUrlServer, FakePlayerServer) -> Unit,
    ): TestResult {
        val pgcServer = FakePgcPlayUrlServer(pgcPlayViewReply)
        val uniteServer = FakePlayerServer(respond)
        return withFakeGrpcServer(pgcServer, uniteServer) { channelRepository ->
            block(channelRepository, pgcServer, uniteServer)
        }
    }

    /** 用 App 接口取一次番剧播放数据，并请求智能修复流。 */
    private suspend fun requestPgcRemaster(channelRepository: ChannelRepository): PlayData =
        appRepository(channelRepository).getPgcPlayData(
            aid = AID,
            cid = CID,
            epid = EPID,
            preferApiType = ApiType.App,
            requestRemaster = true,
        )

    /** 对 `/pgc/player/web/v2/playurl` 的一次调用，除 `fnval` 外的实参全部匹配任意值。 */
    private suspend fun MockKMatcherScope.pgcPlayUrlCallWithFnval(fnval: Int): BiliResponse<PlayUrlV2Data> =
        BiliHttpApi.getPgcVideoPlayUrlV2(
            any(),
            any(),
            any(),
            any(),
            any(),
            eq(fnval),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
        )
}
