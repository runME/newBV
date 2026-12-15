package dev.frost819.newbv.app.viewmodel.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.frost819.newbv.app.data.BlockImportResult
import dev.frost819.newbv.app.data.BlockRepository
import dev.frost819.newbv.app.data.danmaku.DanmakuFilterRepository
import dev.frost819.newbv.biliapi.http.BiliHttpApi
import dev.frost819.newbv.biliapi.http.entity.danmaku.DanmakuFilterRule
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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

/** 拉云端规则的超时（毫秒）。 */
private const val RULES_TIMEOUT_MS = 10_000L

/**
 * 备份与恢复：把设置、黑名单和账号的弹幕屏蔽规则写成一个 JSON 文件，或从文件导回来。
 *
 * - 备份里有：全部设置、本机黑名单、账号云端的弹幕规则（要登录才拉得到）。
 * - 备份里没有：登录凭证和本机身份，换设备后要重新登录，见 [Prefs.exportSettings]。
 *
 * 供设置页「备份与恢复」使用。提示文案走 [uiEffect]，导入导出进行中用 [busy] 挡住重复点击。
 *
 * @param blockRepository 备份的读写
 * @param danmakuFilterRepository 弹幕规则缓存：导入成功后让它重新拉一次，播放器立刻用上新规则
 * @param context 写备份文件、读用户选中的文件
 */
@HiltViewModel
class BackupViewModel
    @Inject
    constructor(
        private val blockRepository: BlockRepository,
        private val danmakuFilterRepository: DanmakuFilterRepository,
        @ApplicationContext private val context: Context,
    ) : ViewModel() {
        private val logger = Loggers.get("BackupViewModel")

        private val _busy = MutableStateFlow(false)
        val busy: StateFlow<Boolean> = _busy.asStateFlow()

        private val _uiEffect = MutableSharedFlow<String>(extraBufferCapacity = 4)
        val uiEffect: SharedFlow<String> = _uiEffect.asSharedFlow()

        /** 把备份文本写进文件；返回给用户看的路径。测试时替换。 */
        internal var backupFileWriter: (String) -> String = { text -> writeBackupFile(text).absolutePath }

        /** 读用户选中的文件。测试时替换。 */
        internal var backupReader: suspend (Uri) -> String = { uri -> readBackupFile(uri) }

        /**
         * 导出备份：先拉当前账号的云端弹幕规则（没登录或失败就没有这一部分），再写文件。
         */
        fun exportBackup() {
            if (_busy.value) return
            _busy.value = true
            viewModelScope.launch(Dispatchers.IO) {
                val rules = fetchCurrentRules()
                val path = runCatching { backupFileWriter(blockRepository.encodeBackup(rules)) }
                _busy.value = false
                path
                    .onSuccess { _uiEffect.emit("已导出备份：$it") }
                    .onFailure { error ->
                        logger.warn(error) { "Export backup failed" }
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
            viewModelScope.launch {
                val message =
                    runCatching {
                        // 读文件走 IO；合并黑名单留在主线程，和设置页、播放器弹窗的写在同一条线程上（见 BlockRepository）
                        val backup = withContext(Dispatchers.IO) { blockRepository.decodeBackup(backupReader(uri)) }
                        val result = blockRepository.importBackup(backup, fetchCurrentRules())
                        if (result.danmakuRulesAdded > 0) danmakuFilterRepository.prefetch()
                        describe(result)
                    }.onFailureExceptCancellation { error ->
                        logger.warn(error) { "Import backup failed" }
                    }.getOrElse { error -> "导入失败：${error.message ?: "文件格式不对"}" }
                _busy.value = false
                _uiEffect.emit(message)
            }
        }

        /** 把导入结果说成人话：导进来了哪几样，用「；」隔开。 */
        internal fun describe(result: BlockImportResult): String {
            val parts = mutableListOf<String>()
            if (result.settingsApplied > 0) parts += "设置导入 ${result.settingsApplied} 项"
            if (result.blockedUsersAdded > 0) parts += "黑名单新增 ${result.blockedUsersAdded} 个"
            when {
                result.danmakuSkippedForLogin -> parts += "弹幕规则需要登录后才能导入"
                result.danmakuRulesAdded > 0 && result.danmakuRulesFailed > 0 ->
                    parts += "弹幕规则导入 ${result.danmakuRulesAdded} 条，${result.danmakuRulesFailed} 条失败"
                result.danmakuRulesAdded > 0 -> parts += "弹幕规则导入 ${result.danmakuRulesAdded} 条"
                result.danmakuRulesFailed > 0 -> parts += "弹幕规则全部导入失败（${result.danmakuRulesFailed} 条）"
                // 旧版本的备份不带设置，什么都没导进来时说一声
                parts.isEmpty() -> parts += "没有新的内容"
            }
            return parts.joinToString("；")
        }

        /** 拉当前账号的云端弹幕规则；没登录、超时或失败都按「没有规则」处理，备份照常导出 / 导入。 */
        private suspend fun fetchCurrentRules(): List<DanmakuFilterRule> =
            if (!Prefs.isLogin) {
                emptyList()
            } else {
                runCatching { withTimeout(RULES_TIMEOUT_MS) { BiliHttpApi.getDanmakuFilterRules() } }
                    .onFailureExceptCancellation { error ->
                        logger.warn(error) { "Danmaku filter rules unavailable, continuing without them" }
                    }.getOrDefault(emptyList())
            }

        /** 写到应用的外部下载目录（不需要存储权限；电视上用文件管理器能直接看到）。 */
        private fun writeBackupFile(text: String): File {
            val dir = context.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
            val stamp =
                SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                    .format(Date(blockRepository.now()))
            return File(dir, "newbv-backup-$stamp.json").apply { writeText(text, Charsets.UTF_8) }
        }

        private fun readBackupFile(uri: Uri): String =
            requireNotNull(context.contentResolver.openInputStream(uri)) { "无法打开所选文件" }
                .use { it.readBytes().toString(Charsets.UTF_8) }
    }
