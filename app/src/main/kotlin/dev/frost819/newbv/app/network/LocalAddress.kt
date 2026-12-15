package dev.frost819.newbv.app.network

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import dev.frost819.newbv.core.log.Loggers
import java.net.Inet4Address
import java.net.NetworkInterface

private val logger = Loggers.get("LocalAddress")

/**
 * 设备在局域网里的 IPv4 地址，用来拼给手机扫的地址。
 *
 * 优先取系统当前活动网络的地址：电视可能同时存在有线、Wi-Fi、Wi-Fi Direct、VPN 等多个网卡，
 * [NetworkInterface] 的枚举顺序不可靠，取到其他网卡的地址会让手机访问不到。
 * 旧系统（API 21/22）没有 [ConnectivityManager.getLinkProperties]，回退到遍历网卡。
 *
 * @param context 任意 [Context]
 * @return IPv4 地址字符串，获取失败返回空字符串
 */
internal fun localIpv4Address(context: Context): String {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        val activeNetworkAddress =
            runCatching {
                val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val network = connectivityManager?.activeNetwork ?: return@runCatching null
                connectivityManager
                    ?.getLinkProperties(network)
                    ?.linkAddresses
                    ?.asSequence()
                    ?.map { it.address }
                    ?.filterIsInstance<Inet4Address>()
                    ?.firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                    ?.hostAddress
            }.getOrNull()

        if (!activeNetworkAddress.isNullOrEmpty()) return activeNetworkAddress
    }

    return runCatching {
        NetworkInterface
            .getNetworkInterfaces()
            .toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
            ?.hostAddress
            ?: ""
    }.onFailure { error ->
        logger.warn(error) { "Failed to list network interfaces" }
    }.getOrDefault("")
}
