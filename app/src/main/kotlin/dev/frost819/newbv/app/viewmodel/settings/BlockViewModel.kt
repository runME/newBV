package dev.frost819.newbv.app.viewmodel.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.frost819.newbv.app.data.BlockImportResult
import dev.frost819.newbv.app.data.BlockRepository
import dev.frost819.newbv.app.data.BlockedUser
import dev.frost819.newbv.app.data.danmaku.DanmakuFilterRepository
import dev.frost819.newbv.biliapi.http.BiliHttpApi
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.core.util.onFailureExceptCancellation
import dev.frost819.newbv.data.datastore.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

/** 拉云端规则的超时（毫秒）。 */
private const val RULES_TIMEOUT_MS = 10_000L

/**
 * 屏蔽管理：用户黑名单的增删，以及「黑名单 + 云端弹幕规则」的导出 / 导入。
 *
 * 供两处使用：播放器的交互弹窗（拉黑当前 UP）和设置页「屏蔽管理」。提示文案走 [uiEffect]，
 * 导入导出进行中用 [busy] 挡住重复点击。
 *
 * @param blockRepository 黑名单与备份
 * @param danmakuFilterRepository 弹幕规则缓存：导入成功后让它重新拉一次，播放器立刻用上新规则
 * @param context 写备份文件、读用户选中的文件
 */
@HiltViewModel
class BlockViewModel
    @Inject
    constructor(
        private val blockRepository: BlockRepository,
        private val danmakuFilterRepository: DanmakuFilterRepository,
        @ApplicationContext private val context: Context,
    ) : ViewModel() {
        private val logger = Loggers.get("BlockViewModel")

        /** 黑名单，按 mid 升序。 */
        val blockedUsers: StateFlow<List<BlockedUser>> = blockRepository.blockedUsers

        private val _busy = MutableStateFlow(false)
        val busy: StateFlow<Boolean> = _busy.asStateFlow()

        private val _uiEffect = MutableSharedFlow<String>(extraBufferCapacity = 4)
        val uiEffect: SharedFlow<String> = _uiEffect.asSharedFlow()

        /** 把备份文本写进文件；返回给用户看的路径。测试时替换。 */
        internal var backupFileWriter: (String) -> String = { text -> writeBackupFile(text).absolutePath }

        /** 读用户选中的文件。测试时替换。 */
        internal var backupReader: suspend (Uri) -> String = { uri -> readBackupFile(uri) }

        /** 这个 UP 是否在黑名单里。 */
        fun isBlocked(mid: Long?): Boolean = blockRepository.isBlocked(mid)

        /**
         * 拉黑 / 取消拉黑一个 UP。
         *
         * @param mid UP 主 mid
         * @param name UP 主名字，只用于设置页展示
         * @return 操作后是否在黑名单里
         */
        fun toggleBlock(
            mid: Long,
            name: String,
        ): Boolean {
            if (mid <= 0L) return false
            if (blockRepository.isBlocked(mid)) {
                blockRepository.unblock(mid)
                return false
            }
            blockRepository.block(mid = mid, name = name)
            return true
        }

        /**
         * 取消拉黑。
         *
         * @param mid UP 主 mid
         */
        fun unblock(mid: Long) = blockRepository.unblock(mid)

        /**
         * 导出备份：先拉当前账号的云端弹幕规则（没登录或失败就只导黑名单），再写文件。
         */
        fun exportBackup() {
            if (_busy.value) return
            _busy.value = true
            viewModelScope.launch(Dispatchers.IO) {
                val rules =
                    if (Prefs.isLogin) {
                        runCatching { withTimeout(RULES_TIMEOUT_MS) { BiliHttpApi.getDanmakuFilterRules() } }
                            .onFailure {
                                logger.warn { "Export: danmaku rules unavailable, exporting blacklist only: $it" }
                            }.getOrDefault(emptyList())
                    } else {
                        emptyList()
                    }
                val path = runCatching { backupFileWriter(blockRepository.encodeBackup(rules)) }
                _busy.value = false
                path
                    .onSuccess { _uiEffect.emit("已导出屏蔽备份：$it") }
                    .onFailure { error ->
                        logger.warn(error) { "Export block backup failed" }
                        _uiEffect.emit("导出失败：${error.message ?: "未知错误"}")
                    }
            }
        }

        /**
         * 导入备份。
         *
         * @param uri 用户选中的文件
         */
        fun importBackup(uri: Uri) {
            if (_busy.value) return
            _busy.value = true
            viewModelScope.launch(Dispatchers.IO) {
                val message =
                    runCatching {
                        val backup = blockRepository.decodeBackup(backupReader(uri))
                        val currentRules =
                            if (Prefs.isLogin) {
                                runCatching { withTimeout(RULES_TIMEOUT_MS) { BiliHttpApi.getDanmakuFilterRules() } }
                                    .getOrDefault(emptyList())
                            } else {
                                emptyList()
                            }
                        val result = blockRepository.importBackup(backup, currentRules)
                        if (result.danmakuRulesAdded > 0) danmakuFilterRepository.prefetch()
                        describe(result)
                    }.onFailureExceptCancellation { error ->
                        logger.warn(error) { "Import block backup failed" }
                    }.getOrElse { error -> "导入失败：${error.message ?: "文件格式不对"}" }
                _busy.value = false
                _uiEffect.emit(message)
            }
        }

        /** 把导入结果说成人话。 */
        internal fun describe(result: BlockImportResult): String =
            buildString {
                if (result.blockedUsersAdded > 0) append("黑名单新增 ${result.blockedUsersAdded} 个；")
                when {
                    result.danmakuSkippedForLogin -> append("弹幕规则需要登录后才能导入")
                    result.danmakuRulesAdded > 0 && result.danmakuRulesFailed > 0 ->
                        append("弹幕规则导入 ${result.danmakuRulesAdded} 条，${result.danmakuRulesFailed} 条失败")
                    result.danmakuRulesAdded > 0 -> append("弹幕规则导入 ${result.danmakuRulesAdded} 条")
                    result.danmakuRulesFailed > 0 -> append("弹幕规则全部导入失败（${result.danmakuRulesFailed} 条）")
                    result.blockedUsersAdded == 0 -> append("没有新的内容")
                }
            }

        /** 写到应用的外部下载目录（不需要存储权限；电视上用文件管理器能直接看到）。 */
        private fun writeBackupFile(text: String): File {
            val dir = context.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
            val stamp =
                SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                    .format(Date(blockRepository.now()))
            return File(dir, "newbv-block-backup-$stamp.json").apply { writeText(text, Charsets.UTF_8) }
        }

        private fun readBackupFile(uri: Uri): String =
            requireNotNull(context.contentResolver.openInputStream(uri)) { "无法打开所选文件" }
                .use { it.readBytes().toString(Charsets.UTF_8) }
    }
