package dev.frost819.newbv.app.network.cast

import dev.frost819.newbv.core.log.Loggers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketException

/**
 * SSDP 应答与通告：让手机端的投屏列表里出现本机。
 *
 * 两件事：回 M-SEARCH（手机主动搜）和定时组播 NOTIFY alive（手机不搜也能发现）。
 * UDP 套接字绑定在 1900 端口上，发现应答才会从 1900 发出——部分控制点只认这个源端口。
 *
 * 组播接收在 Android 上要额外的 [android.net.wifi.WifiManager.MulticastLock]（Wi-Fi 省电会丢组播），
 * 由调用方（[CastReceiver]）持有，这里只管套接字。
 *
 * @param ip 本机局域网 IPv4，写进 LOCATION
 * @param httpPort 接收端 HTTP 端口
 * @param uuid 设备 UUID
 * @param networkInterface 加入组播组的网卡；null 时由系统选
 */
class SsdpResponder(
    private val ip: String,
    private val httpPort: Int,
    private val uuid: String,
    private val networkInterface: NetworkInterface? = null,
) {
    private val logger = Loggers.get("SsdpResponder")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var socket: MulticastSocket? = null

    /** 是否在跑（[start] 成功起到 [stop] 为止）。 */
    val isRunning: Boolean
        get() = socket != null

    /**
     * 绑定端口、加入组播组并开始收发。重复调用安全；端口被占（别的投屏接收端在跑）时只记日志。
     *
     * @return 是否成功启动
     */
    @Synchronized
    fun start(): Boolean {
        socket?.let {
            logger.warn { "SsdpResponder already running" }
            return true
        }
        val created = MulticastSocket(null)
        try {
            created.reuseAddress = true
            created.bind(InetSocketAddress(SSDP_PORT))
            val group = InetSocketAddress(InetAddress.getByName(SSDP_HOST), SSDP_PORT)
            if (networkInterface != null) {
                created.joinGroup(group, networkInterface)
            } else {
                created.joinGroup(group.address)
            }
        } catch (error: IOException) {
            logger.warn(error) { "SsdpResponder failed to start on port $SSDP_PORT" }
            created.close()
            return false
        }
        socket = created
        logger.info { "SsdpResponder started on $ip" }
        scope.launch { receiveLoop(created) }
        scope.launch { aliveLoop(created) }
        return true
    }

    /** 离开组播组并关闭套接字。重复调用安全。 */
    @Synchronized
    fun stop() {
        val current = socket ?: return
        socket = null
        current.close()
        logger.info { "SsdpResponder stopped" }
    }

    private suspend fun receiveLoop(current: MulticastSocket) {
        val buffer = ByteArray(RECEIVE_BUFFER_SIZE)
        while (currentCoroutineContext().isActive) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                current.receive(packet)
            } catch (error: SocketException) {
                break // 套接字被关掉了
            } catch (error: IOException) {
                logger.debug { "SSDP receive failed: $error" }
                continue
            }
            val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
            if (!Ssdp.isDiscover(text)) continue
            logger.debug { "SSDP discover from ${packet.address?.hostAddress}" }
            val response =
                Ssdp
                    .discoverResponse(ip = ip, httpPort = httpPort, uuid = uuid, date = Ssdp.httpDate())
                    .toByteArray(Charsets.UTF_8)
            val reply = DatagramPacket(response, response.size, packet.socketAddress)
            try {
                current.send(reply)
            } catch (error: IOException) {
                logger.debug { "SSDP reply failed: $error" }
            }
        }
    }

    private suspend fun aliveLoop(current: MulticastSocket) {
        val target = InetSocketAddress(InetAddress.getByName(SSDP_HOST), SSDP_PORT)
        val alive = Ssdp.aliveNotify(ip = ip, httpPort = httpPort, uuid = uuid).toByteArray(Charsets.UTF_8)
        while (currentCoroutineContext().isActive) {
            try {
                current.send(DatagramPacket(alive, alive.size, target))
            } catch (error: IOException) {
                logger.debug { "SSDP alive notify failed: $error" }
            }
            delay(ALIVE_INTERVAL_MS)
        }
    }

    companion object {
        /** NOTIFY 间隔：与云视听一致，每秒一次（CACHE-CONTROL 只给 30 秒，慢了手机端会把设备标成过期）。 */
        const val ALIVE_INTERVAL_MS = 1_000L

        private const val RECEIVE_BUFFER_SIZE = 4096
    }
}
