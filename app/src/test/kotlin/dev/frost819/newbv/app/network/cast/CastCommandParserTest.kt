package dev.frost819.newbv.app.network.cast

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.net.URLEncoder

/**
 * 投屏指令解析的单元测试：按协议字段解析，缺字段、类型不对都返回 null。
 */
class CastCommandParserTest {
    @Test
    fun `play with a room id is a live stream`() {
        val command = CastCommandParser.parse("Play", """{"roomId":21452505,"aid":0,"cid":0}""")

        assertThat(command).isEqualTo(CastCommand.PlayLive(roomId = 21452505L))
    }

    @Test
    fun `play with aid cid and epid is a video`() {
        val command = CastCommandParser.parse("Play", """{"aid":10,"cid":111,"epid":62780}""")

        assertThat(command).isEqualTo(CastCommand.PlayVideo(aid = 10L, cid = 111L, epid = 62780))
    }

    @Test
    fun `play accepts numeric strings and missing cid`() {
        val command = CastCommandParser.parse("Play", """{"aid":"10","epId":"62780"}""")

        assertThat(command).isEqualTo(CastCommand.PlayVideo(aid = 10L, cid = 0L, epid = 62780))
    }

    @Test
    fun `play without a usable aid is rejected`() {
        assertThat(CastCommandParser.parse("Play", """{"cid":111}""")).isNull()
        assertThat(CastCommandParser.parse("Play", """{"aid":0,"cid":111}""")).isNull()
        assertThat(CastCommandParser.parse("Play", """{"aid":"abc"}""")).isNull()
        assertThat(CastCommandParser.parse("Play", "not json")).isNull()
        assertThat(CastCommandParser.parse("Play", "[1,2]")).isNull()
    }

    @Test
    fun `play url takes the ids from the nva_ext query parameter`() {
        // PlayUrl 正文是一个带 nva_ext 的地址，真正的标识在它 URL 编码后的 JSON 里（content 节点）
        val content = """{"content":{"aid":"993403941","cid":"1051761130","epid":0}}"""
        val url = "https://www.bilibili.com/bangumi/play/ep62780?nva_ext=" + URLEncoder.encode(content, "UTF-8")
        val command = CastCommandParser.parse("PlayUrl", """{"url":"$url"}""")

        assertThat(command).isEqualTo(CastCommand.PlayVideo(aid = 993403941L, cid = 1051761130L, epid = 0))
    }

    @Test
    fun `play url without nva_ext is rejected`() {
        assertThat(CastCommandParser.parse("PlayUrl", """{"url":"https://www.bilibili.com/"}""")).isNull()
        assertThat(CastCommandParser.parse("PlayUrl", """{"url":123}""")).isNull()
        assertThat(CastCommandParser.parse("PlayUrl", "{}")).isNull()
    }

    @Test
    fun `seek takes whole seconds and rejects negative or missing values`() {
        assertThat(CastCommandParser.parse("Seek", """{"seekTs":90.7}""")).isEqualTo(CastCommand.Seek(90L))
        assertThat(CastCommandParser.parse("Seek", """{"seekTs":"90"}""")).isEqualTo(CastCommand.Seek(90L))
        assertThat(CastCommandParser.parse("Seek", """{"seekTs":-1}""")).isNull()
        assertThat(CastCommandParser.parse("Seek", "{}")).isNull()
    }

    @Test
    fun `switch danmaku accepts booleans and numbers`() {
        assertThat(
            CastCommandParser.parse("SwitchDanmaku", """{"open":true}"""),
        ).isEqualTo(CastCommand.SetDanmaku(true))
        assertThat(CastCommandParser.parse("SwitchDanmaku", """{"open":0}""")).isEqualTo(CastCommand.SetDanmaku(false))
        assertThat(CastCommandParser.parse("SwitchDanmaku", """{"open":"yes"}""")).isNull()
        assertThat(CastCommandParser.parse("SwitchDanmaku", "{}")).isNull()
    }

    @Test
    fun `simple actions map to commands and unknown actions to null`() {
        assertThat(CastCommandParser.parse("Pause", "")).isEqualTo(CastCommand.Pause)
        assertThat(CastCommandParser.parse("Resume", "")).isEqualTo(CastCommand.Resume)
        assertThat(CastCommandParser.parse("Stop", "")).isEqualTo(CastCommand.Stop)
        assertThat(CastCommandParser.parse("GetVolume", "")).isNull()
        assertThat(CastCommandParser.parse("SomethingNew", """{"a":1}""")).isNull()
    }

    @Test
    fun `reports encode to the onplaystate and onprogress frames`() {
        assertThat(CastReport.PlayState(CastPlayState.Playing).encode())
            .isEqualTo("OnPlayState" to """{"playState":4}""")
        assertThat(CastReport.Progress(durationSec = 600L, positionSec = 30L).encode())
            .isEqualTo("OnProgress" to """{"duration":600,"position":30}""")
    }

    @Test
    fun `play state codes match the protocol`() {
        assertThat(CastPlayState.entries.map { it.code }).containsExactly(3, 4, 5, 6, 7).inOrder()
    }

    @Test
    fun `bus drops commands and reports when nobody listens`() {
        val bus = CastCommandBus()

        // 没有订阅者：直接丢弃、不抛，播放器据此可以不报进度
        assertThat(bus.emit(CastCommand.Pause)).isTrue()
        assertThat(bus.report(CastReport.PlayState(CastPlayState.Paused))).isTrue()
        assertThat(bus.hasReportSubscribers).isFalse()
    }
}
