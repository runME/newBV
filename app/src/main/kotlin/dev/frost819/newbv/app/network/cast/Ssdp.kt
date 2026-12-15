package dev.frost819.newbv.app.network.cast

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** SSDP 组播地址（发现请求与 NOTIFY 都发到这里）。 */
const val SSDP_HOST = "239.255.255.250"

/** SSDP 端口。 */
const val SSDP_PORT = 1900

/** 接收端 HTTP 端口：云视听小电视固定用 9958，手机端有的实现只认这个端口。 */
const val CAST_HTTP_PORT = 9958

/** SSDP / HTTP 响应里报的 UPnP 栈：与云视听一致，手机端据此把它当成 B 站自家设备。 */
const val CAST_SERVER_NAME = "Linux/3.0.0, UPnP/1.0, Platinum/1.0.5.13"

/** NVA 长连接建立（`SETUP /projection`）应答里的 User-Agent。 */
const val CAST_SETUP_USER_AGENT = "Linux/3.0.0 UPnP/1.0 Platinum/1.0.5.13"

/**
 * SSDP 报文。
 *
 * 只负责拼文本，不碰网络：发送与接收在 [SsdpResponder]。字段与云视听小电视抓包一致
 * （参考 ATV-Bilibili-demo 的 `BiliBiliUpnpDMR.swift`），手机端按这些字段决定投屏列表里显示什么、
 * 能不能投。
 *
 * 行尾一律 `\r\n`（UPnP 设备架构要求；手机端要与真正的 Platinum 栈互通，必须接受它）。
 */
object Ssdp {
    /** 设备描述里的设备类型，NOTIFY 的 NT / USN 用它。 */
    const val MEDIA_RENDERER_NT = "urn:schemas-upnp-org:device:MediaRenderer:1"

    /** 发现应答里的 USN：云视听的 UUID 前带固定前缀 `atvbilibili&`。 */
    private const val ROOTDEVICE_USN_PREFIX = "uuid:atvbilibili&"

    // 云视听报的固定值；手机端只做展示，不参与逻辑
    private const val BOOT_ID = 1669443520
    private const val CONFIG_ID = 10177363

    private const val CACHE_CONTROL = "max-age=30"

    /** 判断收到的数据报是不是 M-SEARCH（发现请求）。只认这一个关键字，与参考实现一致。 */
    fun isDiscover(datagram: String): Boolean = datagram.contains("ssdp:discover")

    /**
     * 对 M-SEARCH 的应答：告诉手机端设备描述在哪。
     *
     * @param ip 本机局域网 IPv4
     * @param httpPort 接收端 HTTP 端口
     * @param uuid 设备 UUID（由调用方持久化，重启后不变）
     * @param date HTTP 日期头，形如 `Tue, 14 Dec 2026 12:00:00 GMT`
     */
    fun discoverResponse(
        ip: String,
        httpPort: Int,
        uuid: String,
        date: String,
    ): String =
        httpMessage(
            statusLine = "HTTP/1.1 200 OK",
            headers =
                listOf(
                    "LOCATION" to "http://$ip:$httpPort/description.xml",
                    "CACHE-CONTROL" to CACHE_CONTROL,
                    "SERVER" to CAST_SERVER_NAME,
                    "EXT" to "",
                    "BOOTID.UPNP.ORG" to BOOT_ID.toString(),
                    "CONFIGID.UPNP.ORG" to CONFIG_ID.toString(),
                    "USN" to "$ROOTDEVICE_USN_PREFIX$uuid::upnp:rootdevice",
                    "ST" to "upnp:rootdevice",
                    "DATE" to date,
                ),
        )

    /**
     * 组播 NOTIFY（ssdp:alive）：手机端不用搜索也能定时发现设备。
     *
     * @param ip 本机局域网 IPv4
     * @param httpPort 接收端 HTTP 端口
     * @param uuid 设备 UUID
     */
    fun aliveNotify(
        ip: String,
        httpPort: Int,
        uuid: String,
    ): String =
        httpMessage(
            statusLine = "NOTIFY * HTTP/1.1",
            headers =
                listOf(
                    "HOST" to "$SSDP_HOST:$SSDP_PORT",
                    "LOCATION" to "http://$ip:$httpPort/description.xml",
                    "CACHE-CONTROL" to CACHE_CONTROL,
                    "SERVER" to CAST_SERVER_NAME,
                    "NTS" to "ssdp:alive",
                    "USN" to "uuid:$uuid::$MEDIA_RENDERER_NT",
                    "NT" to MEDIA_RENDERER_NT,
                ),
        )

    /** 当前时刻的 HTTP 日期头（GMT，`E, dd MMM yyyy HH:mm:ss 'GMT'`）。 */
    fun httpDate(now: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("E, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("GMT") }
            .format(Date(now))

    /** 起始行 + 头部 + 空行；值只有一端的头（`EXT:`）冒号后不带空格。 */
    private fun httpMessage(
        statusLine: String,
        headers: List<Pair<String, String>>,
    ): String =
        buildString {
            append(statusLine).append("\r\n")
            for ((name, value) in headers) {
                append(name).append(':')
                if (value.isNotEmpty()) append(' ').append(value)
                append("\r\n")
            }
            append("\r\n")
        }
}
