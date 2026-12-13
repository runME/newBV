package dev.frost819.newbv.player

import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 将毫秒时间戳格式化为 mm:ss 字符串。
 *
 * 固定使用 [Locale.ROOT]，避免默认区域输出非 ASCII 数字。
 *
 * @return 格式化后的时间字符串，负值返回 "..."
 */
fun Long.formatMinSec(): String =
    if (this < 0L) {
        "..."
    } else {
        String.format(
            Locale.ROOT,
            "%02d:%02d",
            TimeUnit.MILLISECONDS.toMinutes(this),
            TimeUnit.MILLISECONDS.toSeconds(this) -
                TimeUnit.MINUTES.toSeconds(
                    TimeUnit.MILLISECONDS.toMinutes(this),
                ),
        )
    }

/**
 * 将码率（bps）格式化为 kbps 文本。
 *
 * [androidx.media3.common.Format.bitrate] 的单位是 bps，直接当作 kbps 展示会大 1000 倍；
 * [androidx.media3.common.Format.NO_VALUE]（-1）与 0 均表示无法获取，统一显示「未知」。
 *
 * @return 形如 `192 kbps` 的文本；码率未知时返回「未知」
 */
fun Int.formatBitrateKbps(): String =
    if (this <= 0) {
        "未知"
    } else {
        "${this / 1000} kbps"
    }

/**
 * 将吞吐（字节 / 秒）格式化为带单位的文本。
 *
 * 换算按 1024 进制，与系统工具显示文件大小的习惯一致；1 MB/s 以内不带小数，
 * 以上的保留一位——调试面板上要的是量级，不是精确到个位数的数字。
 *
 * @return 形如 `356 KB/s`、`1.2 MB/s` 的文本；没有流量时返回 `0 KB/s`
 */
fun Long.formatBytesPerSecond(): String {
    val kibPerSecond = this / 1024.0
    if (kibPerSecond < 1024) {
        return String.format(Locale.ROOT, "%.0f KB/s", kibPerSecond)
    }
    return String.format(Locale.ROOT, "%.1f MB/s", kibPerSecond / 1024)
}
