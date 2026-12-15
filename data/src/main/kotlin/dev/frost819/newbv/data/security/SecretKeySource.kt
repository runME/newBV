package dev.frost819.newbv.data.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.core.util.onFailureExceptCancellation
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * 对称密钥的来源。
 *
 * 实现负责首次生成、之后取出同一把密钥；拿不到时返回 null（API 21–22 的 AndroidKeyStore 不支持 AES、
 * KeyStore 损坏、硬件不可用），[CredentialCipher] 退回明文，功能照常、只是落盘不加密。
 * 抽成接口是为了能在 JVM 单测里塞一把普通 AES 密钥（Robolectric 没有 AndroidKeyStore）。
 */
fun interface SecretKeySource {
    /** 取出或生成密钥；不可用时为 null。 */
    fun getOrCreateKey(): SecretKey?
}

/**
 * AndroidKeyStore 里的 AES-256-GCM 密钥：密钥材料由系统保管、不出设备，API 23 起可用。
 *
 * 同一个 [alias] 在同一台设备上始终得到同一把密钥；密钥不进备份，所以换机 / 恢复备份后密文解不开——
 * 这正是「凭证不进备份」（`res/xml/backup_rules.xml` 与 `data_extraction_rules.xml` 排除了偏好文件）要配套的原因：
 * 否则恢复出来的偏好里只有解不开的密文。
 */
class AndroidKeyStoreSecretKeySource(
    private val alias: String = DEFAULT_ALIAS,
) : SecretKeySource {
    private val logger = Loggers.get("AndroidKeyStoreSecretKeySource")

    override fun getOrCreateKey(): SecretKey? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
        return runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
            (keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey
                ?: KeyGenerator
                    .getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
                    .apply {
                        init(
                            KeyGenParameterSpec
                                .Builder(
                                    alias,
                                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                                ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                                .setKeySize(KEY_SIZE_BITS)
                                .build(),
                        )
                    }.generateKey()
        }.onFailureExceptCancellation { error ->
            // 不带任何密文 / 明文：只记原因，用户看到的现象是凭证按明文落盘
            logger.warn(error) { "AndroidKeyStore unavailable, credentials stay unencrypted" }
        }.getOrNull()
    }

    private companion object {
        const val ANDROID_KEY_STORE = "AndroidKeyStore"

        /** 与其它密钥区分开；将来要换算法 / 轮换，换别名即可（旧密文解不开会被当作未登录）。 */
        const val DEFAULT_ALIAS = "newbv_credentials_v1"

        const val KEY_SIZE_BITS = 256
    }
}
