package dev.frost819.newbv.app.entity.player

import dev.frost819.newbv.biliapi.entity.video.VideoPage
import dev.frost819.newbv.biliapi.entity.video.season.SeasonDetail

/**
 * 播放列表项。
 *
 * 表示播放器中可播放的视频条目，可以是 UGC 视频、合集分 P 或番剧分集。
 * 对于 UGC 合集，[ugcPages] 包含该视频的子分 P 列表。
 *
 * @property aid 视频 AV 号
 * @property cid 视频 CID
 * @property epid 番剧分集 ID，UGC 视频为 null
 * @property seasonId 番剧 season ID。只有整季分集列表里的项才带（番剧详情页填的、
 *   或播放器补全的，见 [toVideoListItems]），单独构造的番剧分集项与 UGC 视频为 null
 * @property title 视频标题
 * @property ugcPages UGC 合集内的分 P 列表，无分 P 时为 null
 * @property authorMid UP 主 MID，来源（如相关视频卡片）缺失时为 null，
 *   播放器加载视频详情后会以详情中的作者信息补全
 * @property authorName UP 主名称，来源缺失时为 null
 */
data class VideoListItem(
    val aid: Long,
    val cid: Long,
    val epid: Int? = null,
    val seasonId: Int? = null,
    val title: String,
    val ugcPages: List<VideoPage>? = null,
    val authorMid: Long? = null,
    val authorName: String? = null,
)

/**
 * 把番剧详情的正片与附加分集转成播放器的选集列表。
 *
 * 番剧详情页跳转播放器前填充列表，与播放器给番剧分集补整季分集
 * （[dev.frost819.newbv.app.data.VideoInfoRepository.getPgcEpisodes]）共用这一种转法，
 * 两处的列表内容保持一致。
 *
 * @receiver 番剧详情
 * @return 按详情中的顺序排列的分集，标题为分集的显示标题
 */
internal fun SeasonDetail.toVideoListItems(): List<VideoListItem> =
    allEpisodes
        .map { ep ->
            VideoListItem(
                aid = ep.aid,
                cid = ep.cid,
                epid = ep.epid,
                seasonId = seasonId,
                title = ep.displayTitle,
            )
        }.toList()
