package com.example.vnscreenreader

import com.example.vnscreenreader.vision.CloudProvider
import java.io.File
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element

/**
 * Hàng rào mạng của AI đám mây: ứng dụng chỉ được nói chuyện HTTPS với đúng các máy chủ trong [CloudProvider.hosts].
 *
 * Network Security Config không có "danh sách cấm" nên cấu hình dùng mẹo: base-config (mọi máy chủ KHÁC) chỉ tin một chứng chỉ gốc vô dụng,
 * còn mỗi máy chủ được phép có domain-config riêng tin CA của hệ thống. Test này khóa chặt từng mảnh của mẹo đó để một lần sửa tay sau này
 * không vô tình mở cửa ra mạng (kể cả cho thư viện đi kèm như ML Kit).
 *
 * Hiệu lực trên máy thật của mẹo này (và việc nó có chặn được số liệu của ML Kit) CHƯA được kiểm chứng; test chỉ bảo đảm cấu hình đúng như thiết kế.
 */
class NetworkSecurityConfigTest {

    /**
     * Máy chủ tải gói ngôn ngữ dịch của ML Kit (ngoài các máy chủ AI). Thêm máy chủ vào đây là quyết định về quyền riêng tư: phải ghi lý do trong XML.
     * CHƯA XÁC MINH máy chủ nào ML Kit thật sự dùng; xem chú thích trong network_security_config.xml.
     */
    private val modelDownloadHosts = setOf("dl.google.com")

    private val allowedHosts: Set<String> get() = CloudProvider.hosts + modelDownloadHosts

    private fun projectFile(relative: String): File =
        listOf(File(relative), File("app/$relative")).firstOrNull { it.exists() }
            ?: throw AssertionError("Không tìm thấy $relative (thư mục chạy test: ${File(".").absoluteFile.normalize()})")

    private fun parse(file: File): Document {
        val factory = DocumentBuilderFactory.newInstance()
        // Chống XXE dù đây là tệp của chính dự án: cấm DOCTYPE và thực thể ngoài.
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        factory.isXIncludeAware = false
        factory.isExpandEntityReferences = false
        return factory.newDocumentBuilder().parse(file)
    }

    private fun config(): Element = parse(projectFile("src/main/res/xml/network_security_config.xml")).documentElement

    private fun children(parent: Element, name: String): List<Element> {
        val nodes = parent.childNodes
        return (0 until nodes.length).map { nodes.item(it) }.filterIsInstance<Element>().filter { it.tagName == name }
    }

    private fun certificateSources(config: Element): List<String> =
        children(config, "trust-anchors").flatMap { children(it, "certificates") }.map { it.getAttribute("src") }

    @Test
    fun theRootIsANetworkSecurityConfigWithOneBaseAndOneDomainConfigPerAllowedHost() {
        val root = config()
        assertEquals("network-security-config", root.tagName)
        assertEquals(1, children(root, "base-config").size)
        assertEquals(CloudProvider.entries.size + modelDownloadHosts.size, children(root, "domain-config").size)
    }

    @Test
    fun domainConfigsListExactlyTheCloudProviderHostsAndTheModelDownloadHosts() {
        val hosts = children(config(), "domain-config").flatMap { children(it, "domain") }.map { it.textContent.trim() }
        assertEquals("mỗi máy chủ chỉ được khai báo một lần", hosts.size, hosts.toSet().size)
        assertEquals("danh sách máy chủ trong XML phải khớp CloudProvider.hosts cộng máy chủ tải gói ngôn ngữ", allowedHosts, hosts.toSet())
    }

    @Test
    fun theModelDownloadHostsAreNeverAnAiProviderAndAreExplainedInTheXml() {
        val xml = projectFile("src/main/res/xml/network_security_config.xml").readText()
        for (host in modelDownloadHosts) {
            assertFalse("$host không được trùng máy chủ của nhà cung cấp AI", host in CloudProvider.hosts)
            assertTrue("lý do cho phép $host phải được ghi trong XML", xml.contains("$host):") || xml.contains("($host"))
        }
        assertTrue("phải ghi rõ phần chưa xác minh", xml.contains("CHƯA XÁC MINH"))
    }

    @Test
    fun everyDomainIsAnExactHostAndNeverItsSubdomains() {
        for (domain in children(config(), "domain-config").flatMap { children(it, "domain") }) {
            assertEquals("includeSubdomains của ${domain.textContent.trim()}", "false", domain.getAttribute("includeSubdomains"))
            val host = domain.textContent.trim()
            assertFalse("$host không được có ký tự đại diện hay sơ đồ", host.contains('*') || host.contains("://") || host.contains('/'))
        }
    }

    @Test
    fun plainHttpIsNeverPermitted() {
        val root = config()
        val scopes = children(root, "base-config") + children(root, "domain-config")
        for (scope in scopes) {
            assertEquals("cleartextTrafficPermitted phải khai báo rõ là false", "false", scope.getAttribute("cleartextTrafficPermitted"))
        }
        assertFalse(projectFile("src/main/res/xml/network_security_config.xml").readText().contains("cleartextTrafficPermitted=\"true\""))
    }

    @Test
    fun everyOtherHostTrustsOnlyTheUselessAnchor() {
        val base = children(config(), "base-config").single()
        assertEquals(
            "base-config (mọi máy chủ khác) chỉ được tin chứng chỉ gốc vô dụng; thêm system/user là mở cửa ra mạng",
            listOf("@raw/nsc_no_trust_anchor"),
            certificateSources(base),
        )
    }

    @Test
    fun allowedHostsTrustOnlyTheSystemAuthorities() {
        for (domainConfig in children(config(), "domain-config")) {
            assertEquals(
                "mỗi máy chủ được phép chỉ tin CA của hệ thống (không tin CA do người dùng cài)",
                listOf("system"),
                certificateSources(domainConfig),
            )
        }
    }

    @Test
    fun thereAreNoDebugOverridesOrUserCertificatesAnywhere() {
        val text = projectFile("src/main/res/xml/network_security_config.xml").readText()
        assertFalse("bản gỡ lỗi cũng không được tin CA do người dùng cài", text.contains("<debug-overrides"))
        assertFalse(text.contains("src=\"user\""))
        assertFalse("không ghim khóa: khóa của nhà cung cấp đổi thì người dùng mất tính năng mà không có cách sửa", text.contains("<pin-set"))
    }

    @Test
    fun theManifestAppliesTheConfig() {
        val manifest = projectFile("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:networkSecurityConfig=\"@xml/network_security_config\""))
    }

    @Test
    fun theUselessAnchorIsAPublicCertificateAndCarriesNoPrivateKey() {
        val pem = projectFile("src/main/res/raw/nsc_no_trust_anchor.pem").readText()
        assertEquals("đúng một chứng chỉ", 1, Regex("-----BEGIN CERTIFICATE-----").findAll(pem).count())
        assertTrue(pem.trimEnd().endsWith("-----END CERTIFICATE-----"))
        assertFalse("khóa riêng phải bị hủy, không được nằm trong kho mã", pem.contains("PRIVATE KEY"))
    }
}
