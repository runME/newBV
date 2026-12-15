package dev.frost819.newbv.biliapi.entity.video.sponsor

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/**
 * 空降助手的类别掩码、分段与节点的单元测试。
 *
 * 类别的位掩码存在用户偏好里：每一位对应枚举序号，序号一变用户存的偏好就对不上，所以默认值与往返都要钉住。
 */
class SponsorCategoryTest {
    @Test
    fun `default mask selects the six conservative categories`() {
        // 与其它客户端的默认值一致；非音乐片段、无意义片段、会员专享提示容易误伤正文，默认不勾
        assertThat(SponsorCategory.fromMask(SponsorCategory.DEFAULT_MASK)).containsExactly(
            SponsorCategory.Sponsor,
            SponsorCategory.Intro,
            SponsorCategory.Outro,
            SponsorCategory.SelfPromo,
            SponsorCategory.Interaction,
            SponsorCategory.Preview,
        )
    }

    @Test
    fun `every category occupies its own bit`() {
        val all = SponsorCategory.entries.fold(0) { acc, category -> acc or category.mask }

        assertThat(Integer.bitCount(all)).isEqualTo(SponsorCategory.entries.size)
        assertThat(SponsorCategory.fromMask(all)).containsExactlyElementsIn(SponsorCategory.entries)
        assertThat(SponsorCategory.fromMask(0)).isEmpty()
        // 不认识的位（以后新增的类别）不影响已知的
        assertThat(SponsorCategory.fromMask(all or (1 shl 30))).containsExactlyElementsIn(SponsorCategory.entries)
    }

    @Test
    fun `the bit of a category follows its position in the enum`() {
        // 前六个类别的顺序与位已经随备份文件发出去过：不能重排
        assertThat(SponsorCategory.entries.map { it.code })
            .containsExactly(
                "sponsor",
                "intro",
                "outro",
                "selfpromo",
                "interaction",
                "preview",
                "music_offtopic",
                "filler",
                "exclusive_access",
            ).inOrder()
        assertThat(SponsorCategory.Sponsor.mask).isEqualTo(1)
        assertThat(SponsorCategory.Intro.mask).isEqualTo(2)
        assertThat(SponsorCategory.Preview.mask).isEqualTo(32)
        assertThat(SponsorCategory.Filler.mask).isEqualTo(128)
    }

    @Test
    fun `fromCode finds known categories and rejects the rest`() {
        assertThat(SponsorCategory.fromCode("selfpromo")).isEqualTo(SponsorCategory.SelfPromo)
        assertThat(SponsorCategory.fromCode("SelfPromo")).isNull()
        assertThat(SponsorCategory.fromCode("sponsor ")).isNull()
        assertThat(SponsorCategory.fromCode("")).isNull()
    }

    @Test
    fun `a segment is half open and lasts from start to end`() {
        val segment = SponsorSegment("a", SponsorCategory.Sponsor, startMs = 1_000L, endMs = 2_500L)

        assertThat(segment.durationMs).isEqualTo(1_500L)
        assertThat(segment.contains(999L)).isFalse()
        assertThat(segment.contains(1_000L)).isTrue()
        assertThat(segment.contains(2_499L)).isTrue()
        assertThat(segment.contains(2_500L)).isFalse()
    }

    @Test
    fun `a segment without a recorded duration fits any cut of the video`() {
        val segment = SponsorSegment("a", SponsorCategory.Sponsor, startMs = 0L, endMs = 5_000L)

        assertThat(segment.matchesDuration(0L)).isTrue()
        assertThat(segment.matchesDuration(600_000L)).isTrue()
    }

    @Test
    fun `a recorded duration must match the real one within two seconds`() {
        val segment =
            SponsorSegment(
                "a",
                SponsorCategory.Sponsor,
                startMs = 0L,
                endMs = 5_000L,
                videoDurationMs = 600_000L,
            )

        assertThat(segment.matchesDuration(600_000L)).isTrue()
        assertThat(segment.matchesDuration(602_000L)).isTrue()
        assertThat(segment.matchesDuration(598_000L)).isTrue()
        // 视频被重新剪辑过：分段的起止已经不可信
        assertThat(segment.matchesDuration(602_001L)).isFalse()
        // 播放器还不知道总时长（0）时也不能当成匹配
        assertThat(segment.matchesDuration(0L)).isFalse()
    }

    @Test
    fun `servers restore from their code`() {
        assertThat(SponsorBlockServer.fromCode(0)).isEqualTo(SponsorBlockServer.Primary)
        assertThat(SponsorBlockServer.fromCode(1)).isEqualTo(SponsorBlockServer.Backup)
        assertThat(SponsorBlockServer.fromCode(2)).isEqualTo(SponsorBlockServer.Primary)
        assertThat(SponsorBlockServer.fromCode(-1)).isEqualTo(SponsorBlockServer.Primary)
        assertThat(SponsorBlockServer.entries.map { it.baseUrl }).containsNoDuplicates()
        // 接口前缀不带末尾的斜杠：请求路径是按 "${baseUrl}/skipSegments" 拼的
        SponsorBlockServer.entries.forEach { server ->
            assertThat(server.baseUrl.endsWith("/")).isFalse()
            assertThat(server.baseUrl).startsWith("https://")
        }
    }
}
