package dev.frost819.newbv.biliapi.util

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/**
 * [AvBvConverter] 的单元测试。
 *
 * 验证 AV/BV 互转算法的 round-trip 与已知值。
 */
class AvBvConverterTest {
    @Test
    fun `av2bv converts known aid to expected bvid`() {
        assertThat(AvBvConverter.av2bv(170001L)).isEqualTo("BV17x411w7KC")
    }

    @Test
    fun `isBvId accepts BV prefix plus 10 alphanumerics`() {
        assertThat(AvBvConverter.isBvId("BV17x411w7KC")).isTrue()
        assertThat(AvBvConverter.isBvId("  BV17x411w7KC \n")).isTrue()
    }

    @Test
    fun `isBvId rejects other text`() {
        // 前缀区分大小写：小写 bv 不是合法 BV 号
        assertThat(AvBvConverter.isBvId("bv17x411w7KC")).isFalse()
        assertThat(AvBvConverter.isBvId("BV17x411w7K")).isFalse()
        assertThat(AvBvConverter.isBvId("BV17x411w7KCC")).isFalse()
        assertThat(AvBvConverter.isBvId("BV17x 411w7K")).isFalse()
        assertThat(AvBvConverter.isBvId("BV17x411w7KC 简介")).isFalse()
        assertThat(AvBvConverter.isBvId("")).isFalse()
    }

    @Test
    fun `bv2av converts known bvid to expected aid`() {
        assertThat(AvBvConverter.bv2av("BV17x411w7KC")).isEqualTo(170001L)
    }

    @Test
    fun `av2bv and bv2av round-trip preserves value`() {
        val testAids = listOf(1L, 100L, 170001L, 99999999L, 12345678L)
        for (aid in testAids) {
            val bvid = AvBvConverter.av2bv(aid)
            val recovered = AvBvConverter.bv2av(bvid)
            assertThat(recovered).isEqualTo(aid)
        }
    }

    @Test
    fun `av2bv always starts with BV`() {
        assertThat(AvBvConverter.av2bv(1L).startsWith("BV1")).isTrue()
        assertThat(AvBvConverter.av2bv(999999L).startsWith("BV1")).isTrue()
    }

    @Test
    fun `av2bv produces 12-character bvid`() {
        assertThat(AvBvConverter.av2bv(1L)).hasLength(12)
        assertThat(AvBvConverter.av2bv(999999999L)).hasLength(12)
    }
}
