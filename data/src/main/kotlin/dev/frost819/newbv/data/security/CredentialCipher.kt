package dev.frost819.newbv.data.security

import dev.frost819.newbv.core.log.Loggers
import dev.frost819.newbv.core.util.onFailureExceptCancellation
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * 登录凭证落盘的加解密：AES-256-GCM，密钥来自 [SecretKeySource]（生产是 AndroidKeyStore）。
 *
 * 落盘格式 `enc:v1:<base64 iv>:<base64 密文>`，带前缀是为了让旧版本写的明文能原样读回：
 * 没有前缀就当明文（兼容升级上来的用户，以及 API 21–22 / KeyStore 不可用时的退化路径），
 * 下次写入自动变成密文。解不开的密文（密钥被清、备份恢复到别的设备）读成空串——相当于未登录，
 * 不能抛异常：读凭证的地方在每次请求的拦截器里。
 *
 * 密钥只取一次、解密结果按密文缓存：`Prefs.sessData` 每个 HTTP 请求都要读，不能每次都做一遍 GCM。
 * 密文只在写入时变化，缓存一条就够。
 *
 * @param keySource 密钥来源；测试里给一把普通 AES 密钥
 */
class CredentialCipher(
    private val keySource: SecretKeySource,
) {
    private val logger = Loggers.get("CredentialCipher")

    @Volatile
    private var cachedKey: SecretKey? = null

    @Volatile
    private var keyResolved = false

    @Volatile
    private var decryptCache: Pair<String, String>? = null

    /** 现在能否加密（密钥拿得到）。 */
    val isEncryptionAvailable: Boolean
        get() = key() != null

    /**
     * 加密；拿不到密钥、明文为空或加密失败时原样返回。
     *
     * IV 必须由 Cipher 自己生成（`init` 不传 IV，再从 [Cipher.getIV] 取）：AndroidKeyStore 的密钥
     * 默认不允许调用方提供 IV，传了会抛 `Caller-provided IV not permitted`——真机上登录时写凭证就是这么崩的。
     * 解密时把落盘的 IV 传回去是允许的。
     *
     * 不抛异常：写凭证的 [dev.frost819.newbv.data.datastore.PrefDelegate.setValue] 跑在主线程上，
     * 这里抛出去整个应用就没了，宁可这一条按明文落盘。
     *
     * @param plain 明文
     * @return `enc:v1:` 前缀的密文，或原明文
     */
    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return plain
        val key = key() ?: return plain
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val ciphertext = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            PREFIX + encode(cipher.iv) + SEPARATOR + encode(ciphertext)
        }.onFailureExceptCancellation { error ->
            // 不记明文，也不记异常消息里可能带的数据：只说加密失败
            logger.warn(error) { "Credential encryption failed; storing as-is" }
        }.getOrDefault(plain)
    }

    /**
     * 解密；没有前缀的值当明文原样返回，解不开的密文返回空串。
     *
     * @param stored 落盘的值
     * @return 明文；密文无效时为空串
     */
    fun decrypt(stored: String): String {
        if (!stored.startsWith(PREFIX)) return stored
        decryptCache?.let { (raw, plain) ->
            if (raw == stored) return plain
        }
        val plain =
            if (stored == PREFIX) {
                ""
            } else {
                val key = key()
                if (key == null) {
                    // 密钥拿不到却看到了密文：只能是备份恢复到 API 21–22 的设备，或 KeyStore 坏了
                    logger.warn { "Encrypted credential without a key; treating as empty" }
                    ""
                } else {
                    decryptWith(key, stored)
                }
            }
        decryptCache = stored to plain
        return plain
    }

    private fun decryptWith(
        key: SecretKey,
        stored: String,
    ): String =
        runCatching {
            val (ivPart, ciphertextPart) = stored.removePrefix(PREFIX).split(SEPARATOR, limit = 2)
            require(ciphertextPart.isNotEmpty()) { "missing ciphertext" }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_LENGTH_BITS, decode(ivPart)))
            String(cipher.doFinal(decode(ciphertextPart)), Charsets.UTF_8)
        }.onFailureExceptCancellation {
            // 不记密文本身，也不记异常消息里可能带的数据：只说解不开
            logger.warn { "Stored credential cannot be decrypted; treating as empty" }
        }.getOrDefault("")

    @Synchronized
    private fun key(): SecretKey? {
        if (!keyResolved) {
            cachedKey = keySource.getOrCreateKey()
            keyResolved = true
        }
        return cachedKey
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun encode(bytes: ByteArray): String = Base64.Default.encode(bytes)

    @OptIn(ExperimentalEncodingApi::class)
    private fun decode(text: String): ByteArray = Base64.Default.decode(text)

    companion object {
        /** 落盘前缀：有它才是密文；Prefs 用它判断升级上来的值是不是明文。 */
        const val ENCRYPTED_PREFIX = "enc:v1:"

        private const val PREFIX = ENCRYPTED_PREFIX

        private const val SEPARATOR = ":"

        private const val TRANSFORMATION = "AES/GCM/NoPadding"

        private const val TAG_LENGTH_BITS = 128
    }
}
