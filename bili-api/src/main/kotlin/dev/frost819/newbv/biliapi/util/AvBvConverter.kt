package dev.frost819.newbv.biliapi.util

/**
 * AV 号与 BV 号互转。
 *
 * 算法与 B 站一致（新版 12 位 BV 号）。
 */
object AvBvConverter {
    /** BV 号格式：大写 `BV` 前缀加 10 位字母数字。 */
    private val BV_ID_PATTERN = Regex("^BV[0-9A-Za-z]{10}$")

    private val XOR_CODE = 23442827791579L.toBigInteger()
    private val MASK_CODE = 2251799813685247L.toBigInteger()
    private val MAX_AID = 1.toBigInteger() shl 51
    private val BASE = 58.toBigInteger()

    private const val DATA = "FcwAPNKTMug3GV5Lj7EJnHpWsx4tb8haYeviqBz6rkCy12mUSDQX9RdoZf"

    fun av2bv(aid: Long): String {
        val bytes = "BV1000000000".toCharArray()
        var bvIndex = bytes.size - 1
        var tmp = MAX_AID or aid.toBigInteger() xor XOR_CODE
        while (tmp > 0.toBigInteger()) {
            bytes[bvIndex] = DATA[(tmp % BASE).toInt()]
            tmp /= BASE
            bvIndex--
        }
        bytes.swap(3, 9)
        bytes.swap(4, 7)
        return String(bytes)
    }

    /**
     * 判断文本是否为 BV 号格式（`BV` 加 10 位字母数字）。
     *
     * 只校验格式，不校验对应的视频是否存在。
     *
     * @param text 待判断文本，首尾空白会被忽略
     */
    fun isBvId(text: String): Boolean = BV_ID_PATTERN.matches(text.trim())

    fun bv2av(bvid: String): Long {
        val bvidArr = bvid.toCharArray()
        bvidArr.swap(3, 9)
        bvidArr.swap(4, 7)
        val adjustedBvid = String(bvidArr, 3, bvidArr.size - 3)
        var tmp = 0.toBigInteger()
        for (c in adjustedBvid.toCharArray()) {
            tmp = tmp * BASE + DATA.indexOf(c).toBigInteger()
        }
        val xor = tmp and MASK_CODE xor XOR_CODE
        return xor.toLong()
    }

    private fun CharArray.swap(
        i: Int,
        j: Int,
    ) {
        this[i] = this[j].also { this[j] = this[i] }
    }
}
