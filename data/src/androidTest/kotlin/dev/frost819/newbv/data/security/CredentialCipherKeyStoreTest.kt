package dev.frost819.newbv.data.security

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore

/**
 * [CredentialCipher] 走真实 AndroidKeyStore 的用例。
 *
 * 第一版加密时自己生成 IV 传给 Cipher，JVM 单测全绿，真机上登录即崩：
 * `InvalidAlgorithmParameterException: Caller-provided IV not permitted`。KeyStore 的密钥要求加密时
 * 由它自己生成 IV，这条路径只有真机 / 模拟器能验证。
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 23)
class CredentialCipherKeyStoreTest {
    private companion object {
        const val ALIAS = "newbv_credentials_test"
    }

    @Before
    fun setUp() {
        deleteKey()
    }

    @After
    fun tearDown() {
        deleteKey()
    }

    @Test
    fun encryptsWithKeyStoreGeneratedIvAndDecryptsAcrossInstances() {
        val source = AndroidKeyStoreSecretKeySource(ALIAS)
        val first = CredentialCipher(source)
        assertThat(first.isEncryptionAvailable).isTrue()

        val plain = "SESSDATA-value,with:separators"
        val stored = first.encrypt(plain)

        assertThat(stored).startsWith(CredentialCipher.ENCRYPTED_PREFIX)
        assertThat(stored).doesNotContain(plain)
        // 新实例只凭 KeyStore 里的同一把密钥解回来：密文不是靠内存里的东西解的
        val second = CredentialCipher(AndroidKeyStoreSecretKeySource(ALIAS))
        assertThat(second.decrypt(stored)).isEqualTo(plain)
        assertThat(first.decrypt(stored)).isEqualTo(plain)
    }

    @Test
    fun samePlaintextEncryptsDifferentlyEachTime() {
        val cipher = CredentialCipher(AndroidKeyStoreSecretKeySource(ALIAS))

        assertThat(cipher.encrypt("same")).isNotEqualTo(cipher.encrypt("same"))
    }

    @Test
    fun plaintextAndEmptyValuesPassThrough() {
        val cipher = CredentialCipher(AndroidKeyStoreSecretKeySource(ALIAS))

        assertThat(cipher.encrypt("")).isEmpty()
        assertThat(cipher.decrypt("legacy-plaintext")).isEqualTo("legacy-plaintext")
    }

    private fun deleteKey() {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (keyStore.containsAlias(ALIAS)) keyStore.deleteEntry(ALIAS)
    }
}
