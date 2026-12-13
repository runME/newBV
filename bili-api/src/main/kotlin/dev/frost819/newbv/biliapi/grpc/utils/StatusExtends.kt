package dev.frost819.newbv.biliapi.grpc.utils

import bilibili.rpc.Status
import com.google.protobuf.Message
import io.grpc.Metadata
import io.grpc.StatusException
import io.grpc.StatusRuntimeException
import kotlinx.coroutines.CancellationException
import io.grpc.Status as GrpcStatus
import io.grpc.Status.Code as GrpcStatusCode

// proto 都声明了 java_multiple_files = true，每个消息各自生成一个顶层类，
// typeUrl 里的全限定类名可以直接拿来 Class.forName。
// 若去掉该选项，消息会被收进 XxxOuterClass 的嵌套类里，这里就得改写成按 "XxxOuterClass$Xxx" 拼类名。
@Suppress("UNCHECKED_CAST")
fun Status.getTypeClass(): Class<Message> {
    val nameClass =
        this.detailsList
            .first()
            .typeUrl
            .split("/")
            .last()
    return Class.forName(nameClass) as Class<Message>
}

fun Status.getDetail(): Any {
    val clazz = this.getTypeClass()
    return this.detailsList.first().unpack(clazz)
}

/**
 * gRPC 调用失败的类别，供上层展示错误，不用于自动切换接口。
 */
enum class GrpcErrorKind {
    Authentication,
    RiskControl,
    Network,
    Server,
    Unknown,
}

/**
 * App gRPC 调用异常。
 *
 * @property kind 可用于 UI 分类展示的错误类别。
 * @property grpcStatus gRPC 原始状态。
 */
class BiliGrpcException(
    val kind: GrpcErrorKind,
    override val message: String,
    val grpcStatus: GrpcStatus? = null,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)

/**
 * B 站业务错误码 → 风控映射。
 *
 * Web 端 HTTP 风控返回 `-352`（见 `BiliResponse` 的识别逻辑）。App gRPC 的
 * `Status.code` 使用同一套业务码，因此复用 `-352` 识别风控。
 */
object BiliGrpcCode {
    /** 风控业务码。 */
    const val RISK_CONTROL = -352
}

/**
 * 解析 gRPC trailer 中的 `bilibili.rpc.Status` 业务信息。
 *
 * @param error 原始 gRPC 异常
 * @return 业务信息（业务码 + 消息），解析失败返回 null
 */
private fun grpcStatusDetail(error: Throwable): BiliDetail? {
    val trailers =
        when (error) {
            is StatusException -> error.trailers
            is StatusRuntimeException -> error.trailers
            else -> null
        } ?: return null
    val statusDetailsKey =
        Metadata.Key.of("grpc-status-details-bin", Metadata.BINARY_BYTE_MARSHALLER)
    val bytes = trailers[statusDetailsKey] ?: return null
    return runCatching {
        val status = bilibili.rpc.Status.parseFrom(bytes)
        // 优先用 bilibili.rpc.Status 顶层业务码/消息（details 为空时也可用）
        if (status.code != 0 || status.message.isNotBlank()) {
            BiliDetail(status.code, status.message)
        } else {
            // 兜底：尝试解包 common.ErrorProto
            when (val detail = status.getDetail()) {
                is bilibili.rpc.Status -> BiliDetail(detail.code, detail.message)
                is common.ErrorProto -> BiliDetail(detail.code, detail.message)
                else -> null
            }
        }
    }.getOrNull()
}

/** gRPC 业务详情：业务码 + 消息。 */
private data class BiliDetail(
    val code: Int,
    val message: String,
)

/**
 * 将 gRPC 异常转换为稳定的业务异常。
 *
 * 该函数只负责分类和保留错误，不执行重试或 Web/App fallback。
 *
 * 协程取消原样抛出：调用方都是 `runCatching { … }.onFailure { handleGrpcException(it) }`，
 * 取消一旦被包成业务异常，页面销毁、切集时取消的请求就会被当成接口失败去走兜底、记错误日志
 * （AGENTS.md §6.4.1）。超时（[kotlinx.coroutines.TimeoutCancellationException]）是取消异常的子类，
 * 原样抛出后到 ViewModel 层仍按业务失败处理。
 *
 * @param error 原始 gRPC 异常。
 * @throws BiliGrpcException 分类后的异常。
 */
fun handleGrpcException(error: Throwable): Nothing {
    if (error is CancellationException) throw error
    if (error is BiliGrpcException) throw error
    val status = GrpcStatus.fromThrowable(error)
    val biliDetail = grpcStatusDetail(error)
    // 优先按 B 站业务码分类（风控优先，业务码比 gRPC 状态码更精确）
    val kind =
        if (biliDetail?.code == BiliGrpcCode.RISK_CONTROL) {
            GrpcErrorKind.RiskControl
        } else {
            when (status.code) {
                GrpcStatusCode.UNAUTHENTICATED, GrpcStatusCode.PERMISSION_DENIED -> GrpcErrorKind.Authentication
                GrpcStatusCode.UNAVAILABLE, GrpcStatusCode.DEADLINE_EXCEEDED,
                GrpcStatusCode.CANCELLED,
                -> GrpcErrorKind.Network
                GrpcStatusCode.INTERNAL, GrpcStatusCode.RESOURCE_EXHAUSTED -> GrpcErrorKind.Server
                else -> GrpcErrorKind.Unknown
            }
        }
    val message =
        biliDetail?.message?.takeIf { it.isNotBlank() }
            ?: status.description
            ?: "App gRPC request failed"
    throw BiliGrpcException(
        kind = kind,
        message = message,
        grpcStatus = status,
        cause = error,
    )
}
