package dev.frost819.newbv.app.network.cast

import android.content.Context
import android.net.wifi.WifiManager
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.data.datastore.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 投屏接收端：让手机 B 站 App 的投屏列表里出现本机，并执行它发来的指令。
 *
 * 同时实现了标准 DLNA（SSDP 发现 + 设备描述 + AVTransport）和 B 站自家的 Nirvana/NVA 协议
 * （HTTP `SETUP` 建立长连接后收命令帧）。手机端只认后者，所以光做 DLNA 发送端是看不到的。
 * 协议细节照抄 ATV-Bilibili-demo 的 `BilibiliLive/Module/DLNA/`。
 *
 * 组成：
 * - [CastHttpServer]：9958 端口上的设备描述、SCPD 与 NVA 长连接
 * - [SsdpResponder]：应答 SSDP 发现、定时组播 NOTIFY
 * - [CastCommandBus]：指令从这里流向播放器 / 导航，播放器的状态回报流回来发给手机
 *
 * 只接收 aid/cid/epid/roomId，不播手机给的流地址：播放器用自己的登录态重新取流，
 * 否则手机端投会员视频时电视只能拿到手机账号的地址，清晰度与账号都对不上。
 *
 * [start] / [stop] 都会阻塞（绑定端口、加入组播组），调用方放在 IO 线程上；
 * 由 [dev.frost819.newbv.app.BVApplication] 启动时与设置页开关调用。
 */
@Singleton
class CastReceiver
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val bus: CastCommandBus,
    ) {
        private val logger = Loggers.get("CastReceiver")
        private val handler = CastFrameHandler(bus)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private var server: CastHttpServer? = null
        private var responder: SsdpResponder? = null
        private var multicastLock: WifiManager.MulticastLock? = null
        private var reportJob: Job? = null

        /** 接收端是否在跑。 */
        val isRunning: Boolean
            get() = server != null

        /**
         * 启动接收端。重复调用安全。
         *
         * 没有局域网地址（网线没插 / Wi-Fi 没连）时启动不了，只记日志；之后网络好了要再调一次。
         *
         * @return 是否成功启动
         */
        @Synchronized
        fun start(): Boolean {
            if (server != null) return true
            val address = LocalAddresses.preferredIPv4()
            if (address == null) {
                logger.warn { "No LAN IPv4 address; cast receiver not started" }
                return false
            }
            val ip = address.hostAddress ?: return false
            val uuid = ensureDeviceUuid()
            val xml =
                CastXml { name ->
                    runCatching { context.assets.open("$ASSET_DIR/$name").use { it.readBytes() } }.getOrNull()
                }
            val created =
                CastHttpServer(xml = xml, uuid = uuid, friendlyName = friendlyName()) { session, frame ->
                    handler.handle(session, frame)
                }
            if (!created.start()) return false

            val ssdp =
                SsdpResponder(
                    ip = ip,
                    httpPort = created.boundPort ?: CAST_HTTP_PORT,
                    uuid = uuid,
                    networkInterface = LocalAddresses.interfaceOf(address),
                )
            acquireMulticastLock()
            if (!ssdp.start()) {
                created.stop()
                releaseMulticastLock()
                return false
            }
            server = created
            responder = ssdp
            // 只在有手机连着时收集回报：播放器据此决定要不要报进度（CastCommandBus.hasReportSubscribers）
            reportJob =
                scope.launch {
                    created.sessionCount.map { it > 0 }.distinctUntilChanged().collectLatest { connected ->
                        if (!connected) return@collectLatest
                        bus.reports.collect { report ->
                            val (action, json) = report.encode()
                            created.broadcast(action, json)
                        }
                    }
                }
            logger.info { "Cast receiver started: port=${created.boundPort}" }
            return true
        }

        /** 停止接收端并断开所有手机连接。重复调用安全。 */
        @Synchronized
        fun stop() {
            reportJob?.cancel()
            reportJob = null
            responder?.stop()
            responder = null
            server?.stop()
            server = null
            releaseMulticastLock()
            logger.info { "Cast receiver stopped" }
        }

        private fun ensureDeviceUuid(): String {
            val existing = Prefs.castDeviceUuid
            if (existing.isNotBlank()) return existing
            val generated = newDeviceUuid()
            Prefs.castDeviceUuid = generated
            return generated
        }

        private fun friendlyName(): String =
            runCatching { context.applicationInfo.loadLabel(context.packageManager).toString() }
                .getOrDefault("")
                .ifBlank { DEFAULT_FRIENDLY_NAME }

        /** Wi-Fi 省电时会丢组播：拿着 MulticastLock 才收得到 SSDP 发现（有线不受影响）。 */
        private fun acquireMulticastLock() {
            if (multicastLock != null) return
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            val lock =
                wifi.createMulticastLock(MULTICAST_LOCK_TAG).apply {
                    setReferenceCounted(false)
                }
            lock.acquire()
            multicastLock = lock
        }

        private fun releaseMulticastLock() {
            multicastLock?.let { lock ->
                runCatching { if (lock.isHeld) lock.release() }
            }
            multicastLock = null
        }

        companion object {
            /** XML 资源所在的 assets 目录。 */
            const val ASSET_DIR = "cast"

            /** 与云视听一致的 UUID 长度。 */
            const val UUID_LENGTH = 35

            private const val UUID_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
            private const val MULTICAST_LOCK_TAG = "newbv_cast"
            private const val DEFAULT_FRIENDLY_NAME = "newBV"

            /**
             * 生成设备 UUID：35 位大写字母 / 数字，不带连字符（云视听的格式）。
             *
             * @param random 随机源，测试时可替换
             */
            fun newDeviceUuid(random: SecureRandom = SecureRandom()): String =
                buildString {
                    repeat(UUID_LENGTH) { append(UUID_ALPHABET[random.nextInt(UUID_ALPHABET.length)]) }
                }
        }
    }
