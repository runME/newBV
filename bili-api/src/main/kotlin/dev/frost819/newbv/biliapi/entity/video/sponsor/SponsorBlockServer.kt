package dev.frost819.newbv.biliapi.entity.video.sponsor

/**
 * 空降助手的社区节点。
 *
 * 原项目（BilibiliSponsorBlock）2026-12-04 因合规通知停运，官方服务端已经关闭，作者也清空了源码。
 * 之后社区自己架了几个节点，接口和响应格式与原来相同。这里只读：查询当前视频的分段，
 * 不提交、不投票、不上报观看数。
 *
 * @property code 持久化用的编号。已发布的编号不要改、不要复用，用户存的偏好靠它还原
 * @property baseUrl 接口前缀，不带末尾的斜杠
 */
enum class SponsorBlockServer(
    val code: Int,
    val baseUrl: String,
) {
    /** 社区节点，默认。 */
    Primary(0, "https://bsb.prts.cc/api"),

    /** 另一个社区节点，默认节点连不上时换它试试。 */
    Backup(1, "https://bsb.mugendaimewtype.com/api"),
    ;

    companion object {
        /** 从持久化的编号还原；不认识的编号回到 [Primary]。 */
        fun fromCode(code: Int): SponsorBlockServer = entries.firstOrNull { it.code == code } ?: Primary
    }
}
