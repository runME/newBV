package dev.frost819.newbv.app.diagnostics

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** [DiagnosticsRedactor] 的单元测试。 */
class DiagnosticsRedactorTest {
    @Test
    fun `cookie style credentials are masked but the names kept`() {
        val text = "Cookie: SESSDATA=abc123; bili_jct=tok456; sid=789; DedeUserID=1"

        val redacted = DiagnosticsRedactor.redact(text)

        assertThat(redacted).isEqualTo("Cookie: SESSDATA=***; bili_jct=***; sid=***; DedeUserID=1")
    }

    @Test
    fun `matching is case insensitive and covers url parameters`() {
        val text = "https://example.test/x?access_key=KEY&ACCESS_TOKEN=TOK&refresh_token=R"

        assertThat(
            DiagnosticsRedactor.redact(text),
        ).isEqualTo("https://example.test/x?access_key=***&ACCESS_TOKEN=***&refresh_token=***")
    }

    @Test
    fun `bearer headers are masked`() {
        val text = "Authorization: Bearer abc.def-ghi_jkl==\nnext line"

        assertThat(DiagnosticsRedactor.redact(text)).isEqualTo("Authorization: Bearer ***\nnext line")
    }

    @Test
    fun `json credentials are masked`() {
        val text = """{"access_token":"abc","token_info":{"mid":1},"SESSDATA":"zzz"}"""

        assertThat(
            DiagnosticsRedactor.redact(text),
        ).isEqualTo("""{"access_token":"***","token_info":{"mid":1},"SESSDATA":"***"}""")
    }

    @Test
    fun `empty values and unrelated words are left alone`() {
        val text = "SESSDATA=; bili_jct= \nssid=homenet sessionid=1 csid=2 assign=3"

        assertThat(DiagnosticsRedactor.redact(text)).isEqualTo(text)
    }

    @Test
    fun `plain text without credentials is returned unchanged`() {
        val text = "======== Device ========\nModel: MIBOX4\n"

        assertThat(DiagnosticsRedactor.redact(text)).isEqualTo(text)
    }
}
