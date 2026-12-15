package dev.frost819.newbv.app.network.cast

/**
 * 接收端对外的三份 XML。
 *
 * 都在 `assets/cast/` 下，内容与云视听小电视一致（参考 ATV-Bilibili-demo）：
 * - `DLNAInfo.xml`：设备描述。`{{UUID}}` 换成本机 UUID，`{{NAME}}` 换成显示名（手机投屏列表里显示的就是它）
 * - `NirvanaControl.xml`：自定义服务 NirvanaControl 的 SCPD
 * - `AVTransport.xml`：标准 AVTransport 服务的 SCPD
 *
 * 首次用到时读一次，之后缓存。读不到（资源缺失）时各接口返回 null，对应的 HTTP 请求回 404，
 * 手机端只是发现不了设备，不影响播放。
 *
 * @param xmlProvider 按资源名返回字节；不存在返回 null。生产环境读 assets，单测给一个 Map
 */
class CastXml(
    private val xmlProvider: (String) -> ByteArray?,
) {
    private val deviceDescription: String? by lazy { load(DEVICE_DESCRIPTION_FILE) }
    private val nirvanaControl: String? by lazy { load(NIRVANA_CONTROL_FILE) }
    private val avTransportScpd: String? by lazy { load(AV_TRANSPORT_FILE) }

    /**
     * 设备描述（`/description.xml`）。
     *
     * @param uuid 设备 UUID，填进 `<UDN>`
     * @param friendlyName 显示名，填进 `<friendlyName>`
     * @return 填好占位符的 XML；资源缺失时为 null
     */
    fun deviceDescription(
        uuid: String,
        friendlyName: String,
    ): String? =
        deviceDescription
            ?.replace(UUID_PLACEHOLDER, uuid)
            ?.replace(NAME_PLACEHOLDER, escapeXmlText(friendlyName))

    /** NirvanaControl 的 SCPD（`/dlna/NirvanaControl.xml`）；资源缺失时为 null。 */
    fun nirvanaControl(): String? = nirvanaControl

    /** AVTransport 的 SCPD（`/dlna/AVTransport.xml`）；资源缺失时为 null。 */
    fun avTransportScpd(): String? = avTransportScpd

    private fun load(name: String): String? = xmlProvider(name)?.toString(Charsets.UTF_8)

    companion object {
        /** 设备描述资源名。 */
        const val DEVICE_DESCRIPTION_FILE = "DLNAInfo.xml"

        /** NirvanaControl SCPD 资源名。 */
        const val NIRVANA_CONTROL_FILE = "NirvanaControl.xml"

        /** AVTransport SCPD 资源名。 */
        const val AV_TRANSPORT_FILE = "AVTransport.xml"

        /** 设备描述里 UUID 的占位符。 */
        const val UUID_PLACEHOLDER = "{{UUID}}"

        /** 设备描述里显示名的占位符。 */
        const val NAME_PLACEHOLDER = "{{NAME}}"

        /** 显示名里可能出现的 XML 特殊字符转义，别让一个 `&` 把整份描述弄坏。 */
        private fun escapeXmlText(text: String): String =
            text
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
    }
}
