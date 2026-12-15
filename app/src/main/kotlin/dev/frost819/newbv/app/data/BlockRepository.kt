package dev.frost819.newbv.app.data

import dev.frost819.newbv.biliapi.http.BiliHttpApi
import dev.frost819.newbv.biliapi.http.entity.danmaku.DanmakuFilterRule
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.data.datastore.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import javax.inject.Inject
import javax.inject.Singleton

/** 被拉黑的 UP。 */
@Serializable
data class BlockedUser(
    val mid: Long,
    val name: String,
)

/**
 * 备份文件的内容。
 *
 * 一份 JSON 装三样东西：本机的全部设置（[settings]）、本机的用户黑名单（[blockedUsers]）、账号云端的弹幕屏蔽规则
 * （[danmakuRules]，导入时逐条加回服务端）。登录凭证和本机身份不在里面，见 [Prefs.exportSettings]。
 * `version` 给以后改格式留余地：解析时只认 [BlockRepository.BACKUP_VERSION]。
 *
 * @property version 文件格式版本
 * @property app 产生文件的应用标识，便于人眼辨认
 * @property exportedAt 导出时刻（ epoch 毫秒）
 * @property settings 本机的设置：DataStore 键名 → 值。旧版本的文件没有这一项
 * @property danmakuRules 账号云端弹幕屏蔽规则
 * @property blockedUsers 本机黑名单
 */
@Serializable
data class BlockBackup(
    val version: Int,
    val app: String = "newBV",
    val exportedAt: Long = 0L,
    val settings: Map<String, JsonElement> = emptyMap(),
    val danmakuRules: List<DanmakuFilterRule> = emptyList(),
    val blockedUsers: List<BlockedUser> = emptyList(),
)

/** 导入结果。 */
data class BlockImportResult(
    /** 设置被覆盖的条数。 */
    val settingsApplied: Int,
    /** 黑名单新增的条数（已在名单里的不重复算）。 */
    val blockedUsersAdded: Int,
    /** 成功加回服务端的弹幕规则条数。 */
    val danmakuRulesAdded: Int,
    /** 服务端拒绝或请求失败的条数。 */
    val danmakuRulesFailed: Int,
    /** 未登录：弹幕规则一条都没导，只导了黑名单。 */
    val danmakuSkippedForLogin: Boolean,
)

/**
 * 用户黑名单 + 应用备份（设置、黑名单、弹幕规则）。
 *
 * 黑名单只存本机（`Prefs.blockedUsers`，JSON），不动 B 站账号的「拉黑」：那是双向的社交关系，
 * 这里只是「推荐里别再给我看」。各信息流在把条目放进状态之前先过 [filterUnblocked]，
 * 所以取消屏蔽后要刷新一次才会重新出现。
 *
 * 不是线程安全的：写都发生在主线程（设置页、播放器弹窗），读在 ViewModel 里，同在主线程。
 * [encodeBackup] 只读，可以在别的线程上调。
 */
@Singleton
class BlockRepository
    @Inject
    constructor() {
        private val logger = Loggers.get("BlockRepository")

        /** 导出时刻的时钟，测试时可替换。 */
        internal var now: () -> Long = System::currentTimeMillis

        /** 导入弹幕规则时两条之间的等待：逐条 POST 连发容易触发风控。测试时替换成不等待。 */
        internal var ruleAddDelay: suspend () -> Unit = { kotlinx.coroutines.delay(RULE_ADD_DELAY_MS) }
        private val json =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }

        private val _blockedUsers = MutableStateFlow(decodeUsers(Prefs.blockedUsers))
        val blockedUsers: StateFlow<List<BlockedUser>> = _blockedUsers.asStateFlow()

        /** mid 集合，查询用；与 [blockedUsers] 同步更新。 */
        private var blockedMids: Set<Long> = _blockedUsers.value.mapTo(mutableSetOf()) { it.mid }

        /**
         * 这个 UP 是否在黑名单里。
         *
         * @param mid UP 主 mid；null（接口没给）视为没拉黑
         */
        fun isBlocked(mid: Long?): Boolean = mid != null && mid in blockedMids

        /**
         * 拉黑一个 UP；已在内时只更新名字。
         *
         * @param mid UP 主 mid
         * @param name UP 主名字，只用于设置页展示
         */
        fun block(
            mid: Long,
            name: String,
        ) {
            if (mid <= 0L) return
            writeUsers(_blockedUsers.value.filterNot { it.mid == mid } + BlockedUser(mid = mid, name = name))
        }

        /**
         * 取消拉黑。
         *
         * @param mid UP 主 mid
         */
        fun unblock(mid: Long) {
            if (mid !in blockedMids) return
            writeUsers(_blockedUsers.value.filterNot { it.mid == mid })
        }

        /**
         * 过滤掉黑名单 UP 的条目。
         *
         * @param items 信息流条目
         * @param midOf 取条目的 UP 主 mid
         * @return 不在黑名单里的条目，顺序不变
         */
        fun <T> filterUnblocked(
            items: List<T>,
            midOf: (T) -> Long?,
        ): List<T> = if (blockedMids.isEmpty()) items else items.filterNot { midOf(it) in blockedMids }

        /**
         * 生成备份文件内容。
         *
         * @param danmakuRules 当前账号的云端弹幕规则（由调用方先拉好；没登录或拉失败就传空）
         * @param settings 本机的设置，默认取当前的全部设置
         * @return JSON 文本
         */
        fun encodeBackup(
            danmakuRules: List<DanmakuFilterRule>,
            settings: Map<String, JsonElement> = Prefs.exportSettings(),
        ): String =
            json.encodeToString(
                BlockBackup(
                    version = BACKUP_VERSION,
                    exportedAt = now(),
                    settings = settings,
                    danmakuRules = danmakuRules,
                    blockedUsers = _blockedUsers.value.sortedBy { it.mid },
                ),
            )

        /**
         * 解析备份文件。
         *
         * @param text 文件内容
         * @return 备份
         * @throws IllegalArgumentException 不是本应用的备份、版本不认识或 JSON 坏了
         */
        fun decodeBackup(text: String): BlockBackup =
            try {
                val backup = json.decodeFromString<BlockBackup>(text)
                // 老文件里没有 version 字段时会落到默认值 0，同样视为不认识
                require(backup.version == BACKUP_VERSION) { "unsupported backup version: ${backup.version}" }
                backup
            } catch (error: SerializationException) {
                throw IllegalArgumentException("not a newBV backup", error)
            }

        /**
         * 导入备份：设置覆盖本机的，黑名单合并进本机，弹幕规则逐条加回服务端（只加当前账号没有的）。
         *
         * 设置最先导入：后面的请求要用到的偏好（接口类型等）先到位。弹幕规则要登录；没登录时只导设置和黑名单。
         * 单条失败不影响其余条目，计数在结果里。
         *
         * @param backup 备份
         * @param currentRules 当前账号已有的弹幕规则，用来去重
         * @return 导入结果
         * @throws kotlinx.coroutines.CancellationException 协程被取消时原样抛出
         */
        suspend fun importBackup(
            backup: BlockBackup,
            currentRules: List<DanmakuFilterRule>,
        ): BlockImportResult {
            val settingsApplied = Prefs.importSettings(backup.settings)

            val merged =
                (
                    _blockedUsers.value +
                        backup.blockedUsers.filterNot {
                            it.mid in blockedMids
                        }
                ).distinctBy { it.mid }
            val added = merged.size - _blockedUsers.value.size
            if (added > 0) writeUsers(merged)

            val existing = currentRules.mapTo(mutableSetOf()) { it.type to it.filter }
            val toAdd = backup.danmakuRules.filter { it.filter.isNotBlank() && (it.type to it.filter) !in existing }
            if (toAdd.isEmpty() || !Prefs.isLogin) {
                return BlockImportResult(
                    settingsApplied = settingsApplied,
                    blockedUsersAdded = added,
                    danmakuRulesAdded = 0,
                    danmakuRulesFailed = 0,
                    danmakuSkippedForLogin = toAdd.isNotEmpty() && !Prefs.isLogin,
                )
            }

            var succeeded = 0
            var failed = 0
            val csrf = Prefs.biliJct
            for (rule in toAdd) {
                val (ok, message) =
                    try {
                        BiliHttpApi.addDanmakuFilterRule(type = rule.type, filter = rule.filter, csrf = csrf)
                    } catch (error: kotlinx.coroutines.CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        logger.warn(error) { "Failed to add danmaku filter rule type=${rule.type}" }
                        false to (error.message ?: "")
                    }
                if (ok) {
                    succeeded++
                } else {
                    failed++
                    logger.warn { "Danmaku filter rule rejected: type=${rule.type}, message=$message" }
                }
                ruleAddDelay()
            }
            return BlockImportResult(
                settingsApplied = settingsApplied,
                blockedUsersAdded = added,
                danmakuRulesAdded = succeeded,
                danmakuRulesFailed = failed,
                danmakuSkippedForLogin = false,
            )
        }

        private fun writeUsers(users: List<BlockedUser>) {
            val sorted = users.sortedBy { it.mid }
            _blockedUsers.update { sorted }
            blockedMids = sorted.mapTo(mutableSetOf()) { it.mid }
            Prefs.blockedUsers = json.encodeToString(sorted)
        }

        private fun decodeUsers(text: String): List<BlockedUser> =
            if (text.isBlank()) {
                emptyList()
            } else {
                // 存坏了（手改过、旧版本格式）就当空名单：这只是个推荐过滤，不值得让应用起不来
                runCatching { json.decodeFromString<List<BlockedUser>>(text) }
                    .onFailure { logger.warn { "Blocked users pref is corrupted, ignoring: ${it.message}" } }
                    .getOrDefault(emptyList())
                    .filter { it.mid > 0L }
            }

        companion object {
            /** 当前备份文件格式版本。 */
            const val BACKUP_VERSION = 1

            /** 导入时两条规则之间的间隔（毫秒）。 */
            const val RULE_ADD_DELAY_MS = 300L
        }
    }
