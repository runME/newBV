package dev.frost819.newbv.biliapi.grpc

import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.biliapi.grpc.utils.BiliGrpcCode
import dev.frost819.newbv.biliapi.grpc.utils.GrpcErrorKind
import dev.frost819.newbv.biliapi.grpc.utils.handleGrpcException
import dev.frost819.newbv.biliapi.repositories.ChannelRepository
import io.grpc.Metadata
import io.grpc.Status
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** App gRPC channel 生命周期与错误分类测试。 */
class GrpcInfrastructureTest {
    @Test
    fun `channel requires initialization before use`() {
        val repository = ChannelRepository()

        val exception =
            assertThrows<IllegalStateException> {
                repository.requireDefaultChannel()
            }

        assertThat(exception.message).isEqualTo("App gRPC channel is not initialized")
    }

    @Test
    fun `channel rejects empty credentials`() {
        val repository = ChannelRepository()

        assertThrows<IllegalArgumentException> {
            repository.initDefaultChannel("", "buvid")
        }
        assertThrows<IllegalArgumentException> {
            repository.initDefaultChannel("access-token", "")
        }
    }

    @Test
    fun `grpc authentication error is classified without fallback`() {
        val exception =
            assertThrows<RuntimeException> {
                handleGrpcException(Status.UNAUTHENTICATED.withDescription("login required").asException())
            }

        assertThat(exception).isInstanceOf(dev.frost819.newbv.biliapi.grpc.utils.BiliGrpcException::class.java)
        assertThat((exception as dev.frost819.newbv.biliapi.grpc.utils.BiliGrpcException).kind)
            .isEqualTo(GrpcErrorKind.Authentication)
    }

    @Test
    fun `grpc network error is classified as Network`() {
        val exception =
            assertThrows<RuntimeException> {
                handleGrpcException(Status.UNAVAILABLE.withDescription("connection refused").asRuntimeException())
            }

        assertThat(exception).isInstanceOf(dev.frost819.newbv.biliapi.grpc.utils.BiliGrpcException::class.java)
        assertThat((exception as dev.frost819.newbv.biliapi.grpc.utils.BiliGrpcException).kind)
            .isEqualTo(GrpcErrorKind.Network)
    }

    @Test
    fun `grpc server error is classified as Server`() {
        val exception =
            assertThrows<RuntimeException> {
                handleGrpcException(Status.INTERNAL.withDescription("boom").asRuntimeException())
            }

        assertThat(exception).isInstanceOf(dev.frost819.newbv.biliapi.grpc.utils.BiliGrpcException::class.java)
        assertThat((exception as dev.frost819.newbv.biliapi.grpc.utils.BiliGrpcException).kind)
            .isEqualTo(GrpcErrorKind.Server)
    }

    @Test
    fun `grpc business risk control code is classified as RiskControl`() {
        // 构造带 grpc-status-details-bin trailer 的异常，携带 bilibili.rpc.Status{ code=-352, message=... }
        val trailers = Metadata()
        val statusBytes =
            bilibili.rpc.Status
                .newBuilder()
                .setCode(BiliGrpcCode.RISK_CONTROL)
                .setMessage("风控触发")
                .build()
                .toByteArray()
        trailers.put(
            Metadata.Key.of("grpc-status-details-bin", Metadata.BINARY_BYTE_MARSHALLER),
            statusBytes,
        )
        val error = Status.UNKNOWN.asRuntimeException(trailers)

        val exception =
            assertThrows<RuntimeException> {
                handleGrpcException(error)
            }

        assertThat(exception).isInstanceOf(dev.frost819.newbv.biliapi.grpc.utils.BiliGrpcException::class.java)
        val biliException = exception as dev.frost819.newbv.biliapi.grpc.utils.BiliGrpcException
        assertThat(biliException.kind).isEqualTo(GrpcErrorKind.RiskControl)
        assertThat(biliException.message).isEqualTo("风控触发")
    }

    @Test
    fun `grpc unknown status without business code falls back to Unknown`() {
        val exception =
            assertThrows<RuntimeException> {
                handleGrpcException(Status.DATA_LOSS.withDescription("loss").asRuntimeException())
            }

        assertThat(exception).isInstanceOf(dev.frost819.newbv.biliapi.grpc.utils.BiliGrpcException::class.java)
        assertThat((exception as dev.frost819.newbv.biliapi.grpc.utils.BiliGrpcException).kind)
            .isEqualTo(GrpcErrorKind.Unknown)
    }

    @Test
    fun `coroutine cancellation is rethrown as is`() {
        // Given: 页面销毁、切集取消了请求，gRPC 调用以取消异常收场
        val cancellation = CancellationException("request cancelled")

        // When / Then: 不能被包成业务异常，否则调用方会把它当成接口失败去走兜底、记错误日志
        val thrown = runCatching { handleGrpcException(cancellation) }.exceptionOrNull()

        assertThat(thrown).isSameInstanceAs(cancellation)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `timeout cancellation is rethrown as is`() {
        // Given: withTimeout 超时抛出的取消异常
        val timeout =
            runCatching {
                runBlocking { withTimeout(1) { delay(1_000) } }
            }.exceptionOrNull()
        assertThat(timeout).isInstanceOf(TimeoutCancellationException::class.java)

        // When / Then: 同样原样抛出，到 ViewModel 层由 onFailureExceptCancellation 按业务失败处理
        val thrown = runCatching { handleGrpcException(timeout ?: error("expected a timeout")) }.exceptionOrNull()

        assertThat(thrown).isSameInstanceAs(timeout)
    }
}
