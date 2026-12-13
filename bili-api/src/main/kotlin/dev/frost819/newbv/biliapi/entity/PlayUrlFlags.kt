package dev.frost819.newbv.biliapi.entity

/**
 * playurl 接口的 `fnval`（视频流格式标识）位常量，以及「智能修复」流的标识。
 *
 * `fnval` 是二进制属性位，用 OR 组合。各比特含义见 bilibili-API-collect 的
 * `video/videostream_url.md` 与 `bangumi/videostream_url.md`。
 */
object PlayUrlFlags {
    /** 全部可用 DASH 流：DASH(16) | HDR(64) | 4K(128) | 杜比音频(256) | 杜比视界(512) | 8K(1024) | AV1(2048)。 */
    const val FNVAL_ALL_DASH = 4048

    /**
     * 请求智能修复流的标志位。
     *
     * 文档里写作 `fnval & 12240`，即 DASH 位与这一位同时置位（[FNVAL_ALL_DASH] | [FNVAL_REMASTER]）。
     * 只有番剧接口（Web 的 `/pgc/player/web/v2/playurl`）认这一位：带上之后才下发修复流，未登录的
     * 请求带上它也返回 `code=0`，`accept_quality` 里也有 [REMASTER_QUALITY]，只是不给流。普通视频
     * 接口（Web 的 `/x/player/playurl`）不认：带上它一律返回 `-400`，未登录和已登录的大会员账号
     * 都一样。App 接口（gRPC）不需要它。以上为 2026-12-13 实测。
     *
     * 所以不能并进默认请求，由 `VideoPlayRepository` 只在番剧取流、已登录时携带。
     */
    const val FNVAL_REMASTER = 8192

    /** 全部 DASH 流 + 智能修复。 */
    const val FNVAL_ALL_DASH_WITH_REMASTER = FNVAL_ALL_DASH or FNVAL_REMASTER

    /**
     * 向服务端声明本端的 DRM 技术类型：Widevine。
     *
     * 番剧请求的 `drm_tech_type`。DRM 番剧（响应里的 `is_drm`）不声明时，服务端只下发到 720P 的
     * 明文流，大会员也一样。`/pgc/player/web/v2/playurl` 带上这个声明后，清晰度放行到
     * 1080P 高码率、HDR 真彩，下发的仍是明文流（init 段是普通的 `avc1` / `hvc1` / `mp4a`，
     * 没有 `pssh`、`tenc` 盒），本端不需要 DRM 能力。对非 DRM 番剧没有影响：带与不带，
     * 流列表逐项相同（2026-12 实测）。
     *
     * 只适用于上述旧端点。网页端的新端点 `/ogv/player/playview` 带上它返回的是真正加密的
     * Widevine 流，本端播放不了，不要换过去。
     */
    const val DRM_TECH_TYPE_WIDEVINE = 2

    /**
     * 智能修复流的清晰度 ID（qn）。
     *
     * 服务端把修复后的画面转码成一个独立清晰度，与普通流一起出现在 `dash.video` 里，
     * 以 `id` 区分。它不是 [Resolution] 意义上的分辨率：同一个 ID 只表示「这条流经过修复」。
     */
    const val REMASTER_QUALITY = 100

    /** 智能修复流在界面上的显示名称。 */
    const val REMASTER_LABEL = "智能修复"

    /** HDR 真彩的清晰度 ID（qn）。 */
    const val HDR_QUALITY = 125

    /** 杜比视界的清晰度 ID（qn）。 */
    const val DOLBY_VISION_QUALITY = 126

    /**
     * HDR 档的清晰度 ID：HDR 真彩与杜比视界。
     *
     * 两者都是 HDR，选流与界面按同一条「HDR 画质」开关处理（[PlayData.withoutHdr]）。
     * 8K（qn=127）不在此列：qn 只标分辨率，是不是 HDR 看内容。
     */
    val HDR_QUALITIES: Set<Int> = setOf(HDR_QUALITY, DOLBY_VISION_QUALITY)
}
