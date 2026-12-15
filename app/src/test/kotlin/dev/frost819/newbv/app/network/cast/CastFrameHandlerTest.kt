package dev.frost819.newbv.app.network.cast

import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.security.SecureRandom

/**
 * 命令帧处理的单元测试：解析成指令交给总线，并给手机端应答。
 */
class CastFrameHandlerTest {
    private fun frame(
        action: String,
        body: String = "",
    ) = NvaFrame(
        isCommand = true,
        paramCount = if (body.isEmpty()) 2 else 3,
        version = 9,
        command = NvaFrame.COMMAND_NAME,
        action = action,
        body = body,
    )

    /** 像连接层一样先把版本号对齐到帧里的 9，应答从 10 起。 */
    private fun session(
        out: ByteArrayOutputStream = ByteArrayOutputStream(),
    ): Pair<CastSession, ByteArrayOutputStream> {
        val session = CastSession(NvaFrameWriter(out))
        session.writer.sync(9)
        return session to out
    }

    @Test
    fun `commands reach the bus and get an empty reply`() =
        kotlinx.coroutines.test.runTest {
            val bus = CastCommandBus()
            val handler = CastFrameHandler(bus)
            val (session, out) = session()

            bus.commands.test {
                handler.handle(session, frame("Pause", "{}"))
                assertThat(awaitItem()).isEqualTo(CastCommand.Pause)
                handler.handle(session, frame("Seek", """{"seekTs":90}"""))
                assertThat(awaitItem()).isEqualTo(CastCommand.Seek(90L))
                // 收集者在线：播放器据此知道要报进度
                assertThat(bus.hasReportSubscribers).isFalse()
            }

            // 两条命令各回一个空应答，版本号从帧里的 9 起依次递增
            val stream = java.io.DataInputStream(java.io.ByteArrayInputStream(out.toByteArray()))
            assertThat(stream.readUnsignedByte()).isEqualTo(0xC0)
            assertThat(stream.readUnsignedByte()).isEqualTo(0)
            assertThat(stream.readInt()).isEqualTo(10)
            assertThat(stream.readUnsignedByte()).isEqualTo(0xC0)
            assertThat(stream.readUnsignedByte()).isEqualTo(0)
            assertThat(stream.readInt()).isEqualTo(11)
            assertThat(stream.read()).isEqualTo(-1)
        }

    @Test
    fun `get volume answers with a body and does not reach the bus`() =
        kotlinx.coroutines.test.runTest {
            val bus = CastCommandBus()
            val handler = CastFrameHandler(bus)
            val (session, out) = session()

            bus.commands.test {
                handler.handle(session, frame("GetVolume", "{}"))
                expectNoEvents()
            }

            val stream = java.io.DataInputStream(java.io.ByteArrayInputStream(out.toByteArray()))
            assertThat(stream.readUnsignedByte()).isEqualTo(0xC0)
            assertThat(stream.readUnsignedByte()).isEqualTo(1)
            assertThat(stream.readInt()).isEqualTo(10)
            val length = stream.readInt()
            assertThat(String(ByteArray(length).also { stream.readFully(it) })).isEqualTo("""{"volume":30}""")
        }

    @Test
    fun `unknown actions and broken bodies still get an empty reply`() {
        val handler = CastFrameHandler(CastCommandBus())
        val (session, out) = session()

        handler.handle(session, frame("SomethingNew", """{"a":1}"""))
        handler.handle(session, frame("Seek", "not json"))

        val stream = java.io.DataInputStream(java.io.ByteArrayInputStream(out.toByteArray()))
        repeat(2) {
            assertThat(stream.readUnsignedByte()).isEqualTo(0xC0)
            assertThat(stream.readUnsignedByte()).isEqualTo(0)
            stream.readInt()
        }
        assertThat(stream.read()).isEqualTo(-1)
    }

    @Test
    fun `report subscribers are counted`() =
        kotlinx.coroutines.test.runTest {
            val bus = CastCommandBus()

            bus.reports.test {
                assertThat(bus.hasReportSubscribers).isTrue()
                bus.report(CastReport.Progress(durationSec = 1, positionSec = 0))
                assertThat(awaitItem()).isEqualTo(CastReport.Progress(durationSec = 1, positionSec = 0))
            }
            assertThat(bus.hasReportSubscribers).isFalse()
        }

    @Test
    fun `device uuid matches the cloud tv format`() {
        val uuid = CastReceiver.newDeviceUuid(SecureRandom())

        assertThat(uuid).matches("[A-Z0-9]{35}")
        assertThat(CastReceiver.newDeviceUuid(SecureRandom())).isNotEqualTo(uuid)
    }
}
