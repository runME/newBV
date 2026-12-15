package dev.frost819.newbv.app.diagnostics

/**
 * 诊断包脱敏：把形如 `SESSDATA=xxx`、`"access_token":"xxx"`、`Authorization: Bearer xxx` 的凭证值替换为 `***`。
 *
 * 应用日志本身按规范不带凭证（AGENTS.md §3.5），但诊断包还收录 logcat、getprop
 * 这些不完全受控的输出，这里是写包前的最后一道闸。替换只动值，保留键名，便于看出那里曾经有过什么。
 */
internal object DiagnosticsRedactor {
    private const val MASK = "***"

    /** B 站登录凭证的 cookie / 参数名；`sid` 是独立的 cookie 名，前面要求词边界以免误伤 `ssid=` 之类。 */
    private const val CREDENTIAL_NAMES = "SESSDATA|bili_jct|access_token|refresh_token|access_key|sid"

    /**
     * `name=value`：值到分号、空白、引号、`&`（URL 里下一个参数的分隔）或行尾为止；
     * 值为空（`name=;`）的不动，免得把正常的空 cookie 标成凭证。
     */
    private val COOKIE_PATTERN = Regex("""(?i)\b($CREDENTIAL_NAMES)=(?!;|&|\s|$)[^;\s"'<>&]+""")

    /** `Authorization: Bearer xxx`（局域网日志服务、上传接口用的请求头）。 */
    private val BEARER_PATTERN = Regex("""(?i)(Authorization\s*:\s*Bearer\s+)[A-Za-z0-9._~+/=-]+""")

    /** JSON 里的 `"access_token":"xxx"`。 */
    private val JSON_PATTERN = Regex("""(?i)("(?:$CREDENTIAL_NAMES)"\s*:\s*")[^"]+(")""")

    /**
     * 对一段文本脱敏。
     *
     * @param text 原文
     * @return 替换了凭证值的文本；没有命中时返回原文
     */
    fun redact(text: String): String {
        var result =
            COOKIE_PATTERN.replace(text) { match ->
                "${match.groupValues[1]}=$MASK"
            }
        result = JSON_PATTERN.replace(result) { match -> "${match.groupValues[1]}$MASK${match.groupValues[2]}" }
        result = BEARER_PATTERN.replace(result) { match -> "${match.groupValues[1]}$MASK" }
        return result
    }
}
