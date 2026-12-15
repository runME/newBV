package dev.frost819.newbv.biliapi.http.util

import okio.ByteString.Companion.decodeBase64
import java.security.KeyFactory
import java.security.interfaces.RSAPublicKey
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

/**
 * B 站网页端用来加密 correspondPath 的公钥（X.509，Base64）。
 *
 * 来自接口文档「Web 端 Cookie 刷新 → 生成 CorrespondPath 算法」，网页端是在 wasm 里做的同一件事。
 * 它只是加密用的公钥，不是本应用的任何密钥。
 */
private const val CORRESPOND_PUBLIC_KEY =
    "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDLgd2OAkcGVtoE3ThUREbio0Eg" +
        "Uc/prcajMKXvkCKFCWhJYJcLkcM2DKKcSeFpD/j6Boy538YXnR6VhcuUJOhH2x71" +
        "nzPjfdTcqMz7djHum0qSZA0AyCBDABUqCrfNgCiJ00Ra7GmRj+YCK1NJEuewlb40" +
        "JNrRuoEUXpabUzGB8QIDAQAB"

/**
 * 续期 Cookie 时取实时刷新口令用的 correspondPath。
 *
 * 把 `refresh_<毫秒时间戳>` 用 B 站网页端的公钥做 RSA-OAEP（SHA-256）加密，密文转成小写十六进制。
 * OAEP 的填充是随机的，同一个时间戳每次算出来的结果都不一样，这是正常的。
 *
 * @param timestamp 毫秒时间戳，用 `cookie/info` 返回的 `data.timestamp`
 * @return 十六进制字符串，长度等于公钥模长（这把公钥是 256 个字符）
 * @throws java.security.GeneralSecurityException 系统没有 RSA-OAEP 或公钥不对（正常的 Android 与 JVM 都有）
 * @throws IllegalArgumentException 公钥不是合法的 Base64
 */
fun correspondPath(timestamp: Long): String =
    correspondPath(
        timestamp,
        requireNotNull(
            CORRESPOND_PUBLIC_KEY.decodeBase64(),
        ) { "correspond public key is not valid base64" }.toByteArray(),
    )

/**
 * 同 [correspondPath]，只是公钥由调用方给（X.509 编码）。
 *
 * 给测试用：拿自己生成的密钥对加密再解回来，才能确认填充参数（SHA-256 + MGF1 SHA-256）没弄错。
 *
 * @param timestamp 毫秒时间戳
 * @param publicKey X.509 编码的公钥
 */
internal fun correspondPath(
    timestamp: Long,
    publicKey: ByteArray,
): String {
    val key =
        KeyFactory
            .getInstance("RSA")
            .generatePublic(X509EncodedKeySpec(publicKey)) as RSAPublicKey
    val cipher =
        Cipher.getInstance("RSA/ECB/OAEPPadding").apply {
            // 显式给出 OAEP 参数：有的实现默认 MGF1 用 SHA-1，而 B 站网页端用的是 SHA-256
            init(
                Cipher.ENCRYPT_MODE,
                key,
                OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT),
            )
        }
    return cipher
        .doFinal("refresh_$timestamp".toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}
