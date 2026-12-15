package dev.frost819.newbv.app.network.cast

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.nio.charset.StandardCharsets

/**
 * NVA 帧编解码的单元测试：手机端帧的解析、电视端帧的编码与版本号。
 */
class NvaFrameTest {
    /** 按手机端的格式拼一帧：整数大端，command 字段倒序；[action] / [body] 为空就不带。 */
    private fun phoneFrame(
        type: Int,
        paramCount: Int,
        version: Int,
        command: String = NvaFrame.COMMAND_NAME,
        action: String? = null,
        body: String? = null,
    ): ByteArray {
        val buffer = ByteArrayOutputStream()
        val data = DataOutputStream(buffer)
        data.writeByte(type)
        data.writeByte(paramCount)
        data.writeInt(version)
        if (paramCount > 0) {
            data.writeByte(0x01)
            val commandBytes = command.toByteArray(StandardCharsets.US_ASCII).reversedArray()
            data.writeByte(commandBytes.size)
            data.write(commandBytes)
            if (action != null) {
                val actionBytes = action.toByteArray(StandardCharsets.US_ASCII)
                data.writeByte(actionBytes.size)
                data.write(actionBytes)
            }
            if (body != null) {
                val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
                data.writeInt(bodyBytes.size)
                data.write(bodyBytes)
            }
        }
        data.flush()
        return buffer.toByteArray()
    }

    @Test
    fun `parse reads a command frame with an action and a body`() {
        val frame = NvaFrame.parse(phoneFrame(0xE0, 3, 7, action = "Play", body = """{"aid":10,"cid":111}"""))

        assertThat(frame.isCommand).isTrue()
        assertThat(frame.isPing).isFalse()
        assertThat(frame.paramCount).isEqualTo(3)
        assertThat(frame.version).isEqualTo(7)
        assertThat(frame.command).isEqualTo("Command")
        assertThat(frame.action).isEqualTo("Play")
        assertThat(frame.body).isEqualTo("""{"aid":10,"cid":111}""")
    }

    @Test
    fun `parse recognises a ping frame and ignores trailing bytes`() {
        val bytes = phoneFrame(0xE0, 0, 3) + byteArrayOf(0x55)
        val frame = NvaFrame.parse(bytes)

        assertThat(frame.isPing).isTrue()
        assertThat(frame.version).isEqualTo(3)
        assertThat(frame.action).isEmpty()
    }

    @Test
    fun `parse reverses the command name on read`() {
        // phoneFrame 按线上格式倒序写入，读出来必须还原成 "Command"
        val frame = NvaFrame.parse(phoneFrame(0xE0, 1, 1))

        assertThat(frame.command).isEqualTo("Command")
    }

    @Test
    fun `parse treats a reply frame without an action as non-command`() {
        val frame = NvaFrame.parse(phoneFrame(0xC0, 1, 2))

        assertThat(frame.isCommand).isFalse()
        assertThat(frame.paramCount).isEqualTo(1)
        assertThat(frame.command).isEqualTo("Command")
    }

    @Test
    fun `parse throws on a truncated frame`() {
        val bytes = phoneFrame(0xE0, 3, 1, action = "Play", body = "{}")

        assertThrows<NvaFrameException> { NvaFrame.parse(bytes.copyOf(12)) }
    }

    @Test
    fun `parse rejects a body length out of range`() {
        val buffer = ByteArrayOutputStream()
        val data = DataOutputStream(buffer)
        data.writeByte(0xE0)
        data.writeByte(3)
        data.writeInt(1)
        data.writeByte(0x01)
        data.writeByte(7)
        data.write("dnammoC".toByteArray(StandardCharsets.US_ASCII))
        data.writeByte(4)
        data.write("Play".toByteArray(StandardCharsets.US_ASCII))
        data.writeInt(-1)

        assertThrows<NvaFrameException> { NvaFrame.parse(buffer.toByteArray()) }
    }

    @Test
    fun `reader throws EOF when the peer closes the connection`() {
        val reader = NvaFrameReader(ByteArrayInputStream(ByteArray(0)))

        assertThrows<EOFException> { reader.readFrame() }
    }

    @Test
    fun `codec lays out tv frames as the phone expects`() {
        val reply = NvaCodec.encodeReply(5, """{"volume":30}""")
        val empty = NvaCodec.encodeEmpty(6)
        val ping = NvaCodec.encodePing(7)
        val command = NvaCodec.encodeCommand(8, "OnPlayState", """{"playState":4}""")

        assertThat(reply.unsignedByte(0)).isEqualTo(0xC0)
        assertThat(reply.unsignedByte(1)).isEqualTo(1)
        assertThat(reply.intBE(2)).isEqualTo(5)
        assertThat(reply.intBE(6)).isEqualTo(13)
        assertThat(String(reply, 10, reply.size - 10, Charsets.UTF_8)).isEqualTo("""{"volume":30}""")

        assertThat(empty.unsignedBytes()).containsExactly(0xC0, 0x00, 0, 0, 0, 6).inOrder()
        assertThat(ping.unsignedBytes()).containsExactly(0xE4, 0x00, 0, 0, 0, 7).inOrder()

        // 0xE0 0x03 ver 0x01 7 "Command" 11 "OnPlayState" len json —— command 不倒序
        assertThat(command.unsignedByte(0)).isEqualTo(0xE0)
        assertThat(command.unsignedByte(1)).isEqualTo(3)
        assertThat(command.intBE(2)).isEqualTo(8)
        assertThat(command.unsignedByte(6)).isEqualTo(0x01)
        assertThat(command.unsignedByte(7)).isEqualTo(7)
        assertThat(String(command, 8, 7, StandardCharsets.US_ASCII)).isEqualTo("Command")
        assertThat(command.unsignedByte(15)).isEqualTo(11)
        assertThat(String(command, 16, 11, StandardCharsets.US_ASCII)).isEqualTo("OnPlayState")
        assertThat(command.intBE(27)).isEqualTo(15)
        assertThat(String(command, 31, command.size - 31, Charsets.UTF_8)).isEqualTo("""{"playState":4}""")
    }

    @Test
    fun `writer increments the version per frame and syncs to the last received one`() {
        val out = ByteArrayOutputStream()
        val writer = NvaFrameWriter(out)

        writer.sendEmpty()
        writer.sendReply("""{"volume":30}""")
        writer.sync(100)
        writer.sendCommand("OnPlayState", """{"playState":4}""")

        val stream = java.io.DataInputStream(ByteArrayInputStream(out.toByteArray()))
        assertThat(stream.readUnsignedByte()).isEqualTo(0xC0)
        assertThat(stream.readUnsignedByte()).isEqualTo(0)
        assertThat(stream.readInt()).isEqualTo(2)
        assertThat(stream.readUnsignedByte()).isEqualTo(0xC0)
        assertThat(stream.readUnsignedByte()).isEqualTo(1)
        assertThat(stream.readInt()).isEqualTo(3)
        stream.skipBytes(4 + 13) // 正文长度 + 正文
        assertThat(stream.readUnsignedByte()).isEqualTo(0xE0)
        assertThat(stream.readUnsignedByte()).isEqualTo(3)
        assertThat(stream.readInt()).isEqualTo(101)
    }

    private fun ByteArray.unsignedByte(index: Int): Int = this[index].toInt() and 0xFF

    private fun ByteArray.unsignedBytes(): List<Int> = map { it.toInt() and 0xFF }

    private fun ByteArray.intBE(offset: Int): Int =
        (unsignedByte(offset) shl 24) or (unsignedByte(offset + 1) shl 16) or
            (unsignedByte(offset + 2) shl 8) or unsignedByte(offset + 3)
}
