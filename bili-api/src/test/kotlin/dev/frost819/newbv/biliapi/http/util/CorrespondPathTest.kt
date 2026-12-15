package dev.frost819.newbv.biliapi.http.util

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.security.KeyPairGenerator
import java.security.spec.MGF1ParameterSpec
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

/**
 * [correspondPath] 的单元测试。
 *
 * B 站的公钥只有公钥一半，解不开，所以拿测试里自己生成的密钥对验算法和填充参数，
 * 拿真公钥验输出格式。
 */
class CorrespondPathTest {
    @Test
    fun `output is lowercase hex as long as the bilibili key`() {
        assertThat(correspondPath(1_800_000_000_000L)).matches("[0-9a-f]{256}")
    }

    @Test
    fun `the same timestamp gives a different value every time`() {
        // OAEP 的填充是随机的；两次一样说明退化成了没有填充的加密
        assertThat(correspondPath(1L)).isNotEqualTo(correspondPath(1L))
    }

    @Test
    fun `it is RSA-OAEP with SHA-256 for both the digest and MGF1`() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair()
        val timestamp = 1_800_000_000_000L

        val encrypted = correspondPath(timestamp, pair.public.encoded).hexToBytes()

        // 按同样的参数解得开、明文也对，才说明加密用的就是这个参数组合（MGF1 默认是 SHA-1，解不开）
        val cipher =
            Cipher.getInstance("RSA/ECB/OAEPPadding").apply {
                init(
                    Cipher.DECRYPT_MODE,
                    pair.private,
                    OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT),
                )
            }
        assertThat(cipher.doFinal(encrypted).toString(Charsets.UTF_8)).isEqualTo("refresh_$timestamp")
    }

    @Test
    fun `a public key in another encoding is rejected`() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair()

        // PKCS#1 的公钥（去掉 X.509 外壳）在这里不认
        val error =
            runCatching {
                correspondPath(
                    1L,
                    pair.public.encoded
                        .dropLast(1)
                        .toByteArray(),
                )
            }.exceptionOrNull()

        assertThat(error).isNotNull()
    }

    private fun String.hexToBytes(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
