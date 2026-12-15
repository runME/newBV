package dev.frost819.newbv.bilisubtitle

import dev.frost819.newbv.bilisubtitle.entity.BiliSubtitle
import dev.frost819.newbv.bilisubtitle.entity.SubtitleItem
import dev.frost819.newbv.bilisubtitle.entity.Timestamp
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

object SubtitleParser {
    /**
     * SRT 时间轴行：`时:分:秒[,.]毫秒 --> 时:分:秒[,.]毫秒`。
     *
     * 小时最多 3 位，毫秒 1–3 位；用来在文件里定位每条字幕的起点，也是跳过序号行 / 垃圾行的依据。
     */
    private val SRT_TIME_LINE =
        Regex("""^(\d{1,3}:\d{2}:\d{2}[,.]\d{1,3})\s*-->\s*(\d{1,3}:\d{2}:\d{2}[,.]\d{1,3})$""")

    /**
     * 解析 B 站 bcc 字幕 JSON。
     *
     * 不是合法 JSON、结构不对、`body` 里的时间不是数字，一律返回解析到的部分或空列表，不抛异常：
     * 字幕是锦上添花的东西，坏文件不能把播放器带崩。
     */
    fun fromBccString(bcc: String): List<SubtitleItem> {
        val result = mutableListOf<SubtitleItem>()
        val bccResult =
            runCatching {
                Json.decodeFromString<BiliSubtitle>(bcc)
            }.getOrNull()
        bccResult?.body?.forEach { bccItem ->
            result.add(
                SubtitleItem(
                    from = Timestamp.fromBccString(bccItem.from),
                    to = Timestamp.fromBccString(bccItem.to),
                    content = bccItem.content,
                ),
            )
        }
        return result
    }

    /**
     * 解析 SRT 字幕。
     *
     * 以时间轴行为锚点：之前的一行当序号忽略，之后的非空行都是正文，直到空行或下一条时间轴。
     * 没有时间轴行、时间格式不对、正文缺失的条目直接跳过，不抛异常——用户从网上下载的 SRT
     * 缺行少尾、用 `.` 分隔毫秒、CRLF 换行、最后一行没有空行的都有（fuzz 用例见 `SubtitleFuzzTest`）。
     */
    fun fromSrtString(srt: String): List<SubtitleItem> {
        val lines = srt.lines()
        val result = mutableListOf<SubtitleItem>()
        var position = 0
        while (position < lines.size) {
            val match = SRT_TIME_LINE.matchEntire(lines[position].trim())
            if (match == null) {
                position++
                continue
            }
            // 正则保证了四段都是数字；Timestamp.fromSrtString 只认逗号分隔的毫秒
            val from = Timestamp.fromSrtString(match.groupValues[1].replace('.', ','))
            val to = Timestamp.fromSrtString(match.groupValues[2].replace('.', ','))
            position++

            // 空行才是分隔；只有空白的行照样是正文（有些字幕用它占位），原样保留
            val content = StringBuilder()
            while (position < lines.size && lines[position].isNotEmpty() && !isTimeLine(lines[position])) {
                if (content.isNotEmpty()) content.append('\n')
                content.append(lines[position])
                position++
            }
            result.add(SubtitleItem(from = from, to = to, content = content.toString()))
        }
        return result
    }

    private fun isTimeLine(line: String): Boolean = SRT_TIME_LINE.matches(line.trim())
}
