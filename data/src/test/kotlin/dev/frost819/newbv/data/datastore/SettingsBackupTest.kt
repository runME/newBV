package dev.frost819.newbv.data.datastore

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Test
import kotlin.random.Random

/**
 * [SettingsBackup] 的单元测试。
 *
 * 验证五种持久化类型的编解码、类型对不上时不收，以及随便什么坏内容都不抛异常。
 */
class SettingsBackupTest {
    @Test
    fun `encode keeps the five persisted types`() {
        assertThat(SettingsBackup.encode(true)).isEqualTo(JsonPrimitive(true))
        assertThat(SettingsBackup.encode(7)).isEqualTo(JsonPrimitive(7))
        assertThat(SettingsBackup.encode(7L)).isEqualTo(JsonPrimitive(7L))
        assertThat(SettingsBackup.encode(1.5f)).isEqualTo(JsonPrimitive(1.5f))
        assertThat(SettingsBackup.encode("Web")).isEqualTo(JsonPrimitive("Web"))
    }

    @Test
    fun `encode drops what DataStore does not persist`() {
        assertThat(SettingsBackup.encode(1.5)).isNull()
        assertThat(SettingsBackup.encode(listOf("a"))).isNull()
        assertThat(SettingsBackup.encode(null)).isNull()
    }

    @Test
    fun `encode drops floats that are not finite`() {
        // JSON 里写不了 NaN 和无穷大，硬写会在序列化时抛异常
        assertThat(SettingsBackup.encode(Float.NaN)).isNull()
        assertThat(SettingsBackup.encode(Float.POSITIVE_INFINITY)).isNull()
        assertThat(SettingsBackup.encode(Float.NEGATIVE_INFINITY)).isNull()
    }

    @Test
    fun `decode reads each type the way the current value says`() {
        assertThat(SettingsBackup.decode(JsonPrimitive(true), false)).isEqualTo(true)
        assertThat(SettingsBackup.decode(JsonPrimitive(7), 0)).isEqualTo(7)
        assertThat(SettingsBackup.decode(JsonPrimitive(7), 0L)).isEqualTo(7L)
        // 整数写法的值给浮点设置也认
        assertThat(SettingsBackup.decode(JsonPrimitive(2), 0f)).isEqualTo(2f)
        assertThat(SettingsBackup.decode(JsonPrimitive("x"), "")).isEqualTo("x")
    }

    @Test
    fun `decode refuses values that do not fit the current type`() {
        assertThat(SettingsBackup.decode(JsonPrimitive("Web"), 0)).isNull()
        assertThat(SettingsBackup.decode(JsonPrimitive(1.5f), 0)).isNull()
        assertThat(SettingsBackup.decode(JsonPrimitive("1.5"), 0L)).isNull()
        // 数字、布尔的文本不该变成字符串设置
        assertThat(SettingsBackup.decode(JsonPrimitive(1), "")).isNull()
        assertThat(SettingsBackup.decode(JsonPrimitive(true), "")).isNull()
        assertThat(SettingsBackup.decode(JsonPrimitive(1), false)).isNull()
        assertThat(SettingsBackup.decode(JsonPrimitive(1), null)).isNull()
    }

    @Test
    fun `decode ignores elements that are not values`() {
        assertThat(SettingsBackup.decode(JsonArray(emptyList()), 0)).isNull()
        assertThat(SettingsBackup.decode(JsonObject(emptyMap()), "")).isNull()
        assertThat(SettingsBackup.decode(JsonNull, false)).isNull()
    }

    @Test
    fun `decode refuses floats that are not finite`() {
        assertThat(SettingsBackup.decode(JsonPrimitive("NaN"), 0f)).isNull()
        assertThat(SettingsBackup.decode(JsonPrimitive("Infinity"), 0f)).isNull()
        assertThat(SettingsBackup.decode(JsonPrimitive("-Infinity"), 0f)).isNull()
        // float 类型装不下的数会溢出成无穷大
        assertThat(SettingsBackup.decode(JsonPrimitive(1e40), 0f)).isNull()
    }

    @Test
    fun `decode survives the content that makes the number parser throw`() {
        // kotlinx 的 intOrNull / longOrNull 遇到「引号开头、后面跟数字」的内容会抛 StringIndexOutOfBounds，
        // 不是给 null。文件被手改坏成这样时只能跳过这一项。
        assertThat(SettingsBackup.decode(JsonPrimitive("\"0"), 0)).isNull()
        assertThat(SettingsBackup.decode(JsonPrimitive("\"00"), 0L)).isNull()
        assertThat(SettingsBackup.decode(JsonPrimitive("\"12abc"), 0)).isNull()
    }

    @Test
    fun `decode never throws on garbage`() {
        // 备份文件可能被手改过：各种符号、指数、超长数字混着来，结果只能是 null 或类型正确的值
        val random = Random(20261216)
        val alphabet = "0123456789.eE+-abcNaNIFity \"\\\u0000中文\t"
        val samples =
            List(2_000) {
                JsonPrimitive(
                    buildString { repeat(random.nextInt(0, 24)) { append(alphabet[random.nextInt(alphabet.length)]) } },
                )
            }
        val currents: List<Any?> = listOf(true, false, 0, 0L, 0f, "")

        for (element in samples) {
            for (current in currents) {
                val decoded = SettingsBackup.decode(element, current)
                if (decoded != null) assertThat(decoded::class).isEqualTo(current!!::class)
                if (decoded is Float) assertThat(decoded.isFinite()).isTrue()
            }
        }
    }
}
