package dev.frost819.newbv.data.security

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * [CredentialCipher] 的单元测试：用普通 AES 密钥走一遍加解密，覆盖退化路径（没密钥、旧明文、坏密文）。
 * AndroidKeyStore 那一侧（[AndroidKeyStoreSecretKeySource]）Robolectric 没有，只能在真机上验证。
 */
class CredentialCipherTest {
    private val key: SecretKey =
        KeyGenerator
            .getInstance("AES")
            .apply { init(256) }
            .generateKey()

    @Test
    fun `round-trips arbitrary text`() {
        val cipher = CredentialCipher { key }
        for (text in listOf("SESSDATA值", "", " a,b:c ", "😀", "x".repeat(5_000))) {
            assertThat(cipher.decrypt(cipher.encrypt(text))).isEqualTo(text)
        }
    }

    @Test
    fun `ciphertext carries the prefix and does not contain the plaintext`() {
        val cipher = CredentialCipher { key }
        val stored = cipher.encrypt("secret-sessdata")
        assertThat(stored).startsWith(CredentialCipher.ENCRYPTED_PREFIX)
        assertThat(stored).doesNotContain("secret-sessdata")
    }

    @Test
    fun `each encryption uses a fresh iv`() {
        val cipher = CredentialCipher { key }
        assertThat(cipher.encrypt("same")).isNotEqualTo(cipher.encrypt("same"))
    }

    @Test
    fun `without a key values are stored as plaintext and read back unchanged`() {
        val cipher = CredentialCipher { null }
        assertThat(cipher.isEncryptionAvailable).isFalse()
        assertThat(cipher.encrypt("plain")).isEqualTo("plain")
        assertThat(cipher.decrypt("plain")).isEqualTo("plain")
    }

    @Test
    fun `legacy plaintext written by older versions is read as is`() {
        val cipher = CredentialCipher { key }
        assertThat(cipher.decrypt("legacy-sessdata")).isEqualTo("legacy-sessdata")
    }

    @Test
    fun `ciphertext that cannot be decrypted reads as empty instead of throwing`() {
        val cipher = CredentialCipher { key }
        val stored = cipher.encrypt("secret")
        val tampered = stored.dropLast(2) + "AA"
        assertThat(cipher.decrypt(tampered)).isEmpty()
        assertThat(cipher.decrypt(CredentialCipher.ENCRYPTED_PREFIX)).isEmpty()
        assertThat(cipher.decrypt(CredentialCipher.ENCRYPTED_PREFIX + "???")).isEmpty()
        assertThat(cipher.decrypt(CredentialCipher.ENCRYPTED_PREFIX + "AAAA:")).isEmpty()
    }

    @Test
    fun `a different key cannot read the ciphertext`() {
        val otherKey =
            KeyGenerator
                .getInstance("AES")
                .apply { init(256) }
                .generateKey()
        val stored = CredentialCipher { key }.encrypt("secret")
        assertThat(CredentialCipher { otherKey }.decrypt(stored)).isEmpty()
    }

    @Test
    fun `encrypted value without a key reads as empty`() {
        val stored = CredentialCipher { key }.encrypt("secret")
        assertThat(CredentialCipher { null }.decrypt(stored)).isEmpty()
    }

    @Test
    fun `the key is only resolved once`() {
        var calls = 0
        val cipher =
            CredentialCipher {
                calls++
                key
            }
        cipher.encrypt("a")
        cipher.decrypt(cipher.encrypt("b"))
        assertThat(calls).isEqualTo(1)
    }

    @Test
    fun `encrypt never throws when the cipher rejects the key`() {
        // 真机上 AndroidKeyStore 拒绝调用方提供的 IV 时抛 InvalidAlgorithmParameterException，
        // 走的就是这条兜底：写凭证的 PrefDelegate.setValue 在主线程上，抛出去整个应用就没了
        val unusable =
            object : SecretKey {
                override fun getAlgorithm(): String = "AES"

                override fun getFormat(): String? = null

                override fun getEncoded(): ByteArray? = null
            }
        val cipher = CredentialCipher { unusable }

        assertThat(cipher.isEncryptionAvailable).isTrue()
        assertThat(cipher.encrypt("plain-value")).isEqualTo("plain-value")
    }
}
