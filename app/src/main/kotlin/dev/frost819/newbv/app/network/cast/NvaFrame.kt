package dev.frost819.newbv.app.network.cast

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** NVA 帧不完整或格式不对。连接会随之关闭。 */
class NvaFrameException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * 一帧 NVA 消息（手机端 → 电视端）。
 *
 * 帧格式（整数都是大端）：
 * `[type:1][paramCount:1][version:4]`，`paramCount == 0` 是心跳，到此为止；
 * 否则 `[0x01:1][commandLen:1][command:N]`，`command` 在线上是**倒序**存放的（"Command" 发成 "dnammoC"）；
 * 命令帧（type 0xE0）再接 `[actionLen:1][action:N]`；`paramCount == 3` 时再接 `[bodyLen:4][body:N]`。
 *
 * @property isCommand 帧头是否为 0xE0（手机发来的命令）；否则是应答
 * @property paramCount 参数个数：0 心跳、1 只有 command、2 带 action、3 带 body
 * @property version 帧版本号，应答时要带上（并自增）
 * @property command 命令类别，命令帧里恒为 `Command`
 * @property action 动作名，如 `Play`、`Seek`；心跳与无动作的帧为空串
 * @property body JSON 正文；没有时为空串
 */
data class NvaFrame(
    val isCommand: Boolean,
    val paramCount: Int,
    val version: Int,
    val command: String,
    val action: String,
    val body: String,
) {
    /** 是否心跳帧（只有帧头与版本号）。 */
    val isPing: Boolean get() = paramCount == 0

    companion object {
        /** 手机发来的命令帧的帧头。 */
        const val TYPE_COMMAND = 0xE0

        /** 电视发给手机的应答帧的帧头。 */
        const val TYPE_REPLY = 0xC0

        /** 电视发给手机的心跳帧的帧头。 */
        const val TYPE_PING = 0xE4

        /** 命令帧里 command 字段的固定值。 */
        const val COMMAND_NAME = "Command"

        /**
         * 从字节里解析一帧。
         *
         * @param bytes 至少包含一整帧的字节；多出来的字节忽略
         * @throws NvaFrameException 字节不够或含非法字段时抛出
         */
        fun parse(bytes: ByteArray): NvaFrame {
            var offset = 0

            fun take(count: Int): ByteArray {
                if (offset + count >
                    bytes.size
                ) {
                    throw NvaFrameException("frame truncated at offset $offset, need $count bytes")
                }
                return bytes.copyOfRange(offset, offset + count).also { offset += count }
            }

            val type = take(1)[0].toInt() and 0xFF
            val paramCount = take(1)[0].toInt() and 0xFF
            val version = readUInt32(take(4))
            if (paramCount == 0) {
                return NvaFrame(
                    isCommand = type == TYPE_COMMAND,
                    paramCount = 0,
                    version = version,
                    command = "",
                    action = "",
                    body = "",
                )
            }
            take(1) // 0x01，固定
            val commandLength = take(1)[0].toInt() and 0xFF
            val command = String(take(commandLength).reversedArray(), Charsets.UTF_8)
            val isCommand = type == TYPE_COMMAND
            if (!isCommand || paramCount == 1) {
                return NvaFrame(
                    isCommand = isCommand,
                    paramCount = paramCount,
                    version = version,
                    command = command,
                    action = "",
                    body = "",
                )
            }
            val actionLength = take(1)[0].toInt() and 0xFF
            val action = String(take(actionLength), Charsets.UTF_8)
            if (paramCount == 2) {
                return NvaFrame(
                    isCommand = true,
                    paramCount = paramCount,
                    version = version,
                    command = command,
                    action = action,
                    body = "",
                )
            }
            val bodyLength = readUInt32(take(4))
            if (bodyLength < 0 || bodyLength > MAX_BODY_LENGTH) {
                throw NvaFrameException("body length out of range: $bodyLength")
            }
            val body = String(take(bodyLength), Charsets.UTF_8)
            return NvaFrame(
                isCommand = true,
                paramCount = paramCount,
                version = version,
                command = command,
                action = action,
                body = body,
            )
        }

        /** 正文上限（字节）：超过它一定是坏帧，也防止对端用超大长度把内存吃光。 */
        const val MAX_BODY_LENGTH = 4 * 1024 * 1024

        private fun readUInt32(bytes: ByteArray): Int =
            ((bytes[0].toInt() and 0xFF) shl 24) or
                ((bytes[1].toInt() and 0xFF) shl 16) or
                ((bytes[2].toInt() and 0xFF) shl 8) or
                (bytes[3].toInt() and 0xFF)
    }
}

/**
 * 从阻塞流里按帧读取 NVA 消息。
 *
 * 专供一条 NVA 长连接使用：按需读够每一个字段，流结束时抛 [EOFException] 由调用方收尾。
 *
 * @param input 连接的输入流
 */
class NvaFrameReader(
    input: InputStream,
) {
    private val input = DataInputStream(input)

    /**
     * 读下一帧。
     *
     * @throws EOFException 对端关闭了连接
     * @throws NvaFrameException 帧格式不对
     */
    fun readFrame(): NvaFrame {
        val type = input.readUnsignedByte()
        val paramCount = input.readUnsignedByte()
        val version = input.readInt()
        if (paramCount == 0) {
            return NvaFrame(type == NvaFrame.TYPE_COMMAND, 0, version, "", "", "")
        }
        input.readUnsignedByte() // 0x01
        val commandLength = input.readUnsignedByte()
        val command = String(ByteArray(commandLength).also { input.readFully(it) }.reversedArray(), Charsets.UTF_8)
        val isCommand = type == NvaFrame.TYPE_COMMAND
        if (!isCommand || paramCount == 1) {
            return NvaFrame(isCommand, paramCount, version, command, "", "")
        }
        val actionLength = input.readUnsignedByte()
        val action = String(ByteArray(actionLength).also { input.readFully(it) }, Charsets.UTF_8)
        if (paramCount == 2) {
            return NvaFrame(true, paramCount, version, command, action, "")
        }
        val bodyLength = input.readInt()
        if (bodyLength < 0 || bodyLength > NvaFrame.MAX_BODY_LENGTH) {
            throw NvaFrameException("body length out of range: $bodyLength")
        }
        val body = String(ByteArray(bodyLength).also { input.readFully(it) }, Charsets.UTF_8)
        return NvaFrame(true, paramCount, version, command, action, body)
    }
}

/**
 * 电视端 → 手机端的帧编码。
 *
 * 整数一律大端；每次发送都带一个自增的版本号（协议用作序号，对端用它配对）。
 */
object NvaCodec {
    /**
     * 对命令的应答，带 JSON 正文（如 `GetVolume`）。
     *
     * @param version 版本号（自增后的值）
     * @param json 正文
     */
    fun encodeReply(
        version: Int,
        json: String,
    ): ByteArray = encode(NvaFrame.TYPE_REPLY, 1, version, body = json)

    /** 对命令的空应答（`0xC0 0x00`）。 */
    fun encodeEmpty(version: Int): ByteArray = encode(NvaFrame.TYPE_REPLY, 0, version, body = null)

    /**
     * 电视端主动上报的命令（`OnPlayState` / `OnProgress` 等）。
     *
     * @param version 版本号（自增后的值）
     * @param action 动作名
     * @param json 正文
     */
    fun encodeCommand(
        version: Int,
        action: String,
        json: String,
    ): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(NvaFrame.TYPE_COMMAND)
        out.write(3)
        writeUInt32(out, version)
        out.write(0x01)
        val command = NvaFrame.COMMAND_NAME.toByteArray(Charsets.US_ASCII)
        out.write(command.size)
        out.write(command)
        val actionBytes = action.toByteArray(Charsets.US_ASCII)
        out.write(actionBytes.size)
        out.write(actionBytes)
        val body = json.toByteArray(Charsets.UTF_8)
        writeUInt32(out, body.size)
        out.write(body)
        return out.toByteArray()
    }

    /** 心跳（`0xE4 0x00`）。 */
    fun encodePing(version: Int): ByteArray = encode(NvaFrame.TYPE_PING, 0, version, body = null)

    private fun encode(
        type: Int,
        paramCount: Int,
        version: Int,
        body: String?,
    ): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(type)
        out.write(paramCount)
        writeUInt32(out, version)
        if (body != null) {
            val bytes = body.toByteArray(Charsets.UTF_8)
            writeUInt32(out, bytes.size)
            out.write(bytes)
        }
        return out.toByteArray()
    }

    private fun writeUInt32(
        out: java.io.ByteArrayOutputStream,
        value: Int,
    ) {
        out.write((value ushr 24) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }
}

/**
 * 一条 NVA 长连接的发送端。
 *
 * 写入加锁：一条连接上多个协程都可能要发（应答、状态上报），帧不能交错。
 *
 * 版本号跟参考实现一样取自**最近收到的帧**：每收到一帧先 [sync]，之后每发一帧加一。
 * 手机端用它配对请求与应答。
 *
 * @param output 连接的输出流
 */
class NvaFrameWriter(
    output: OutputStream,
) {
    private val output: OutputStream = java.io.BufferedOutputStream(output, 16 * 1024)
    private val lock = Any()
    private var version = 1

    /** 把版本号对齐到刚收到的帧（读循环在分发每一帧之前调用）。 */
    fun sync(receivedVersion: Int) {
        synchronized(lock) { version = receivedVersion }
    }

    /** 发送对命令的带正文应答。 */
    fun sendReply(json: String) = send(NvaCodec.encodeReply(nextVersion(), json))

    /** 发送对命令的空应答。 */
    fun sendEmpty() = send(NvaCodec.encodeEmpty(nextVersion()))

    /** 发送主动上报。 */
    fun sendCommand(
        action: String,
        json: String,
    ) = send(NvaCodec.encodeCommand(nextVersion(), action, json))

    /** 发送心跳。 */
    fun sendPing() = send(NvaCodec.encodePing(nextVersion()))

    private fun nextVersion(): Int = synchronized(lock) { ++version }

    private fun send(frame: ByteArray) {
        synchronized(lock) {
            output.write(frame)
            output.flush()
        }
    }
}
