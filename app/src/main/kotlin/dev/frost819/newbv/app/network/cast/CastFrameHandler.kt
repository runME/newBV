package dev.frost819.newbv.app.network.cast

import dev.frost819.newbv.core.log.Loggers
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 上报帧的动作名：播放状态。 */
const val ACTION_PLAY_STATE = "OnPlayState"

/** 上报帧的动作名：播放进度。 */
const val ACTION_PROGRESS = "OnProgress"

/** 手机端查询音量的动作名。 */
const val ACTION_GET_VOLUME = "GetVolume"

/**
 * 把一条回报编码成 NVA 上报帧的动作名与正文 JSON。
 *
 * 正文字段与云视听一致：`{"playState": 4}`、`{"duration": 600, "position": 30}`（秒）。
 */
fun CastReport.encode(): Pair<String, String> =
    when (this) {
        is CastReport.PlayState -> ACTION_PLAY_STATE to buildJsonObject { put("playState", state.code) }.toString()
        is CastReport.Progress ->
            ACTION_PROGRESS to
                buildJsonObject {
                    put("duration", durationSec)
                    put("position", positionSec)
                }.toString()
    }

/**
 * 一条 NVA 命令帧的处理：解析成 [CastCommand] 交给总线，并给手机端应答。
 *
 * 不认识的动作、解析不出来的正文也回空应答：手机端等着应答，不回它会一直转圈。
 * 电视音量由系统管，`GetVolume` 固定报一个中间值（与参考实现一致）。
 *
 * @param bus 指令总线
 */
class CastFrameHandler(
    private val bus: CastCommandBus,
) {
    private val logger = Loggers.get("CastFrameHandler")

    /**
     * 处理一帧并应答。
     *
     * @param session 发来这一帧的连接
     * @param frame 命令帧（心跳与非命令帧由连接层过滤掉，不会到这里）
     */
    fun handle(
        session: CastSession,
        frame: NvaFrame,
    ) {
        if (frame.action == ACTION_GET_VOLUME) {
            session.sendReply(buildJsonObject { put("volume", CastCommandParser.REPORTED_VOLUME) }.toString())
            return
        }
        val command = CastCommandParser.parse(frame.action, frame.body)
        if (command == null) {
            logger.debug { "Unsupported cast action: ${frame.action}" }
        } else if (!bus.emit(command)) {
            // 播放器没来得及消费（缓冲满）：指令丢弃，不影响电视
            logger.debug { "Cast command dropped, buffer full: ${frame.action}" }
        }
        session.sendEmpty()
    }
}
