package dev.frost819.newbv.data.datastore

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * 设置备份里单个值的编解码：DataStore 持久化的五种基本类型（Boolean / Int / Long / Float / String）↔ JSON。
 *
 * 文件里只记值、不另记类型：`64` 是整数、`2.0` 是浮点、`"Web"` 是字符串。导入时按本机这个键
 * 当前值的类型去读，读不出来（类型对不上、不是有限数）就跳过这一项——旧版本、手改过的文件都只坏一项。
 */
internal object SettingsBackup {
    /**
     * 导出用。
     *
     * @param raw 偏好当前持久化形式的值
     * @return JSON 值；不是这五种类型、或是 NaN / 无穷大的浮点数时为 null（不进文件）
     */
    fun encode(raw: Any?): JsonElement? =
        when (raw) {
            is Boolean -> JsonPrimitive(raw)
            is Int -> JsonPrimitive(raw)
            is Long -> JsonPrimitive(raw)
            is Float -> if (raw.isFinite()) JsonPrimitive(raw) else null
            is String -> JsonPrimitive(raw)
            else -> null
        }

    /**
     * 导入用。
     *
     * @param element 备份里的值
     * @param current 本机这个键当前值的类型样本，只用来定类型
     * @return 解析出的值，类型与 [current] 相同；解析不了时为 null
     */
    fun decode(
        element: JsonElement,
        current: Any?,
    ): Any? {
        val primitive = element as? JsonPrimitive ?: return null
        // kotlinx 的数字解析对个别坏内容会抛异常而不是给 null：内容以引号开头、后面跟数字的字符串
        // （`"0`）让 intOrNull / longOrNull 抛 StringIndexOutOfBounds。解析全部兜住，坏一项只坏一项。
        return when (current) {
            is Boolean -> primitive.booleanOrNull
            is Int -> parseOrNull { primitive.intOrNull }
            is Long -> parseOrNull { primitive.longOrNull }
            // "NaN"、"Infinity" 这类字面量 floatOrNull 是认的，得再挡一道
            is Float -> parseOrNull { primitive.floatOrNull }?.takeIf { it.isFinite() }
            // 只认 JSON 字符串：数字、布尔的文本不该变成字符串设置
            is String -> primitive.content.takeIf { primitive.isString }
            else -> null
        }
    }

    /** 解析出值；解析器抛了什么（见 [decode]）都按解析不了处理。 */
    private inline fun <T> parseOrNull(block: () -> T?): T? =
        try {
            block()
        } catch (error: RuntimeException) {
            null
        }
}
