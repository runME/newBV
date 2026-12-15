package dev.frost819.newbv.app.network.cast

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * 本机局域网地址。
 *
 * 投屏要求手机与电视在同一网段；电视可能同时插着网线、连着 Wi-Fi，SSDP 的 LOCATION 只能报一个地址，
 * 所以按「有线优先、Wi-Fi 其次」挑一个：有线更稳，而 Wi-Fi 网卡省电时会丢组播。
 */
object LocalAddresses {
    /**
     * 本机可用的局域网 IPv4。
     *
     * 只看已启用、非回环网卡上的私有地址（10/8、172.16/12、192.168/16）；没有有线就取 Wi-Fi；
     * 都没有返回 null，接收端不启动。
     */
    fun preferredIPv4(): InetAddress? =
        candidates().let { list ->
            list.firstOrNull { isWired(it.first.name) }?.second
                ?: list.firstOrNull()?.second
        }

    /** 地址所在网卡；查不到（地址已失效）时为 null。 */
    fun interfaceOf(address: InetAddress): NetworkInterface? =
        runCatching { NetworkInterface.getByInetAddress(address) }.getOrNull()

    /** 网卡名是否像有线（`eth*` / `en*`）：电视盒子的有线口基本都是这两个前缀。 */
    private fun isWired(name: String): Boolean = name.startsWith("eth") || name.startsWith("en")

    private fun candidates(): List<Pair<NetworkInterface, Inet4Address>> =
        runCatching {
            NetworkInterface
                .getNetworkInterfaces()
                .asSequence()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { nic ->
                    runCatching { nic.inetAddresses.asSequence() }
                        .getOrDefault(emptySequence())
                        .filterIsInstance<Inet4Address>()
                        .filter { it.isSiteLocalAddress }
                        .map { nic to it }
                }.toList()
        }.getOrDefault(emptyList())
}
