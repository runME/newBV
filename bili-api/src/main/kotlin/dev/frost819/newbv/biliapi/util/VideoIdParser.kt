package dev.frost819.newbv.biliapi.util

/**
 * 从用户输入中识别视频 ID（BV 号 / AV 号 / 视频链接）。
 *
 * 用于搜索框的「按 ID 直达」：用户直接输入或粘贴 BV 号、AV 号或视频链接时跳过搜索，
 * 直接打开对应视频。
 *
 * 识别规则尽量宽松但避免误判——普通搜索词（如 "BV"、"av 画质"、纯数字）不会被当作视频 ID，
 * 以免把想搜索内容的用户送去错误的视频。
 *
 * 前缀不区分大小写：遥控器上打大写字母要按上档键，照着输入 `bv17x411w7KC` 是常事，认不出来就会
 * 掉进普通搜索。BV 号的正文仍然区分大小写（正文本身就是大小写敏感的编码）。解析结果统一成
 * 大写前缀，调用方拿到的始终是规范形式。
 */
object VideoIdParser {
    /** BV 号正文使用的字符集（Base58，不含 0、O、I、l 等易混字符）。 */
    private const val BVID_BODY_ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"

    /** 链接形式：`https://www.bilibili.com/video/BV1xx411c7mD`（允许带参数与 `?p=`）。 */
    private val linkBvidRegex = Regex("""bilibili\.com/video/([bB][vV][0-9A-Za-z]{10})""")

    /** 纯 BV 号：`BV17x411w7KC`，前缀大小写不限，正文固定 10 位。 */
    private val bvidRegex = Regex("""^[bB][vV][0-9A-Za-z]{10}$""")

    /** 链接形式：`https://www.bilibili.com/video/av170001`。 */
    private val linkAvRegex = Regex("""bilibili\.com/video/av(\d+)""", RegexOption.IGNORE_CASE)

    /** 纯 AV 号：`av170001` 或 `AV170001`，不匹配裸数字（裸数字更可能是想搜关键词）。 */
    private val avRegex = Regex("""^[aA][vV](\d+)$""")

    /**
     * 解析用户输入为 BV 号。
     *
     * 支持纯 BV 号、纯 AV 号与 B 站视频链接（链接里的 `?p=` 等参数会被忽略，打开的是第一个分 P）。
     * 输入不是视频 ID 时返回 null，调用方应回退到普通搜索。
     *
     * @param input 用户输入的搜索关键词，首尾空白会被忽略
     * @return 规范化后的 BV 号（AV 号会换算成 BV 号），无法识别时返回 null
     */
    fun parseBvid(input: String): String? {
        val text = input.trim()
        if (text.isEmpty()) return null

        // 链接优先：避免链接里的其它部分干扰纯 ID 匹配
        linkBvidRegex.find(text)?.let { return validBvidOrNull(it.groupValues[1]) }
        linkAvRegex.find(text)?.let { return avToBvidOrNull(it.groupValues[1]) }

        if (bvidRegex.matches(text)) return validBvidOrNull(text)
        avRegex.matchEntire(text)?.let { return avToBvidOrNull(it.groupValues[1]) }

        return null
    }

    /**
     * 判断输入是否为视频 ID。
     *
     * @param input 用户输入的搜索关键词
     */
    fun isVideoId(input: String): Boolean = parseBvid(input) != null

    /**
     * 校验 BV 号的字符集，不合法时返回 null。
     *
     * BV 号的正文只使用 Base58 字符集。[AvBvConverter.bv2av] 遇到字符集之外的字符会算出一个
     * 毫无意义的 AV 号，把 `BV10x411w7KC`（含易混字符 0）这类手误送去错误的视频，
     * 所以换算之前先逐字符确认。
     *
     * @param bvid 格式已符合 BV 号规则的字符串
     */
    private fun validBvidOrNull(bvid: String): String? {
        // 去掉前缀后的正文逐个校验
        val valid = bvid.substring(2).all { it in BVID_BODY_ALPHABET }
        // 前缀统一成大写：正文原样保留
        return if (valid) "BV" + bvid.substring(2) else null
    }

    /**
     * AV 号转 BV 号。
     *
     * 超出 AV 号取值范围（大于 0、小于 2^51）时返回 null，避免超大数字触发 [AvBvConverter] 里的非法运算。
     *
     * @param digit AV 号数字部分
     */
    private fun avToBvidOrNull(digit: String): String? {
        val aid = digit.toLongOrNull() ?: return null
        if (aid <= 0L || aid >= (1L shl 51)) return null
        return AvBvConverter.av2bv(aid)
    }
}
