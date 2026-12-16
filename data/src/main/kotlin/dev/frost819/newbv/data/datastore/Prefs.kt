@file:Suppress("UNCHECKED_CAST")

package dev.frost819.newbv.data.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import dev.frost819.newbv.biliapi.entity.IpFamilyPreference
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorBlockServer
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorCategory
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.core.util.onFailureExceptCancellation
import dev.frost819.newbv.data.security.AndroidKeyStoreSecretKeySource
import dev.frost819.newbv.data.security.CredentialCipher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/**
 * 偏好设置委托。
 *
 * 提供三级读写机制，兼顾性能与持久化：
 * 1. 内存缓存：[flow]（[MutableStateFlow]），读操作直接命中内存，同步无锁。
 * 2. 写：立即更新内存（UI 瞬间响应），再异步写 DataStore（不阻塞 UI）。
 * 3. 初始化：[Prefs.init] 阻塞读取 DataStore 首帧数据填充内存，之后不再监听磁盘
 *    （所有写入都经过 [PrefDelegate.setValue]，内存永远比磁盘先更新；见 AGENTS.md 11.7.1）。
 *
 * 支持两种委托工厂：
 * - 基本类型（String/Int/Boolean/Float/Long）：直接存储。
 * - 对象类型（Enum/Date/列表等）：通过 [save]/[restore] 映射到基本类型。
 *
 * @param T 业务层类型（如枚举、Date）。
 * @param P DataStore 持久化类型（String/Int/Boolean/Float/Long）。
 * @param key DataStore 键。
 * @param defaultValue 默认值（业务类型）。
 * @param save 业务类型 → 持久化类型 转换函数，默认直接强转。
 * @param restore 持久化类型 → 业务类型 转换函数，默认直接强转。
 */
class PrefDelegate<T, P>(
    private val key: Preferences.Key<P>,
    private val defaultValue: T,
    private val save: (T) -> P = { it as P },
    private val restore: (P) -> T = { it as T },
) : ReadWriteProperty<Any?, T> {
    /** 内存缓存流，初始值为默认值的持久化形式。 */
    internal val flow: MutableStateFlow<Any?> = MutableStateFlow(save(defaultValue))

    /**
     * 读取当前值。
     *
     * 直接读内存缓存，若无持久化值则返回 [defaultValue]。
     */
    override fun getValue(
        thisRef: Any?,
        property: KProperty<*>,
    ): T {
        val rawValue = flow.value as? P
        return if (rawValue != null) restore(rawValue) else defaultValue
    }

    /**
     * 写入新值。
     *
     * 1. 立即更新内存缓存，UI 瞬间响应。
     * 2. 异步写入 DataStore，不阻塞调用方。
     */
    override fun setValue(
        thisRef: Any?,
        property: KProperty<*>,
        value: T,
    ) {
        val persistValue = save(value)
        flow.value = persistValue
        val dataStore = Prefs.dataStore
        Prefs.launchPersist {
            dataStore.edit { prefs -> prefs[key] = persistValue }
        }
    }

    /** 重置内存缓存为默认值的持久化形式（用于 [Prefs.clear]）。 */
    internal fun resetToDefault() {
        flow.value = save(defaultValue)
    }

    /**
     * 用备份里的值覆盖当前设置（[Prefs.importSettings] 用）。
     *
     * 给的是持久化后的原值，不经 [save]；类型以 [flow] 当前的值为准，对不上就什么都不做。
     * 这里只更新内存，写盘由 [write] 接走：一次导入的所有设置合并成一次写盘。
     *
     * @param raw 备份里的值，已按当前类型解析好
     * @param write 接住要写回 DataStore 的键值
     * @return 是否覆盖了
     */
    internal fun overwriteWith(
        raw: Any,
        write: (key: Preferences.Key<P>, value: P) -> Unit,
    ): Boolean {
        val current = flow.value
        if (current == null || raw::class != current::class) return false
        @Suppress("UNCHECKED_CAST")
        val value = raw as P
        flow.value = value
        write(key, value)
        return true
    }
}

/**
 * 偏好设置管理器。
 *
 * 集中管理全部应用偏好项，通过 [PrefDelegate] 暴露读写属性。
 * 使用前必须在 Application.onCreate 调用 [init] 完成内存缓存初始化。
 *
 * 设计要点：
 * - [dataStore] 由 Hilt 注入（见 di 模块的 DataStoreModule）。
 * - 读操作同步无锁（命中内存），写操作异步持久化。
 * - [init] 阻塞读取首帧 DataStore 数据填充内存；之后不再监听磁盘，所有写入都先更新内存。
 * - [init] 自动检查并生成 buvid / buvid3（若缺失）。
 *
 * 已删除（相对原版 BV）的偏好项：
 * - 代理相关：`enableProxy`、`proxyHttpServer`、`proxyGRPCServer`、`preferOfficialCdn`
 * - 播放器类型：`playerType`（仅 Media3，无需选择）
 * - FPS 显示：`showFps`（调试用，非用户功能）
 *
 * 使用示例：
 * ```
 * Prefs.init(dataStore)      // Application.onCreate
 * val isLogin = Prefs.isLogin // 任意位置读取
 * Prefs.isLogin = true        // 任意位置写入
 * ```
 *
 * @see PrefDelegate
 * @see PrefKeys
 * @see BuvidGenerator
 */
object Prefs {
    private val logger = Loggers.get("Prefs")

    /**
     * 持久化写入的协程作用域：IO 调度器 + SupervisorJob（单次失败不影响后续）。
     *
     * 带异常处理器：存储写满、文件系统只读时写偏好会抛 IOException，没有处理器的话它是一个
     * 未捕获异常，应用当场崩溃——用户只是切了一下设置。
     */
    private val scope =
        CoroutineScope(
            Dispatchers.IO +
                SupervisorJob() +
                CoroutineExceptionHandler { _, error ->
                    logger.warn(error) { "Failed to persist preferences" }
                },
        )

    /** 所有委托的内存缓存流映射表，由 [registerDelegate] 填充。 */
    private val delegateMap = ConcurrentHashMap<Preferences.Key<*>, PrefDelegate<*, *>>()

    /** DataStore 实例，由 [init] 注入。 */
    @Volatile
    private var dataStoreRef: DataStore<Preferences>? = null

    /** DataStore 实例（仅供 [PrefDelegate] 内部异步写入使用）。 */
    internal val dataStore: DataStore<Preferences>
        get() = dataStoreRef ?: error("Prefs 未初始化，请先调用 Prefs.init(dataStore)")

    /** 初始化状态标志，防止重复初始化。 */
    @Volatile
    private var initialized = false

    /** 持久化写入互斥锁，避免并发 edit 冲突。 */
    private val persistMutex = Mutex()

    // ===== 委托工厂 =====

    /**
     * 创建基本类型委托。
     *
     * @param T 基本类型（String/Int/Boolean/Float/Long）。
     * @param key DataStore 键。
     * @param default 默认值。
     */
    private fun <T> pref(
        key: Preferences.Key<T>,
        default: T,
    ): PrefDelegate<T, T> = PrefDelegate(key, default).also { registerDelegate(key, it) }

    /**
     * 创建对象映射委托。
     *
     * @param T 业务类型。
     * @param P 持久化类型。
     * @param key DataStore 键。
     * @param default 默认值（业务类型）。
     * @param save 业务 → 持久化 转换。
     * @param restore 持久化 → 业务 转换。
     */
    private fun <T, P> pref(
        key: Preferences.Key<P>,
        default: T,
        save: (T) -> P,
        restore: (P) -> T,
    ): PrefDelegate<T, P> = PrefDelegate(key, default, save, restore).also { registerDelegate(key, it) }

    /**
     * 创建只留在本机的偏好：登录凭证、账号标识、设备身份。
     *
     * 这些值换一台设备后要么没用、要么是别人的，[exportSettings] 不收录，[importSettings] 也不认。
     * 备份文件随时会被拷走、发给别人，新加的偏好只要沾账号或设备，就得用这个工厂声明。
     *
     * @param T 基本类型（String/Int/Boolean/Float/Long）
     * @param key DataStore 键
     * @param default 默认值
     */
    private fun <T> localOnlyPref(
        key: Preferences.Key<T>,
        default: T,
    ): PrefDelegate<T, T> = pref(key, default).also { localOnlyKeys += key }

    /**
     * 创建只留在本机的对象映射偏好，含义同 [localOnlyPref]。
     *
     * @param T 业务类型
     * @param P 持久化类型
     * @param key DataStore 键
     * @param default 默认值（业务类型）
     * @param save 业务 → 持久化 转换
     * @param restore 持久化 → 业务 转换
     */
    private fun <T, P> localOnlyPref(
        key: Preferences.Key<P>,
        default: T,
        save: (T) -> P,
        restore: (P) -> T,
    ): PrefDelegate<T, P> = pref(key, default, save, restore).also { localOnlyKeys += key }

    /**
     * 创建登录凭证字段（落盘加密）的委托：内存里是明文，写盘经 [CredentialCipher.encrypt]、读盘经 decrypt。
     *
     * 加密器在 [init] 之前都还能换（测试注入 JVM 密钥），所以 lambda 里是延迟读取 [credentialCipher]。
     * 这些键登记到 [credentialKeys]，[migratePlaintextCredentials] 据此把升级上来的明文改成密文；
     * 也登记到 [localOnlyKeys]，凭证不进备份。
     */
    private fun credential(key: Preferences.Key<String>): PrefDelegate<String, String> =
        localOnlyPref(
            key,
            "",
            save = { credentialCipher.encrypt(it) },
            restore = { credentialCipher.decrypt(it) },
        ).also {
            credentialKeys += key
        }

    /**
     * 不进备份的键（登录凭证、账号标识、设备身份、黑名单），由 [localOnlyPref] 登记。
     *
     * 黑名单在备份文件里有自己的字段（导入时和本机名单合并），所以不重复收在设置里。
     * 只在 object 初始化时写入，之后只读。
     */
    private val localOnlyKeys = mutableSetOf<Preferences.Key<*>>()

    /**
     * 凭证字段的加解密器。默认用 AndroidKeyStore（API 23+；21–22 与 KeyStore 不可用时退回明文）。
     * 只能在 [init] 之前替换。
     */
    @Volatile
    internal var credentialCipher: CredentialCipher = CredentialCipher(AndroidKeyStoreSecretKeySource())

    /** 落盘加密的凭证键，见 [credential]。 */
    private val credentialKeys = mutableListOf<Preferences.Key<String>>()

    /** 注册委托到映射表，供 [init] 同步内存缓存使用。 */
    private fun <T, P> registerDelegate(
        key: Preferences.Key<P>,
        delegate: PrefDelegate<T, P>,
    ) {
        delegateMap[key] = delegate
    }

    // ===== 偏好项定义 =====

    // --- 账号 & 认证（PRD 7.8） ---

    /** 是否已登录。 */
    var isLogin by localOnlyPref(PrefKeys.isLogin, false)

    /** 当前登录用户 UID。 */
    var uid by localOnlyPref(PrefKeys.uid, 0L)

    /** SID（会话标识）。 */
    var sid by credential(PrefKeys.sid)

    /** SESSDATA Cookie 值。 */
    var sessData by credential(PrefKeys.sessData)

    /** bili_jct（csrf token）。 */
    var biliJct by credential(PrefKeys.biliJct)

    /** uid_ck_md5（登录校验值）。 */
    var uidCkMd5 by localOnlyPref(PrefKeys.uidCkMd5, "")

    /** Token 过期时间。 */
    var tokenExpiredDate by localOnlyPref(
        PrefKeys.tokenExpiredDate,
        Date(0),
        save = { it.time },
        restore = { Date(it) },
    )

    /** Access Token。 */
    var accessToken by credential(PrefKeys.accessToken)

    /** Refresh Token。 */
    var refreshToken by credential(PrefKeys.refreshToken)

    /** buvid（设备标识），首次启动自动生成。 */
    var buvid by localOnlyPref(PrefKeys.buvid, "")

    /** buvid3（Web 端设备标识），首次启动自动生成。 */
    var buvid3 by localOnlyPref(PrefKeys.buvid3, "")

    /** buvid3 是否已通过 SPI 接口注册（已注册则不再重复获取）。 */
    var buvid3FromSpi by localOnlyPref(PrefKeys.buvid3FromSpi, false)

    /** 设备 cookie 字符串（buvid3 + b_nut 等），由 SPI 流程获取并持久化。 */
    var deviceCookies by localOnlyPref(PrefKeys.deviceCookies, "")

    /** 无痕模式（不记录历史）。 */
    var incognitoMode by pref(PrefKeys.incognitoMode, false)

    // --- 网络 & API（PRD 7.5） ---

    /** 接口类型（Web/App）。 */
    var apiType by pref(
        PrefKeys.apiType,
        ApiType.Web,
        save = { it.ordinal },
        restore = { ApiType.fromOrdinal(it) },
    )

    /**
     * 网络地址族偏好（默认跟随系统）。
     *
     * 规避「路由器分配了 IPv6 但出口异常」时解析到 IPv6 导致请求超时（issue #285）。
     */
    var ipFamilyPreference by pref(
        PrefKeys.ipFamilyPreference,
        IpFamilyPreference.Auto,
        save = { it.ordinal },
        restore = { IpFamilyPreference.fromOrdinal(it) },
    )

    /** 是否启用崩溃日志上传（默认关闭）。 */
    var crashReportEnabled by pref(PrefKeys.crashReportEnabled, false)

    /**
     * 起播前自动测速并选择最优 CDN（默认关闭）。
     *
     * 开启后会对候选播放地址做小流量测速，选择吞吐最优的节点，并缓存测速结果。
     */
    var autoSelectCdn by pref(PrefKeys.autoSelectCdn, false)

    /**
     * 投屏接收端（手机 B 站 App 的投屏列表里出现本机，默认开启）。
     *
     * 开启后在局域网里应答 SSDP 发现、每秒组播一次 NOTIFY，并监听 9958 端口接收 NVA 命令。
     * 局域网内的任何人都能让电视播放 aid/cid/epid 指定的视频，介意的话可以关掉。
     */
    var castReceiverEnabled by pref(PrefKeys.castReceiverEnabled, true)

    /** 投屏设备 UUID：手机端用它标识这台电视，首次启动时生成后不变。空串表示还没生成。 */
    var castDeviceUuid by localOnlyPref(PrefKeys.castDeviceUuid, "")

    // --- 播放器 - 视频（PRD 7.1） ---

    /** 默认画质。 */
    var defaultQuality by pref(
        PrefKeys.defaultQuality,
        Resolution.R1080P,
        save = { it.code },
        restore = { Resolution.fromCode(it) },
    )

    /**
     * 直播画质档位：档位标识（qn * 100 + hdrType * 10 + eotf），0 表示不指定（服务端默认原画）。
     *
     * 在直播间里选过一次之后，进别的直播间沿用：这台电视的带宽不会因为换了个房间就变。
     * 对方没有这一档时由服务端给最接近的。
     */
    var liveQuality by pref(PrefKeys.liveQuality, 0)

    /** 默认视频编码。 */
    var defaultVideoCodec by pref(
        PrefKeys.defaultVideoCodec,
        VideoCodec.AVC,
        save = { it.ordinal },
        restore = { VideoCodec.fromCode(it) },
    )

    /** 启用视频软解。 */
    var enableSoftwareVideoDecoder by pref(PrefKeys.enableSoftwareVideoDecoder, false)

    /**
     * 有可播放的智能修复流时优先播放它（需大会员）。
     *
     * 智能修复流在分辨率列表里始终可选；这里只决定是否自动选用。自动选用还要求
     * 修复流不超过「默认分辨率」——用户限画质多半是在限码率，不能替他越过。
     */
    var preferRemaster by pref(PrefKeys.preferRemaster, false)

    /**
     * 是否启用 HDR 画质（默认开启）。
     *
     * 关闭后 HDR 真彩（qn=125）与杜比视界（qn=126）不进分辨率列表，也不参与自动选流与解码回退，
     * 默认画质取「默认分辨率」下最好的 SDR 档。有的电视、盒子走不了 HDR 通路：HDR 流在 SDR 通路上
     * 直接显示会发灰发暗，还不如 1080P，所以留给用户关。只管点播；直播的档位由服务端按
     * （qn, hdrType, eotf）给，见 [liveQuality]。
     */
    var hdrQualityEnabled by pref(PrefKeys.hdrQualityEnabled, true)

    /**
     * 端侧画质增强模式（默认关闭）。
     *
     * 默认关闭是有意的：开启后视频从硬件视频通路改走 GPU 合成，部分电视/盒子的
     * 运动补偿、自家超分会因此失效，这是无法在代码里判断的取舍，交给用户决定。
     */
    var videoEnhanceMode by pref(
        PrefKeys.videoEnhanceMode,
        VideoEnhanceMode.Off,
        save = { it.ordinal },
        restore = { VideoEnhanceMode.fromOrdinal(it) },
    )

    /** 播放结束动作。 */
    var actionAfterPlay by pref(
        PrefKeys.actionAfterPlay,
        ActionAfterPlay.PlayNext,
        save = { it.code },
        restore = { ActionAfterPlay.fromCode(it) },
    )

    /** 自定义播放快捷键（JSON 字符串）。 */
    var playerCustomShortcuts by pref(PrefKeys.playerCustomShortcuts, "")

    /**
     * 自动跳过番剧片头（默认开启）。
     *
     * 播放位置进入服务端下发的片头范围时自动定位到片头结束；用户自己拖回片头后本集不再跳。
     */
    var skipIntro by pref(PrefKeys.skipIntro, true)

    /** 自动跳过番剧片尾（默认开启），规则同 [skipIntro]。 */
    var skipOutro by pref(PrefKeys.skipOutro, true)

    /**
     * 空降助手的工作模式（默认关闭）。
     *
     * 关闭时完全不联网。开启后每播一个视频，把 BV 号和分 P 号发给所选的社区节点查一次分段
     * （不带登录凭证）：手动提示时播到分段出提示、按确认键才跳，自动跳过时播到分段直接跳过去。
     */
    var sponsorBlockMode by pref(
        PrefKeys.sponsorBlockMode,
        SponsorBlockMode.Off,
        save = { it.code },
        restore = { SponsorBlockMode.fromCode(it) },
    )

    /**
     * 空降助手要处理哪些类别的分段（位掩码）。
     *
     * 每一位对应 [SponsorCategory] 的序号，所以那个枚举的顺序不能改。默认值见 [SponsorCategory.DEFAULT_MASK]。
     */
    var sponsorBlockCategoryMask by pref(PrefKeys.sponsorBlockCategories, SponsorCategory.DEFAULT_MASK)

    /** 空降助手问哪个社区节点。 */
    var sponsorBlockServer by pref(
        PrefKeys.sponsorBlockServer,
        SponsorBlockServer.Primary,
        save = { it.code },
        restore = { SponsorBlockServer.fromCode(it) },
    )

    /**
     * 定时关闭的默认时长（分钟），0 表示关闭；[SleepTimerOption.END_OF_EPISODE] 表示播完本集停止。
     *
     * 作为「每次打开播放器时的默认值」持久化：播放器里改了定时，下一次打开播放仍按它计时。
     * 可选值见 [SleepTimerOption]，不是任意分钟数。
     */
    var sleepTimerMinutes by pref(PrefKeys.sleepTimerMinutes, 0)

    // --- 播放器 - 音频（PRD 7.1） ---

    /** 默认音频编码。 */
    var defaultAudio by pref(
        PrefKeys.defaultAudio,
        Audio.A192K,
        save = { it.code },
        restore = { Audio.fromCode(it) },
    )

    // --- 屏蔽 ---

    /** 用户黑名单（JSON 字符串，编解码在 app 侧的 `BlockRepository`）：推荐、搜索、相关视频里不再出现这些 UP 的稿件。 */
    var blockedUsers by localOnlyPref(PrefKeys.blockedUsers, "")

    // --- 播放器 - 弹幕（PRD 7.3） ---

    /** 默认弹幕类型（多选，逗号分隔的序号字符串）。 */
    var defaultDanmakuTypes by pref(
        PrefKeys.defaultDanmakuTypes,
        listOf(DanmakuType.All, DanmakuType.Rolling, DanmakuType.Top, DanmakuType.Bottom),
        save = { list -> list.joinToString(",") { it.ordinal.toString() } },
        restore = { str ->
            if (str.isEmpty()) {
                emptyList()
            } else {
                str
                    .split(",")
                    .mapNotNull { runCatching { DanmakuType.entries[it.toInt()] }.getOrNull() }
            }
        },
    )

    /** 默认弹幕大小。 */
    var defaultDanmakuScale by pref(PrefKeys.defaultDanmakuScale, 1.75f)

    /** 默认弹幕透明度。 */
    var defaultDanmakuOpacity by pref(PrefKeys.defaultDanmakuOpacity, 0.7f)

    /** 默认弹幕速度因子。 */
    var defaultDanmakuSpeedFactor by pref(PrefKeys.defaultDanmakuSpeedFactor, 1f)

    /** 默认弹幕显示区域。 */
    var defaultDanmakuArea by pref(PrefKeys.defaultDanmakuArea, 0.5f)

    /** 默认防遮挡蒙版开关。 */
    var defaultDanmakuMask by pref(PrefKeys.defaultDanmakuMask, false)

    /** 默认屏蔽彩色弹幕开关。 */
    var defaultDanmakuBlockColorfulEnabled by pref(PrefKeys.defaultDanmakuBlockColorfulEnabled, false)

    /** 默认屏蔽重复弹幕开关。 */
    var defaultDanmakuBlockRepeatEnabled by pref(PrefKeys.defaultDanmakuBlockRepeatEnabled, false)

    /** 默认账号云端屏蔽规则开关。 */
    var defaultDanmakuBlockByUserFilterEnabled by pref(PrefKeys.defaultDanmakuBlockByUserFilterEnabled, true)

    /** 默认 AI 云屏蔽等级（0 关闭，1-10 递增，直接作为 weight 阈值）。 */
    var defaultDanmakuAiCloudLevel by pref(PrefKeys.defaultDanmakuAiCloudLevel, 0)

    // --- 播放器 - 字幕（PRD 7.4） ---

    /** 默认字幕字号（SP）。 */
    var defaultSubtitleFontSize by pref(PrefKeys.defaultSubtitleFontSize, 24)

    /** 默认字幕背景透明度。 */
    var defaultSubtitleBackgroundOpacity by pref(PrefKeys.defaultSubtitleBackgroundOpacity, 0.4f)

    /** 默认字幕底部边距（DP）。 */
    var defaultSubtitleBottomPadding by pref(PrefKeys.defaultSubtitleBottomPadding, 12)

    // --- 播放器 - 界面（PRD 7.1/7.2） ---

    /** 默认播放速度。 */
    var defaultPlaySpeed by pref(
        PrefKeys.defaultPlaySpeed,
        PlaySpeed.X1,
        save = { it.code },
        restore = { PlaySpeed.fromCode(it) },
    )

    /** 显示视频详情页（关闭后点击直接播放）。 */
    var showVideoInfo by pref(PrefKeys.showVideoInfo, true)

    /** 显示常显进度条。 */
    var showPersistentSeek by pref(PrefKeys.showPersistentSeek, false)

    /**
     * 进度条上显示弹幕热力（高能进度条，默认开启）。
     *
     * 按秒统计弹幕条数画在进度条上方。弹幕是分段加载的，开着它时播放器会在后台把其余分段
     * 也取一遍（每段一个请求、串行慢速），否则热力只覆盖已经播放到的部分。
     */
    var danmakuHeatmapEnabled by pref(PrefKeys.danmakuHeatmapEnabled, true)

    /**
     * 评论列表在根评论下直接展示楼中楼预览（最多 3 条）。
     *
     * 关闭时楼中楼默认收起，只显示「展开 N 条回复」按钮，避免根评论和回复穿插在一起（#365）。
     */
    var showCommentReplyPreview by pref(PrefKeys.showCommentReplyPreview, false)

    /** 显示播放器调试信息。 */
    var showPlayerDebugInfo by pref(PrefKeys.showPlayerDebugInfo, false)

    // --- 应用界面（PRD 7.2） ---

    /** 界面缩放密度（默认 1f，app 层 init 时按屏幕宽度重新计算）。 */
    var density by pref(PrefKeys.density, 2f)

    /** 启动页（左侧导航项）。 */
    var homeLeftNavItem by pref(
        PrefKeys.homeLeftNavItem,
        LeftNaviItem.Home,
        save = { it.ordinal },
        restore = { LeftNaviItem.fromOrdinal(it) },
    )

    /** 首页置顶 Tab。 */
    var firstHomeTopNavItem by pref(
        PrefKeys.firstHomeTopNavItem,
        HomeTopNavItem.Dynamics,
        save = { it.code },
        restore = { HomeTopNavItem.fromCode(it) },
    )

    /**
     * 个人页置顶 Tab。
     *
     * 默认收藏：个人页的页签从左到右是收藏、历史、追番、稍后再看。存过的值照旧生效——以前明确选过
     * 「稍后再看」的设备还是稍后再看在前，要在设置里重新选。
     */
    var firstPersonalTopNavItem by pref(
        PrefKeys.firstPersonalTopNavItem,
        PersonalTopNavItem.Favorite,
        save = { it.ordinal },
        restore = { PersonalTopNavItem.fromOrdinal(it) },
    )

    /** 显示搜索热词。 */
    var showHotword by pref(PrefKeys.showHotword, true)

    /** 主题模式（跟随系统/深色/浅色）。 */
    var themeMode by pref(
        PrefKeys.themeMode,
        ThemeMode.FollowSystem,
        save = { it.ordinal },
        restore = { ThemeMode.fromOrdinal(it) },
    )

    // --- 存储设置（PRD 7.6） ---

    /** 缓存阈值（MB，0 = 无限制，默认无限制）。 */
    var cacheThreshold by pref(PrefKeys.cacheThreshold, 0)

    /** 缓存自动清空开关（关闭后不自动清理）。 */
    var cacheAutoClean by pref(PrefKeys.cacheAutoClean, true)

    // ===== Flow 属性（用于 Compose collectAsState 实时观察） =====

    /**
     * 主题模式 Flow（实时响应设置变更）。
     *
     * 直接映射自 [themeMode] 的内存缓存，读取即是当前值，也不需要为每次访问新建收集链。
     */
    val themeModeFlow: StateFlow<ThemeMode> =
        MappedStateFlow(delegateMap.getValue(PrefKeys.themeMode).flow) { raw ->
            ThemeMode.fromOrdinal(raw as? Int ?: 0)
        }

    /**
     * Density Flow（实时响应设置变更）。
     *
     * 直接映射自 [density] 的内存缓存，读取即是当前值，也不需要为每次访问新建收集链。
     */
    val densityFlow: StateFlow<Float> =
        MappedStateFlow(delegateMap.getValue(PrefKeys.density).flow) { raw -> raw as? Float ?: 2f }

    // ===== 初始化 =====

    /**
     * 初始化偏好设置。
     *
     * **必须在 Application.onCreate 调用**，且在依赖 Prefs 的模块初始化之前。
     *
     * 阻塞读取 DataStore 首帧数据，填充所有委托的内存缓存。
     * 读不出来时（文件损坏、磁盘读失败）按默认值继续启动：这里抛异常等于每次启动都崩。
     * 之后不再监听 DataStore 变化——所有写入都经过 [PrefDelegate.setValue]，
     * 已同步更新内存缓存，无需 collect 反向同步（且避免部分写入时的竞态）。
     *
     * @param dataStore DataStore 实例（由 Hilt 注入）。
     */
    fun init(dataStore: DataStore<Preferences>) {
        check(!initialized) { "Prefs 已经初始化，禁止重复调用 init()" }
        dataStoreRef = dataStore
        initialized = true

        val initialPrefs =
            runCatching { runBlocking { dataStore.data.first() } }
                .onFailureExceptCancellation { error ->
                    logger.error(error) { "Failed to read preferences; starting from defaults" }
                }.getOrDefault(emptyPreferences())
        delegateMap.forEach { (key, delegate) ->
            if (initialPrefs.contains(key)) {
                (delegate as PrefDelegate<Any?, Any?>).flow.value = initialPrefs[key]
            }
        }
        checkAndInitBuvid(initialPrefs)
        migratePlaintextCredentials(initialPrefs)
    }

    /**
     * 把升级前落盘的明文凭证改成密文。
     *
     * 读的时候明文照常透传，所以这不影响功能；但明文既然还在盘上，就趁启动后加密一次。
     * 放在持久化协程里做：拿密钥要碰 KeyStore，不该卡主线程的 `init`。拿不到密钥（API 21–22）就什么都不做。
     */
    private fun migratePlaintextCredentials(prefs: Preferences) {
        val plaintexts = mutableMapOf<Preferences.Key<String>, String>()
        for (credentialKey in credentialKeys) {
            val stored = prefs[credentialKey]
            if (!stored.isNullOrEmpty() && !stored.startsWith(CredentialCipher.ENCRYPTED_PREFIX)) {
                plaintexts[credentialKey] = stored
            }
        }
        if (plaintexts.isEmpty()) return
        launchPersist {
            if (!credentialCipher.isEncryptionAvailable) return@launchPersist
            dataStore.edit { stored ->
                for ((credentialKey, plain) in plaintexts) {
                    stored[credentialKey] = credentialCipher.encrypt(plain)
                }
            }
            logger.debug { "Encrypted ${plaintexts.size} credential preference(s) at rest" }
        }
    }

    /** 检查 buvid / buvid3 是否缺失，缺失则自动生成并持久化。 */
    private fun checkAndInitBuvid(prefs: Preferences) {
        if (!prefs.contains(PrefKeys.buvid) || prefs[PrefKeys.buvid].isNullOrEmpty()) {
            buvid = BuvidGenerator.generateBuvid()
        }
        if (!prefs.contains(PrefKeys.buvid3) || prefs[PrefKeys.buvid3].isNullOrEmpty()) {
            buvid3 = BuvidGenerator.generateBuvid3()
        }
    }

    /**
     * 在持久化协程作用域中执行写操作。
     *
     * 使用互斥锁保证写入串行（DataStore 内部已串行，此处做二次保护避免并发 edit）。
     */
    internal fun launchPersist(block: suspend () -> Unit) {
        scope.launch {
            persistMutex.withLock { block() }
        }
    }

    /**
     * 重置所有偏好为默认值（测试用）。
     *
     * 清空 DataStore 并重置所有委托的内存缓存为默认值。
     */
    suspend fun clear() {
        check(initialized) { "Prefs 未初始化，无法 clear" }
        dataStore.edit { it.clear() }
        delegateMap.forEach { (_, delegate) -> delegate.resetToDefault() }
    }

    /**
     * 等待所有还没写完的持久化写入结束。
     *
     * 仅供测试清理使用：删除测试用的 DataStore 文件前先调用，避免写入途中文件被删，
     * 后台写入失败后以未捕获异常的形式报到后面的测试里。
     */
    internal suspend fun awaitPendingWrites() {
        scope.coroutineContext[Job]
            ?.children
            ?.toList()
            ?.joinAll()
    }

    /** 获取指定偏好键对应的 [MutableStateFlow]（用于 Compose 观察偏好变化）。 */
    @Suppress("UNCHECKED_CAST")
    fun <T> flowOf(key: Preferences.Key<T>): MutableStateFlow<Any?>? = delegateMap[key]?.flow

    // ===== 备份 =====

    /** [density] 能取的范围，和界面设置页的调节范围一致。 */
    private const val MIN_DENSITY = 0.5f
    private const val MAX_DENSITY = 5.0f

    /**
     * 导出可以搬到别的设备上的设置：每项是 DataStore 键名加当前的值（持久化后的原值，枚举是序号）。
     *
     * 登录凭证、账号标识、设备身份和黑名单不收录，见 [localOnlyPref]。只读内存，不碰磁盘。
     * 键名排序，同一份设置每次导出的文件内容一致。
     */
    fun exportSettings(): Map<String, JsonElement> =
        delegateMap.entries
            .filter { it.key !in localOnlyKeys }
            .mapNotNull { (key, delegate) -> SettingsBackup.encode(delegate.flow.value)?.let { key.name to it } }
            .sortedBy { it.first }
            .toMap()

    /**
     * 导入设置：逐项覆盖本机的值，内存立刻生效，全部合并成一次写盘。
     *
     * 文件里有、本机不认识的键（旧版本或别的版本的偏好）跳过；值和本机这个键的类型对不上、
     * 或不是有限数时也跳过。只留在本机的键（[localOnlyPref]）即使出现在文件里也不认。
     *
     * @param settings 备份里的设置：DataStore 键名 → 值
     * @return 实际覆盖的条数
     * @throws IllegalStateException [Prefs] 还没 [init]
     */
    fun importSettings(settings: Map<String, JsonElement>): Int {
        check(initialized) { "Prefs 未初始化，无法导入设置" }
        val delegatesByKey = delegateMap.entries.associateBy { it.key.name }
        val pending = mutableListOf<Pair<Preferences.Key<*>, Any>>()
        var applied = 0
        for ((name, element) in settings) {
            val (key, delegate) = delegatesByKey[name] ?: continue
            if (key in localOnlyKeys) continue
            var raw = SettingsBackup.decode(element, delegate.flow.value) ?: continue
            // 界面缩放拉回设置页能调的范围：备份被手改过，或者来自范围不同的版本。
            // 这一项不能照别的值一样只做跳过——太大或太小都会让界面没法用，连改回去的设置页都点不到。
            if (name == PrefKeys.density.name) raw = (raw as? Float)?.coerceIn(MIN_DENSITY, MAX_DENSITY) ?: continue
            val overwritten =
                (delegate as PrefDelegate<Any, Any>).overwriteWith(raw) { persistKey, persistValue ->
                    pending.add(kotlin.Pair(persistKey, persistValue))
                }
            if (overwritten) applied++
        }
        if (pending.isNotEmpty()) {
            launchPersist {
                dataStore.edit { prefs ->
                    for ((persistKey, persistValue) in pending) {
                        prefs[persistKey as Preferences.Key<Any>] = persistValue
                    }
                }
            }
        }
        return applied
    }

    /**
     * 只留在本机的键名，供测试核对每个键都归了类。
     */
    internal fun localOnlyKeyNames(): Set<String> = localOnlyKeys.mapTo(mutableSetOf()) { it.name }

    // ===== 测试辅助 =====

    /**
     * 重置初始化状态（仅测试用）。
     *
     * 允许在单元测试中重复 [init]：
     * 1. 重置初始化标志与 DataStore 引用。
     * 2. 将所有委托的内存缓存重置为默认值。
     * 3. 保留 [delegateMap] 不清空（委托本身在 object 加载时创建，无法重建）。
     *
     * 生产代码禁止调用。
     */
    @androidx.annotation.VisibleForTesting
    fun resetForTesting() {
        initialized = false
        dataStoreRef = null
        // 测试可能换成了 JVM 密钥的加密器，还原成默认（JVM 上默认加密器拿不到密钥，等同明文）
        credentialCipher = CredentialCipher(AndroidKeyStoreSecretKeySource())
        delegateMap.forEach { (_, delegate) -> delegate.resetToDefault() }
    }
}
