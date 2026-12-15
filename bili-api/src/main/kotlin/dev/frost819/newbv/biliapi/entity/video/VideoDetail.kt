package dev.frost819.newbv.biliapi.entity.video

import bilibili.app.view.v1.ActivitySeason
import bilibili.app.view.v1.ReqUser
import bilibili.app.view.v1.ViewReply
import bilibili.app.view.v1.ugcSeasonOrNull
import dev.frost819.newbv.biliapi.entity.user.Author
import dev.frost819.newbv.biliapi.entity.video.season.UgcSeason
import dev.frost819.newbv.biliapi.http.entity.video.VideoStat
import java.util.Date

data class VideoDetail(
    val bvid: String,
    val aid: Long,
    val cid: Long,
    val cover: String,
    val title: String,
    val publishDate: Date,
    val description: String,
    val stat: Stat,
    val author: Author,
    val pages: List<VideoPage>,
    val ugcSeason: UgcSeason?,
    val relatedVideos: List<RelatedVideo>,
    val redirectToEp: Boolean,
    val epid: Int?,
    val argueTip: String?,
    val tags: List<Tag>,
    val userActions: UserActions,
    val history: History,
    val playerIcon: PlayerIcon? = null,
    val isUpowerExclusive: Boolean = false,
    /**
     * `redirect_url` 是否指向番剧播放页，即这个稿件本身是某部番剧的一集。
     *
     * 与 [redirectToEp] 的区别：课程（`cheese/play/ep…`）同样带分集 ID，但不算番剧。
     */
    val redirectsToBangumi: Boolean = false,
    /**
     * 视频分段看点（章节）。
     *
     * 只有 Web 接口 `/x/player/wbi/v2` 下发（[VideoDetailRepository.getVideoDetail] 的 Web 分支填入），
     * App gRPC 的 `ViewReply` 不带这个字段，走 App 接口时为空列表。
     */
    val viewPoints: List<VideoViewPoint> = emptyList(),
) {
    companion object {
        /**
         * 把 App 接口的视频详情响应转成 [VideoDetail]。
         *
         * 稿件本身是番剧的一集时，响应里带 `activity_season`，稿件信息以它为准；其余情况取顶层的字段。
         * 相关视频和标签两种情况下都在顶层。
         */
        fun fromViewReply(viewReply: ViewReply): VideoDetail {
            val season: ActivitySeason? = viewReply.takeIf { it.hasActivitySeason() }?.activitySeason
            val arc = season?.arc ?: viewReply.arc
            val redirect = RedirectTarget(arc.redirectUrl)
            return VideoDetail(
                bvid = season?.bvid ?: viewReply.bvid,
                aid = arc.aid,
                cid = arc.firstCid,
                cover = arc.pic,
                title = arc.title,
                publishDate = Date(arc.pubdate * 1000L),
                description = arc.desc,
                stat = Stat.fromStat(arc.stat),
                author = Author.fromAuthor(arc.author),
                pages = (season?.pagesList ?: viewReply.pagesList).map { VideoPage.fromViewPage(it) },
                ugcSeason =
                    (season?.ugcSeasonOrNull ?: viewReply.ugcSeasonOrNull)?.let {
                        UgcSeason.fromUgcSeason(it)
                    },
                relatedVideos = viewReply.relatesList.map { RelatedVideo.fromRelate(it) },
                redirectToEp = redirect.hasEpisode,
                epid = redirect.episodeId,
                argueTip = (season?.argueMsg ?: viewReply.argueMsg).takeIf { it.isNotEmpty() },
                tags = viewReply.tagList.map { Tag.fromTag(it) },
                userActions = UserActions.fromReqUser(season?.reqUser ?: viewReply.reqUser),
                history = History.fromHistory(season?.history ?: viewReply.history),
                playerIcon =
                    (season?.playerIcon ?: viewReply.playerIcon)?.let {
                        PlayerIcon.fromPlayerIcon(it)
                    },
                redirectsToBangumi = redirect.isBangumi,
            )
        }

        /** 把 Web 接口的视频详情响应转成 [VideoDetail]。 */
        fun fromVideoDetail(videoDetail: dev.frost819.newbv.biliapi.http.entity.video.VideoDetail): VideoDetail {
            val view = videoDetail.view
            val redirect = RedirectTarget(view.redirectUrl)
            return VideoDetail(
                bvid = view.bvid,
                aid = view.aid,
                cid = view.cid,
                cover = view.pic,
                title = view.title,
                publishDate = Date(view.pubdate * 1000L),
                description = view.desc,
                stat = Stat.fromVideoStat(view.stat),
                author = Author.fromVideoOwner(view.owner),
                pages = view.pages.map { VideoPage.fromVideoPage(it) },
                ugcSeason = view.ugcSeason?.let { UgcSeason.fromUgcSeason(it) },
                relatedVideos = videoDetail.related?.map { RelatedVideo.fromRelate(it) } ?: emptyList(),
                redirectToEp = redirect.hasEpisode,
                epid = redirect.episodeId,
                argueTip = view.stat.argueMsg.takeIf { it.isNotEmpty() },
                tags = videoDetail.tags.map { Tag.fromTag(it) },
                userActions = UserActions(),
                history = History(0, 0),
                playerIcon = null,
                isUpowerExclusive = view.isUpowerExclusive ?: false,
                redirectsToBangumi = redirect.isBangumi,
            )
        }
    }

    data class Stat(
        val view: Int,
        val danmaku: Int,
        val reply: Int,
        val favorite: Int,
        val coin: Int,
        val share: Int,
        val like: Int,
        val historyRank: Int,
    ) {
        companion object {
            fun fromStat(stat: bilibili.app.archive.v1.Stat) =
                Stat(
                    view = stat.view,
                    danmaku = stat.danmaku,
                    reply = stat.reply,
                    favorite = stat.fav,
                    coin = stat.coin,
                    share = stat.share,
                    like = stat.like,
                    historyRank = stat.hisRank,
                )

            fun fromVideoStat(videoStat: VideoStat) =
                Stat(
                    view = videoStat.view,
                    danmaku = videoStat.danmaku,
                    reply = videoStat.reply,
                    favorite = videoStat.favorite,
                    coin = videoStat.coin,
                    share = videoStat.share,
                    like = videoStat.like,
                    historyRank = videoStat.hisRank,
                )
        }
    }

    data class History(
        val progress: Int,
        val lastPlayedCid: Long,
    ) {
        companion object {
            fun fromHistory(history: bilibili.app.view.v1.History) =
                History(
                    progress = history.progress.toInt(),
                    lastPlayedCid = history.cid,
                )
        }
    }

    data class PlayerIcon(
        val idle: String,
        val moving: String,
    ) {
        companion object {
            fun fromPlayerIcon(playerIcon: dev.frost819.newbv.biliapi.http.entity.video.VideoMoreInfo.PlayerIcon?) =
                playerIcon?.let {
                    PlayerIcon(
                        idle = playerIcon.url2,
                        moving = playerIcon.url1,
                    )
                }

            fun fromPlayerIcon(playerIcon: bilibili.app.view.v1.PlayerIcon) =
                PlayerIcon(
                    idle = playerIcon.url2,
                    moving = playerIcon.url1,
                )

            fun fromPlayerIcon(playerIcon: dev.frost819.newbv.biliapi.http.entity.season.AppSeasonData.PlayerIcon?) =
                playerIcon?.let {
                    PlayerIcon(
                        idle = playerIcon.url2 ?: return@let null,
                        moving = playerIcon.url1 ?: return@let null,
                    )
                }
        }
    }
}

/**
 * 稿件详情里 `redirect_url` 的去向：番剧或课程的分集会重定向到各自的播放页。
 *
 * @property hasEpisode 地址里带分集，对应 [VideoDetail.redirectToEp]
 * @property episodeId 地址里的分集 ID，对应 [VideoDetail.epid]；取不到时为 null
 * @property isBangumi 地址指向番剧播放页，对应 [VideoDetail.redirectsToBangumi]
 */
private class RedirectTarget(
    url: String?,
) {
    val hasEpisode = url?.contains("ep") == true
    val episodeId = url?.split("ep", "?")?.getOrNull(1)?.toIntOrNull()

    /** 只认 `/bangumi/play/`：课程同样带分集 ID，但番剧详情页打不开它。 */
    val isBangumi = url?.contains("/bangumi/play/") == true
}

data class UserActions(
    val like: Boolean = false,
    val favorite: Boolean = false,
    val coin: Boolean = false,
    val dislike: Boolean = false,
) {
    companion object {
        fun fromReqUser(reqUser: ReqUser): UserActions =
            UserActions(
                like = reqUser.like == 1,
                favorite = reqUser.favorite == 1,
                coin = reqUser.coin == 1,
                dislike = reqUser.dislike == 1,
            )
    }
}
