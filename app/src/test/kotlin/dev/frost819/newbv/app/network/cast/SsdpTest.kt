package dev.frost819.newbv.app.network.cast

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/**
 * SSDP 报文构造的单元测试。
 */
class SsdpTest {
    @Test
    fun `discover is recognised from the datagram text only`() {
        assertThat(Ssdp.isDiscover("M-SEARCH * HTTP/1.1\r\nST: upnp:rootdevice\r\nMAN: \"ssdp:discover\"\r\n")).isTrue()
        assertThat(Ssdp.isDiscover("NOTIFY * HTTP/1.1\r\nNTS: ssdp:alive\r\n")).isFalse()
        assertThat(Ssdp.isDiscover("")).isFalse()
    }

    @Test
    fun `discover response points at the description with crlf line endings`() {
        val response =
            Ssdp.discoverResponse(
                ip = "192.168.1.8",
                httpPort = 9958,
                uuid = "ABC",
                date = "Tue, 14 Dec 2026 12:00:00 GMT",
            )

        assertThat(response).startsWith("HTTP/1.1 200 OK\r\n")
        assertThat(response).contains("LOCATION: http://192.168.1.8:9958/description.xml\r\n")
        assertThat(response).contains("SERVER: $CAST_SERVER_NAME\r\n")
        assertThat(response).contains("USN: uuid:atvbilibili&ABC::upnp:rootdevice\r\n")
        assertThat(response).contains("ST: upnp:rootdevice\r\n")
        assertThat(response).contains("EXT:\r\n")
        assertThat(response).contains("DATE: Tue, 14 Dec 2026 12:00:00 GMT\r\n")
        // 报文以空行结束，且不含裸 \n
        assertThat(response).endsWith("\r\n\r\n")
        assertThat(response.replace("\r\n", "")).doesNotContain("\n")
    }

    @Test
    fun `alive notify advertises the media renderer`() {
        val notify = Ssdp.aliveNotify(ip = "192.168.1.8", httpPort = 9958, uuid = "ABC")

        assertThat(notify).startsWith("NOTIFY * HTTP/1.1\r\n")
        assertThat(notify).contains("HOST: $SSDP_HOST:$SSDP_PORT\r\n")
        assertThat(notify).contains("LOCATION: http://192.168.1.8:9958/description.xml\r\n")
        assertThat(notify).contains("NTS: ssdp:alive\r\n")
        assertThat(notify).contains("USN: uuid:ABC::urn:schemas-upnp-org:device:MediaRenderer:1\r\n")
        assertThat(notify).contains("NT: urn:schemas-upnp-org:device:MediaRenderer:1\r\n")
        assertThat(notify).endsWith("\r\n\r\n")
    }

    @Test
    fun `http date is gmt in rfc 1123 format`() {
        // 2026-12-14 12:00:00 UTC 是周一
        assertThat(Ssdp.httpDate(1_797_249_600_000L)).isEqualTo("Mon, 14 Dec 2026 12:00:00 GMT")
    }
}
