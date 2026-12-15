package dev.frost819.newbv.app.diagnostics

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 一个待探测的地址。
 *
 * @property label 标签，如 `主接口 app.bilibili.com`
 * @property url 完整 URL；探测只发 HEAD
 */
internal data class ProbeTarget(
    val label: String,
    val url: String,
)

/**
 * 一次探测的结果：DNS 解析与 HTTP（含 TLS 握手）各记一段，失败时记原因。
 *
 * @property label 标签
 * @property url URL
 * @property dnsMillis DNS 解析耗时（毫秒），解析失败时为 null
 * @property addresses 解析出的地址
 * @property status HTTP 状态码，连接失败时为 null
 * @property protocol 协商出的协议（`h2` / `http/1.1`）
 * @property tlsVersion TLS 版本，明文或未握手时为 null
 * @property cipherSuite 加密套件，明文或未握手时为 null
 * @property elapsedMillis 整次探测（含 DNS）的耗时
 * @property error 失败原因，成功时为 null
 */
internal data class HttpProbeResult(
    val label: String,
    val url: String,
    val dnsMillis: Long?,
    val addresses: List<String>,
    val status: Int?,
    val protocol: String?,
    val tlsVersion: String?,
    val cipherSuite: String?,
    val elapsedMillis: Long,
    val error: String?,
)

/**
 * 用应用自己的 OkHttpClient 探测一个地址。
 *
 * 走 [client.dns]（带地址族偏好的 [dev.frost819.newbv.biliapi.http.util.BiliDns]）和同一套连接池，
 * 结论才代表应用实际看到的网络。探测只发 HEAD，不带 cookie，不读响应体。
 *
 * @param timeoutMillis 整次调用（DNS + 连接 + 握手 + 响应）的上限；DNS 解析本身不可中断，线程可能再多等一会儿
 */
internal class NetworkProber(
    private val timeoutMillis: Long,
) {
    /**
     * 探测一个地址。
     *
     * @param client 作为基础的客户端；通过 `newBuilder()` 派生短超时的探测客户端，连接池不变
     * @param target 目标
     * @return 探测结果，不会抛异常
     */
    fun probe(
        client: OkHttpClient,
        target: ProbeTarget,
    ): HttpProbeResult {
        val probeClient = client.newBuilder().callTimeout(timeoutMillis, TimeUnit.MILLISECONDS).build()
        val host = runCatching { target.url.toHttpUrl().host }.getOrDefault("")
        val started = System.nanoTime()

        var dnsMillis: Long? = null
        var addresses: List<String> = emptyList()
        var failure: String? = null
        try {
            addresses = probeClient.dns.lookup(host).map { it.hostAddress ?: it.toString() }
            dnsMillis = elapsedSince(started)
        } catch (e: IOException) {
            failure = "dns: $e"
        } catch (e: IllegalArgumentException) {
            failure = "dns: $e"
        }

        val request =
            Request
                .Builder()
                .url(target.url)
                .head()
                .build()
        try {
            probeClient.newCall(request).execute().use { response ->
                return HttpProbeResult(
                    label = target.label,
                    url = target.url,
                    dnsMillis = dnsMillis,
                    addresses = addresses,
                    status = response.code,
                    protocol = response.protocol.name,
                    tlsVersion = response.handshake?.tlsVersion?.javaName,
                    cipherSuite = response.handshake?.cipherSuite?.javaName,
                    elapsedMillis = elapsedSince(started),
                    error = failure,
                )
            }
        } catch (e: IOException) {
            return HttpProbeResult(
                label = target.label,
                url = target.url,
                dnsMillis = dnsMillis,
                addresses = addresses,
                status = null,
                protocol = null,
                tlsVersion = null,
                cipherSuite = null,
                elapsedMillis = elapsedSince(started),
                error = listOfNotNull(failure, "http: $e").joinToString(" | "),
            )
        }
    }

    private fun elapsedSince(startedNanos: Long): Long = (System.nanoTime() - startedNanos) / 1_000_000
}

/**
 * 网络诊断报告的排版。
 */
internal object NetworkReport {
    /**
     * 排版网络报告。
     *
     * @param linkSummary 链路信息（活动网络、IP、DNS、代理、私有 DNS 等），已排好版
     * @param results 各地址的探测结果
     * @return 文本报告
     */
    fun format(
        linkSummary: String,
        results: List<HttpProbeResult>,
    ): String {
        val builder = StringBuilder()
        builder.append("======== Link ========\n")
        builder.append(linkSummary.trimEnd()).append('\n')
        builder.append("\n======== Probes (HEAD, no cookies) ========\n")
        results.forEach { result ->
            builder
                .append('\n')
                .append(result.label)
                .append("  ")
                .append(result.url)
                .append('\n')
            builder.append("  total    : ").append(result.elapsedMillis).append(" ms\n")
            if (result.dnsMillis != null) {
                builder
                    .append(
                        "  dns      : ",
                    ).append(result.dnsMillis)
                    .append(" ms -> ")
                    .append(result.addresses.joinToString(", "))
                    .append('\n')
            } else {
                builder.append("  dns      : failed\n")
            }
            val status = result.status?.toString() ?: "-"
            builder
                .append("  http     : ")
                .append(status)
                .append(' ')
                .append(result.protocol ?: "-")
                .append('\n')
            builder
                .append("  tls      : ")
                .append(listOfNotNull(result.tlsVersion, result.cipherSuite).joinToString(" / ").ifEmpty { "-" })
                .append('\n')
            result.error?.let { builder.append("  error    : ").append(it).append('\n') }
        }
        return builder.toString()
    }
}
