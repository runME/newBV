package dev.frost819.newbv.biliapi.repositories

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorBlockServer
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorCategory
import dev.frost819.newbv.biliapi.entity.video.sponsor.SponsorSegment
import dev.frost819.newbv.biliapi.http.SponsorBlockHttpApi
import dev.frost819.newbv.biliapi.http.SponsorBlockHttpException
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException

/**
 * [SponsorBlockRepository] 的单元测试。
 *
 * 通过 MockK 模拟 [SponsorBlockHttpApi]，验证参数原样传下去、节点「没有」与「出错」的区别。不依赖真实网络。
 */
class SponsorBlockRepositoryTest {
    private lateinit var repository: SponsorBlockRepository

    private val categories = setOf(SponsorCategory.Sponsor, SponsorCategory.Intro)

    @BeforeEach
    fun setUp() {
        mockkObject(SponsorBlockHttpApi)
        repository = SponsorBlockRepository()
    }

    @AfterEach
    fun tearDown() {
        unmockkObject(SponsorBlockHttpApi)
    }

    private fun segments(): List<SponsorSegment> =
        runBlocking {
            repository.getSkipSegments(
                bvid = "BV1oK411q7mp",
                cid = 934994900L,
                categories = categories,
                server = SponsorBlockServer.Primary,
            )
        }

    @Test
    fun `passes the request through unchanged and parses the answer`() {
        coEvery {
            SponsorBlockHttpApi.getSkipSegments(
                server = SponsorBlockServer.Primary,
                bvid = "BV1oK411q7mp",
                cid = 934994900L,
                categories = categories,
            )
        } returns
            """[{"UUID":"a","actionType":"skip","category":"sponsor","cid":"934994900","segment":[1,2],"votes":1},
                {"UUID":"b","actionType":"skip","category":"filler","cid":"934994900","segment":[5,9],"votes":1}]"""

        assertThat(segments().map { it.id }).containsExactly("a")
        coVerify(exactly = 1) { SponsorBlockHttpApi.getSkipSegments(any(), any(), any(), any()) }
    }

    @Test
    fun `a node that has nothing yields an empty list`() {
        coEvery { SponsorBlockHttpApi.getSkipSegments(any(), any(), any(), any()) } returns null

        assertThat(segments()).isEmpty()
    }

    @Test
    fun `nothing is requested when no category is wanted`() {
        assertThat(SponsorBlockRepository().getSkipSegmentsForTest(emptySet())).isEmpty()

        coVerify(exactly = 0) { SponsorBlockHttpApi.getSkipSegments(any(), any(), any(), any()) }
    }

    @Test
    fun `a body that is not an array yields an empty list instead of throwing`() {
        coEvery { SponsorBlockHttpApi.getSkipSegments(any(), any(), any(), any()) } returns """{"message":"nope"}"""

        assertThat(segments()).isEmpty()
    }

    @Test
    fun `errors are not swallowed`() {
        coEvery { SponsorBlockHttpApi.getSkipSegments(any(), any(), any(), any()) } throws
            SponsorBlockHttpException(429)

        val error = assertThrows<SponsorBlockHttpException> { segments() }

        assertThat(error.statusCode).isEqualTo(429)

        coEvery { SponsorBlockHttpApi.getSkipSegments(any(), any(), any(), any()) } throws
            IOException("connection reset")

        assertThrows<IOException> { segments() }
    }

    private fun SponsorBlockRepository.getSkipSegmentsForTest(
        categories: Collection<SponsorCategory>,
    ): List<SponsorSegment> =
        runBlocking {
            getSkipSegments(
                bvid = "BV1oK411q7mp",
                cid = 934994900L,
                categories = categories,
                server = SponsorBlockServer.Primary,
            )
        }
}
