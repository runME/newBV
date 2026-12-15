package dev.frost819.newbv.bilisubtitle.entity

data class Timestamp(
    val hours: Int,
    val minutes: Int,
    val seconds: Int,
    val milliSeconds: Int,
    var totalMills: Long = 0,
) {
    companion object {
        fun fromSrtString(srtTime: String): Timestamp {
            val parts = srtTime.split(":", ",")
            return Timestamp(
                hours = parts[0].toInt(),
                minutes = parts[1].toInt(),
                seconds = parts[2].toInt(),
                milliSeconds = parts[3].toInt(),
            )
        }

        fun fromBccString(bccTime: Float): Timestamp {
            val mils = (bccTime * 1000).toInt()
            val hours = mils / (1000 * 60 * 60)
            val minutes = (mils % (1000 * 60 * 60)) / (1000 * 60)
            val seconds = (mils % (1000 * 60)) / (1000)
            val milliSeconds = mils % 1000
            return Timestamp(hours, minutes, seconds, milliSeconds)
        }
    }

    init {
        totalMills = hours * 60 * 60 * 1000L + minutes * 60 * 1000L + seconds * 1000L + milliSeconds
    }

    fun getBccTime(): Float = hours * 60 * 60 + minutes * 60 + seconds + milliSeconds / 1000f

    fun getSrtTime(): String {
        // 不用 String.format：%02d 会跟着系统语言走（阿拉伯语区域会输出阿拉伯数字），
        // 毫秒也要在前面补零：以前写在末尾，33ms 变成 330ms（属性测试往返时抓到的）
        val h = hours.toString().padStart(2, '0')
        val m = minutes.toString().padStart(2, '0')
        val s = seconds.toString().padStart(2, '0')
        val ms = milliSeconds.toString().padStart(3, '0')
        return "$h:$m:$s,$ms"
    }
}
