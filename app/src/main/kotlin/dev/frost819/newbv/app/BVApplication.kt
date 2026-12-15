package dev.frost819.newbv.app

import android.app.Application
import android.content.ComponentCallbacks2
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import dagger.hilt.android.HiltAndroidApp
import dev.frost819.newbv.BuildConfig
import dev.frost819.newbv.app.data.AccountRepositoryImpl
import dev.frost819.newbv.app.data.CredentialRenewal
import dev.frost819.newbv.app.data.danmaku.DanmakuFilterRepository
import dev.frost819.newbv.app.network.HttpServer
import dev.frost819.newbv.app.network.cast.CastReceiver
import dev.frost819.newbv.app.util.CacheManager
import dev.frost819.newbv.app.util.ToastUtils
import dev.frost819.newbv.biliapi.http.BiliHttpApi
import dev.frost819.newbv.biliapi.http.SponsorBlockHttpApi
import dev.frost819.newbv.biliapi.http.util.BiliNetworkConfig
import dev.frost819.newbv.biliapi.http.util.BiliOkHttpClient
import dev.frost819.newbv.biliapi.repositories.AuthRepository
import dev.frost819.newbv.biliapi.repositories.ChannelRepository
import dev.frost819.newbv.biliapi.util.BiliLogLevel
import dev.frost819.newbv.biliapi.util.BiliLogger
import dev.frost819.newbv.core.log.CrashHandler
import dev.frost819.newbv.core.log.CrashUploader
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.core.util.onFailureExceptCancellation
import dev.frost819.newbv.data.datastore.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okio.Path.Companion.toPath
import java.io.File
import javax.inject.Inject
import javax.inject.Provider

/**
 * new BV 应用入口。
 *
 * 初始化顺序：
 * 1. Hilt 依赖注入（由 [HiltAndroidApp] 自动处理）
 * 2. [Prefs] 偏好设置初始化（阻塞读取 DataStore 首帧）
 * 3. [CrashHandler] 全局崩溃处理（通过 Hilt 注入，构造时自动 install）
 * 4. [HttpServer] 本地日志管理服务器（通过 Hilt 注入，按需启动）
 * 5. [CastReceiver] 投屏接收端（通过 Hilt 注入，按「其他设置」里的开关在 IO 线程启动）
 */
@HiltAndroidApp
class BVApplication : Application() {
    private val logger = Loggers.get(TAG)

    @Inject
    lateinit var dataStore: DataStore<Preferences>

    @Inject
    lateinit var crashHandler: CrashHandler

    @Inject
    lateinit var crashUploader: CrashUploader

    @Inject
    lateinit var httpServer: HttpServer

    @Inject
    lateinit var authRepository: AuthRepository

    @Inject
    lateinit var channelRepository: ChannelRepository

    @Inject
    lateinit var danmakuFilterRepository: DanmakuFilterRepository

    @Inject
    lateinit var castReceiver: CastReceiver

    /**
     * 播放器与 CDN 测速共用的 OkHttpClient。
     *
     * 用 [Provider] 延迟解析：client 构建包含系统 CA 库读取与 SSLContext 初始化，
     * 放在启动时的 IO 线程预热，避免首次进播放器时在主线程做这件事。
     */
    @Inject
    lateinit var playerHttpClientProvider: Provider<OkHttpClient>

    /** 账号仓库用 [Provider] 延迟解析：`Prefs.init` 之前不能构造它，续期检查在 IO 线程上取。 */
    @Inject
    lateinit var accountRepositoryProvider: Provider<AccountRepositoryImpl>

    override fun onCreate() {
        super.onCreate()

        // 越早越好：主线程磁盘 / 网络、泄漏这类问题要在任何初始化之前就开始盯（只在 debug 包）
        if (BuildConfig.DEBUG) installStrictMode()

        // 最先接好日志出口，后面所有初始化里的 bili-api 日志都能进 Logcat
        installBiliApiLogSink()

        Prefs.init(dataStore)

        // 网络地址族偏好在任何网络请求之前下发（DNS 每次解析时读取，修改后无需重启）
        BiliNetworkConfig.addressFamily = Prefs.ipFamilyPreference

        // 空降助手的社区节点按 User-Agent 区分客户端；bili-api 是纯 JVM 模块，拿不到 BuildConfig
        SponsorBlockHttpApi.clientVersion = BuildConfig.VERSION_NAME

        val buvid3 = Prefs.buvid3
        val deviceCookies = Prefs.deviceCookies
        val sessData = Prefs.sessData
        val biliJct = Prefs.biliJct
        val mid = Prefs.uid.takeIf { it > 0 }
        val accessToken = Prefs.accessToken

        authRepository.buvid3 = buvid3
        authRepository.deviceCookies = deviceCookies
        authRepository.sessionData = sessData
        authRepository.biliJct = biliJct
        authRepository.mid = mid
        authRepository.accessToken = accessToken
        BiliHttpApi.init(
            buvid3 = buvid3,
            deviceCookies = deviceCookies,
            sessData = sessData,
            biliJct = biliJct,
            mid = mid,
            accessToken = accessToken,
        )

        // 账号云端弹幕屏蔽规则：启动时后台预热，播放器/直播只读缓存（登录态由仓库自行判断）
        danmakuFilterRepository.prefetch()

        if (accessToken.isNotBlank() && Prefs.buvid.isNotBlank()) {
            CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
                channelRepository.initDefaultChannel(accessToken, Prefs.buvid)
            }
        }

        if (!Prefs.buvid3FromSpi) {
            CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
                val spiResult = BiliHttpApi.fetchBuvid3FromSpi()
                if (spiResult != null) {
                    Prefs.buvid3 = spiResult.buvid3
                    Prefs.deviceCookies = spiResult.deviceCookies
                    Prefs.buvid3FromSpi = true
                    authRepository.buvid3 = spiResult.buvid3
                    authRepository.deviceCookies = spiResult.deviceCookies
                    BiliHttpApi.buvid3 = spiResult.buvid3
                    BiliHttpApi.deviceCookies = spiResult.deviceCookies
                }
            }
        }

        // 登录凭证自动续期：启动一会儿之后查一次，之后每天查一次（做什么、为什么见 AccountRepositoryImpl.renewCredentials）。
        // 仓库在 IO 线程上取：它的依赖链里有数据库和一堆仓库，不在主线程上构造。
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            val accountRepository = accountRepositoryProvider.get()
            delay(CREDENTIAL_CHECK_DELAY_MS)
            var notify = true
            while (true) {
                // 这个循环在应用进程里一直跑：里面任何一处抛出来都是未捕获异常，整个应用跟着退
                val message =
                    when (
                        val renewal =
                            runCatching { accountRepository.renewCredentials() }
                                .onFailureExceptCancellation { error ->
                                    logger.warn(error) { "Credential renewal check failed" }
                                }.getOrNull()
                    ) {
                        is CredentialRenewal.Expiring ->
                            if (renewal.daysLeft <= 0) {
                                "登录凭证今天过期，请重新扫码登录"
                            } else {
                                "登录凭证 ${renewal.daysLeft} 天后过期，请重新扫码登录"
                            }
                        CredentialRenewal.Failed -> "登录凭证需要续期但没有成功，请重新扫码登录"
                        else -> null
                    }
                // 只在启动后的这一次提醒：之后每天查的时候应用多半早就退到后台了，Toast 会盖在别的应用上面
                if (message != null && notify) {
                    withContext(Dispatchers.Main) { ToastUtils.show(this@BVApplication, message) }
                }
                notify = false
                delay(CREDENTIAL_CHECK_INTERVAL_MS)
            }
        }

        @Suppress("UNUSED_EXPRESSION")
        crashHandler

        // 已启用上传时，尝试上传上次崩溃未发送的日志；开关状态由 CrashUploader 实时读取
        if (crashUploader.canUpload()) {
            CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
                crashUploader.uploadPendingCrashLogs()
            }
        }

        logger.info { "Application started" }

        // 图片磁盘缓存上限：开启自动清理且设置了阈值时按阈值限制，否则不限制。
        // Coil 在每次写入时自动 LRU 淘汰超限条目（缓存满阈值自动清理）。
        val diskCacheMaxBytes =
            if (Prefs.cacheAutoClean && Prefs.cacheThreshold > 0) {
                Prefs.cacheThreshold * CacheManager.BYTES_PER_MB
            } else {
                CacheManager.UNLIMITED_DISK_CACHE_BYTES
            }
        val imageDiskCache =
            DiskCache
                .Builder()
                .directory(
                    File(cacheDir, CacheManager.IMAGE_CACHE_DIR).absolutePath.toPath(),
                ).maxSizeBytes(diskCacheMaxBytes)
                .build()

        coil3.SingletonImageLoader.setSafe {
            ImageLoader
                .Builder(this)
                .crossfade(true)
                .memoryCachePolicy(coil3.request.CachePolicy.ENABLED)
                .diskCachePolicy(coil3.request.CachePolicy.ENABLED)
                .diskCache(imageDiskCache)
                .components {
                    add(
                        OkHttpNetworkFetcherFactory(BiliOkHttpClient.instance),
                    )
                }.build()
        }

        // 启动时检查缓存阈值，超限自动 LRU 清理（检查时机 = App 启动 + 缓存写入后）
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            CacheManager(this@BVApplication).checkCache()
        }

        // 预热播放器 OkHttpClient（构建 SSLContext/KeyStore 较慢，放到 IO 线程）。
        // 预热后单例已就绪，首次进播放器时不再阻塞主线程。
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            playerHttpClientProvider.get()
        }

        // 投屏接收端：绑定端口、加入组播组都是阻塞操作，放到 IO 线程；开关在「其他设置」
        if (Prefs.castReceiverEnabled) {
            CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
                castReceiver.start()
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // 内存吃紧时先扔图片的内存缓存：它们随时能从磁盘缓存或网络重新加载，
        // 留着只会让系统改去回收别处的（比如直接杀掉后台页面）。退到后台（UI_HIDDEN）不动它，
        // 否则每次回来封面都要重新解码一遍
        val memoryCache = SingletonImageLoader.get(this).memoryCache ?: return
        when (level) {
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> memoryCache.trimToSize(memoryCache.maxSize / 2)
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
            -> memoryCache.clear()
        }
    }

    /**
     * 把 bili-api（纯 JVM 模块，默认写标准输出）的日志接到 Logcat。
     *
     * Release 包只保留 Info 及以上：Debug 级别是逐请求的签名 URL 这类明细，带着搜索词、视频号，
     * 而 logcat 会被崩溃日志与手动日志采集，并可能上传到用户配置的服务器。
     */
    private fun installBiliApiLogSink() {
        BiliLogger.installSink { level, tag, message ->
            Loggers.println(level.toLogPriority(), tag, message)
        }
        BiliLogger.minLevel = if (BuildConfig.DEBUG) BiliLogLevel.Debug else BiliLogLevel.Info
    }

    /** bili-api 日志级别对应的 Logcat 优先级。 */
    private fun BiliLogLevel.toLogPriority(): Int =
        when (this) {
            BiliLogLevel.Debug -> Log.DEBUG
            BiliLogLevel.Info -> Log.INFO
            BiliLogLevel.Warn -> Log.WARN
            BiliLogLevel.Error -> Log.ERROR
        }

    companion object {
        private const val TAG = "BVApplication"

        /** 启动后多久第一次查登录凭证：让开启动时扎堆的网络请求。 */
        private const val CREDENTIAL_CHECK_DELAY_MS = 15_000L

        /** 之后每隔多久再查一次。 */
        private const val CREDENTIAL_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000
    }
}
