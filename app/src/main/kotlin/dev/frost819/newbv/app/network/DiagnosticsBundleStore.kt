package dev.frost819.newbv.app.network

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 诊断包来源：按需生成诊断包并列出已生成的，供 [HttpServer] 的导出 / 下载路由使用。
 *
 * 诊断包是一个 zip，收录设备信息、编解码能力、网络诊断和近期日志，用来排查特定机型的
 * 问题（如小米电视 4A 播放 4K 失败、TCL 电视安装失败）。登录凭证不在包里。
 * 实现见 `DiagnosticsCollector`。
 */
interface DiagnosticsBundleStore {
    /**
     * 生成一份新的诊断包。
     *
     * 会跑 logcat / getprop / 网络探测，耗时数秒，须在后台线程调用。
     *
     * @return 生成的 zip；失败返回 null，原因由实现记日志
     */
    fun create(): File?

    /**
     * 已生成的诊断包，按修改时间降序。
     *
     * @return 文件列表；目录不存在或读不了时为空
     */
    fun list(): List<File>

    companion object {
        /** 诊断包文件名前缀。 */
        const val FILE_PREFIX = "newbv_diagnostics_"

        /** 诊断包文件名后缀。 */
        const val FILE_SUFFIX = ".zip"

        /** `newbv_diagnostics_<yyyyMMdd>-<HHmmss>.zip`，同一秒内再生成时带 `_<序号>`：下载路由只放行这个形状。 */
        private val FILE_NAME_PATTERN =
            Regex("^${Regex.escape(FILE_PREFIX)}[0-9]{8}-[0-9]{6}(_[0-9]+)?\\${FILE_SUFFIX}$")

        /**
         * 文件名是否符合诊断包命名。
         *
         * 下载路由按名字找文件，白名单要严：不允许路径分隔符、`..` 和任何其它形状的名字。
         */
        fun isBundleFileName(name: String): Boolean = FILE_NAME_PATTERN.matches(name)

        /**
         * 用本地时间拼出诊断包文件名，如 `newbv_diagnostics_20261215-010203.zip`。
         *
         * @param time 生成时刻
         */
        fun fileNameFor(time: Date): String =
            FILE_PREFIX + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(time) + FILE_SUFFIX
    }
}
