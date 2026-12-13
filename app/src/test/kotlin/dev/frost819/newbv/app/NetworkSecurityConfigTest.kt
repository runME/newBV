package dev.frost819.newbv.app

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 网络安全配置的回归测试。
 *
 * 正式包（release / preview）的配置一旦被改回「全局明文 + 信任用户 CA」，应用就能被中间人代理解密、
 * 也能被降级到明文，而且不会有任何测试或运行期征兆。这里直接解析 XML，把约定钉住：
 * - 正式包默认禁止明文、只信任系统 CA，仅按域名放行 B 站 CDN；
 * - debug 包才允许全局明文与用户 CA（抓包用）。
 */
class NetworkSecurityConfigTest {
    /** 正式包放行明文的域名（含子域名）。改动时同步改 XML 里的注释与 AGENTS.md。 */
    private val expectedCleartextDomains =
        setOf("bilivideo.com", "bilivideo.cn", "szbdyd.com", "akamaized.net", "hdslb.com", "biliimg.com")

    @Test
    fun `release config forbids cleartext by default`() {
        val root = loadConfig(sourceSet = "main")

        val base = root.singleChild("base-config")
        assertThat(base.getAttribute("cleartextTrafficPermitted")).isEqualTo("false")
    }

    @Test
    fun `release config trusts system cas only`() {
        val root = loadConfig(sourceSet = "main")

        val anchors = root.descendants("certificates").map { it.getAttribute("src") }

        // 用户安装的 CA 只应出现在 debug 包的配置里：它意味着任何装了代理证书的网络都能解密流量
        assertThat(anchors).isNotEmpty()
        assertThat(anchors).containsNoDuplicates()
        assertThat(anchors).containsExactly("system")
        assertThat(root.descendants("debug-overrides")).isEmpty()
    }

    @Test
    fun `release config permits cleartext only for bilibili cdn domains`() {
        val root = loadConfig(sourceSet = "main")

        val domainConfigs = root.descendants("domain-config")
        assertThat(domainConfigs).hasSize(1)
        assertThat(domainConfigs.single().getAttribute("cleartextTrafficPermitted")).isEqualTo("true")

        val domains = domainConfigs.single().descendants("domain")
        assertThat(domains.map { it.textContent.trim() }).containsExactlyElementsIn(expectedCleartextDomains)
        // 只按后缀匹配不行：i0.hdslb.com.evil.io 也以 hdslb.com 结尾，必须用域名语义（含子域名）
        assertThat(domains.all { it.getAttribute("includeSubdomains") == "true" }).isTrue()
    }

    @Test
    fun `every other element of the release config is accounted for`() {
        val root = loadConfig(sourceSet = "main")

        // 只认识 base-config 与 domain-config：多出别的节点（如 debug-overrides、pin-set）时要有意识地更新这份测试
        assertThat(root.children().map { it.tagName }).containsExactly("base-config", "domain-config")
    }

    @Test
    fun `debug config allows cleartext and user cas for packet capture`() {
        val root = loadConfig(sourceSet = "debug")

        assertThat(root.children().map { it.tagName }).containsExactly("base-config")
        assertThat(root.singleChild("base-config").getAttribute("cleartextTrafficPermitted")).isEqualTo("true")
        assertThat(root.descendants("certificates").map { it.getAttribute("src") })
            .containsExactly("system", "user")
    }

    /** 读取并解析某个源集下的配置文件；测试的工作目录是模块目录，向上找几层以免依赖具体工作目录。 */
    private fun loadConfig(sourceSet: String): Element {
        val relative = "src/$sourceSet/res/xml/$CONFIG_FILE_NAME"
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        repeat(DEPTH_LIMIT) {
            val candidate = dir?.resolve(relative)
            if (candidate?.isFile == true) {
                val factory = DocumentBuilderFactory.newInstance()
                // 本地受版本管理的文件，关掉外部实体，解析结果只取决于文件内容
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                factory.isXIncludeAware = false
                factory.isExpandEntityReferences = false
                val document = factory.newDocumentBuilder().parse(candidate)
                return document.documentElement
            }
            dir = dir?.parentFile
        }
        throw AssertionError("$relative not found from ${System.getProperty("user.dir")}")
    }

    private fun Element.singleChild(tagName: String): Element =
        descendants(tagName).also { assertThat(it).hasSize(1) }.single()

    private fun Element.children(): List<Element> = elements().filter { it.parentNode === this }

    private fun Element.descendants(tagName: String): List<Element> = elements().filter { it.tagName == tagName }

    private fun Element.elements(): List<Element> {
        val nodes = getElementsByTagName("*")
        return buildList {
            for (i in 0 until nodes.length) {
                val node = nodes.item(i)
                if (node is Element) add(node)
            }
        }
    }

    private companion object {
        const val CONFIG_FILE_NAME = "network_security_config.xml"

        /** 模块目录之上的层数上限：app/ → 仓库根 → 上一级。 */
        const val DEPTH_LIMIT = 4
    }
}
