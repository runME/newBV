package dev.frost819.newbv.biliapi.repositories

import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorBlockServer
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorCategory
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorSegment
import dev.frost819.newbv.biliapi.http.SponsorBlockHttpApi
import dev.frost819.newbv.biliapi.http.entity.sponsor.SponsorSegmentsParser

/**
 * 空降助手：向社区节点查询一个分 P 的可跳过分段。只读，不提交、不投票。
 *
 * 失败一律向上抛，这里不做兜底：播放器拿不到分段就是不跳，播放不受影响；
 * 但「没问成」和「问了、没有」在调用方的日志里要分得开，所以不把失败吞成空列表。
 */
class SponsorBlockRepository {
    /**
     * 查询一个分 P 的分段。
     *
     * @param bvid 视频 BV 号
     * @param cid 分 P 号
     * @param categories 要哪些类别；为空时不发请求，直接返回空列表
     * @param server 问哪个节点
     * @return 合格的分段，按起点升序；节点回答「没有」时为空列表
     * @throws dev.frost819.newbv.biliapi.http.SponsorBlockHttpException 节点返回了 200 / 404 之外的状态码
     * @throws java.io.IOException 网络错误
     * @throws kotlinx.coroutines.CancellationException 协程被取消时原样抛出
     */
    suspend fun getSkipSegments(
        bvid: String,
        cid: Long,
        categories: Collection<SponsorCategory>,
        server: SponsorBlockServer,
    ): List<SponsorSegment> {
        if (categories.isEmpty()) return emptyList()
        val body = SponsorBlockHttpApi.getSkipSegments(server = server, bvid = bvid, cid = cid, categories = categories)
        return if (body ==
            null
        ) {
            emptyList()
        } else {
            SponsorSegmentsParser.parse(body = body, cid = cid, categories = categories)
        }
    }
}
