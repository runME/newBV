package dev.frost819.newbv.app.network.cast

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import java.net.URI
import java.net.URLDecoder
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 手机端（B 站 App / 云视听投屏）发来的投屏指令。
 *
 * 由 [CastReceiver] 从 NVA 帧解析后放进 [CastCommandBus]，播放器与导航各自认领自己处理的指令。
 */
sealed interface CastCommand {
    /**
     * 播放点播视频。
     *
     * @property aid 稿件 AV 号
     * @property cid 分 P；为 0 时由播放器按详情取默认分 P
     * @property epid 番剧分集 ID；大于 0 时按番剧接口取流
     */
    data class PlayVideo(
        val aid: Long,
        val cid: Long,
        val epid: Int,
    ) : CastCommand

    /**
     * 播放直播间。
     *
     * @property roomId 房间号
     */
    data class PlayLive(
        val roomId: Long,
    ) : CastCommand

    /** 暂停。 */
    data object Pause : CastCommand

    /** 继续。 */
    data object Resume : CastCommand

    /**
     * 跳到指定位置。
     *
     * @property positionSec 目标位置（秒）
     */
    data class Seek(
        val positionSec: Long,
    ) : CastCommand

    /** 停止（手机端断开投屏）。 */
    data object Stop : CastCommand

    /**
     * 弹幕开关。
     *
     * @property open 是否显示弹幕
     */
    data class SetDanmaku(
        val open: Boolean,
    ) : CastCommand
}

/** 播放状态码，与协议约定一致（手机端按数字显示「加载中 / 播放中 / …」）。 */
enum class CastPlayState(
    val code: Int,
) {
    Loading(3),
    Playing(4),
    Paused(5),
    Ended(6),
    Stopped(7),
}

/** 电视端回报给手机端的状态。 */
sealed interface CastReport {
    /**
     * 播放状态。
     *
     * @property state 状态
     */
    data class PlayState(
        val state: CastPlayState,
    ) : CastReport

    /**
     * 播放进度。
     *
     * @property durationSec 总时长（秒）
     * @property positionSec 当前位置（秒）
     */
    data class Progress(
        val durationSec: Long,
        val positionSec: Long,
    ) : CastReport
}

/**
 * 把 NVA 命令帧解析成 [CastCommand]。
 *
 * `Play` 的正文是点播 / 直播的标识；`PlayUrl` 的正文是一个地址，真正的标识在它 `nva_ext`
 * 查询参数里的 JSON（`content` 节点）。只认 aid/cid/epid/roomId：原始流地址不播，播放器只会
 * 用自己的登录态重新取流。任何字段缺失或类型不符都返回 null，不抛异常。
 */
object CastCommandParser {
    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

    /**
     * 解析一条命令。
     *
     * @param action 动作名（`Play`、`Seek`……）
     * @param body 正文 JSON
     * @return 对应的指令；不认识或解析不出来时为 null
     */
    fun parse(
        action: String,
        body: String,
    ): CastCommand? =
        when (action) {
            "Play" -> parsePlay(body)
            "PlayUrl" -> parsePlayUrl(body)
            "Pause" -> CastCommand.Pause
            "Resume" -> CastCommand.Resume
            "Seek" -> parseSeek(body)
            "Stop" -> CastCommand.Stop
            "SwitchDanmaku" -> parseObject(body)?.primitiveOf("open")?.asBoolean()?.let { CastCommand.SetDanmaku(it) }
            else -> null
        }

    /** `GetVolume` 应回给手机端的音量：电视音量由系统管，这里固定报一个中间值。 */
    const val REPORTED_VOLUME = 30

    private fun parsePlay(body: String): CastCommand? {
        val obj = parseObject(body) ?: return null
        val roomId = obj.longOf("roomId")
        if (roomId != null && roomId > 0L) return CastCommand.PlayLive(roomId = roomId)
        val aid = obj.longOf("aid") ?: return null
        if (aid <= 0L) return null
        return CastCommand.PlayVideo(
            aid = aid,
            cid = obj.longOf("cid") ?: 0L,
            epid = (obj.longOf("epid") ?: obj.longOf("episode_id") ?: obj.longOf("epId") ?: 0L).toInt(),
        )
    }

    private fun parsePlayUrl(body: String): CastCommand? {
        val url = parseObject(body)?.primitiveOf("url")?.content ?: return null
        val ext =
            runCatching { URI(url).query }
                .getOrNull()
                ?.split('&')
                ?.asSequence()
                ?.map { it.split('=', limit = 2) }
                ?.firstOrNull { it.size == 2 && it[0] == "nva_ext" }
                ?.let { URLDecoder.decode(it[1], "UTF-8") }
                ?: return null
        val content = parseObject(ext)?.get("content")?.jsonObject ?: return null
        return parsePlay(content.toString())
    }

    private fun parseSeek(body: String): CastCommand? {
        val seconds = parseObject(body)?.primitiveOf("seekTs")?.doubleOrNull ?: return null
        if (seconds.isNaN() || seconds.isInfinite() || seconds < 0) return null
        return CastCommand.Seek(positionSec = seconds.toLong())
    }

    private fun parseObject(text: String): JsonObject? =
        runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()

    private fun JsonObject.primitiveOf(key: String): JsonPrimitive? = this[key] as? JsonPrimitive

    private fun JsonObject.longOf(key: String): Long? = primitiveOf(key)?.content?.toDoubleOrNull()?.toLong()

    private fun JsonPrimitive.asBoolean(): Boolean? = booleanOrNull ?: content.toDoubleOrNull()?.let { it != 0.0 }
}

/**
 * 投屏指令与回报的总线。
 *
 * 接收端（[CastReceiver]）把解析出的指令发进来，播放器订阅；播放器把状态回报发进来，
 * 接收端转发给所有连着的手机。纯 Kotlin、不依赖 Android，便于单测。
 */
@Singleton
class CastCommandBus
    @Inject
    constructor() {
        private val _commands = MutableSharedFlow<CastCommand>(extraBufferCapacity = 16)
        private val _reports = MutableSharedFlow<CastReport>(extraBufferCapacity = 64)

        /** 手机端发来的指令。 */
        val commands: SharedFlow<CastCommand> = _commands.asSharedFlow()

        /** 播放器回报的状态。 */
        val reports: SharedFlow<CastReport> = _reports.asSharedFlow()

        /** 有没有人在听回报（接收端只在有手机连着时才收集）。没人听时进度回报可以省掉拼 JSON。 */
        val hasReportSubscribers: Boolean
            get() = _reports.subscriptionCount.value > 0

        /**
         * 投递一条指令。
         *
         * 没有订阅者时指令直接丢弃（手机在没有播放器时发了 Pause 也无妨）。
         *
         * @return false 表示有订阅者但缓冲已满、指令被丢弃；不影响播放器
         */
        fun emit(command: CastCommand): Boolean = _commands.tryEmit(command)

        /**
         * 投递一条回报。
         *
         * 没有订阅者（投屏接收端没开或没有手机连着）时直接丢弃；调用方可以先看 [hasReportSubscribers]。
         *
         * @return false 表示有订阅者但缓冲已满、回报被丢弃
         */
        fun report(report: CastReport): Boolean = _reports.tryEmit(report)
    }
