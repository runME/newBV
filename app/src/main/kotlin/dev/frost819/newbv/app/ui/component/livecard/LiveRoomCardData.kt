package dev.frost819.newbv.app.ui.component.livecard

import java.util.Locale

/**
 * 直播卡片数据。
 *
 * 用于 [dev.frost819.newbv.app.ui.component.livecard.LiveRoomCard] 的展示数据。
 *
 * @property roomId 直播间 ID。
 * @property title 直播间标题。
 * @property uname 主播名称。
 * @property uid 主播 UID。
 * @property cover 封面 URL。
 * @property face 主播头像 URL。
 * @property areaV2Name 子分区名。
 * @property areaV2ParentName 父分区名。
 * @property onlineString 已格式化的人气字符串（如 "1.2万"）。
 * @property watchedString 已格式化的看过人数字符串。
 */
data class LiveRoomCardData(
    val roomId: Long,
    val title: String,
    val uname: String,
    val uid: Long,
    val cover: String,
    val face: String,
    val areaV2Name: String,
    val areaV2ParentName: String,
    val onlineString: String,
    val watchedString: String,
)

/**
 * 格式化人气值。
 *
 * 万 / 亿以上的数值保留一位小数，固定使用 [Locale.US]：默认区域可能输出非 ASCII 数字与小数点。
 *
 * @param online 人气值。
 * @return 形如 `"1.2万"`、`"3.4亿"` 的文案；不足一万时为原数值。
 */
fun formatOnlineCount(online: Int): String =
    when {
        online >= 10_000_000 -> String.format(Locale.US, "%.1f亿", online / 10_000_000.0)
        online >= 10_000 -> String.format(Locale.US, "%.1f万", online / 10_000.0)
        else -> online.toString()
    }
