package dev.frost819.newbv.app.network.cast

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * 接收端对外的三份 XML：占位符替换与真实 assets 的内容。
 *
 * 单测跑在 `app/` 目录下，直接读 `src/main/assets/cast/`，顺便守住资源没被打包错位。
 */
class CastXmlTest {
    private val assets = File("src/main/assets/cast")

    @Test
    fun `device description fills the uuid and the display name`() {
        val xml = CastXml { name -> File(assets, name).takeIf { it.exists() }?.readBytes() }

        val description = xml.deviceDescription(uuid = "ABC123", friendlyName = "客厅的电视")

        assertThat(description).isNotNull()
        assertThat(description).contains("<UDN>uuid:ABC123</UDN>")
        assertThat(description).contains("<friendlyName>客厅的电视</friendlyName>")
        assertThat(description).doesNotContain("{{UUID}}")
        assertThat(description).doesNotContain("{{NAME}}")
        // 手机端据这些字段判定是 B 站自家设备
        assertThat(description).contains("<modelDescription>云视听小电视</modelDescription>")
        assertThat(description).contains("<serviceType>urn:app-bilibili-com:service:NirvanaControl:3</serviceType>")
        assertThat(description).contains("<SCPDURL>dlna/AVTransport.xml</SCPDURL>")
    }

    @Test
    fun `display name is escaped as xml text`() {
        val xml = CastXml { name -> File(assets, name).takeIf { it.exists() }?.readBytes() }

        assertThat(
            xml.deviceDescription(uuid = "U", friendlyName = "A&B <TV>"),
        ).contains("<friendlyName>A&amp;B &lt;TV&gt;</friendlyName>")
    }

    @Test
    fun `scpd files are served as shipped`() {
        val xml = CastXml { name -> File(assets, name).takeIf { it.exists() }?.readBytes() }

        assertThat(xml.nirvanaControl()).contains("<name>GetAppInfo</name>")
        assertThat(xml.avTransportScpd()).contains("<name>GetPositionInfo</name>")
    }

    @Test
    fun `missing resources yield null instead of throwing`() {
        val xml = CastXml { null }

        assertThat(xml.deviceDescription(uuid = "U", friendlyName = "N")).isNull()
        assertThat(xml.nirvanaControl()).isNull()
        assertThat(xml.avTransportScpd()).isNull()
    }
}
