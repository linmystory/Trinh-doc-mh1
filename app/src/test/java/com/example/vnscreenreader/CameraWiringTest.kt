package com.example.vnscreenreader

import com.example.vnscreenreader.vision.CodeFormat
import com.example.vnscreenreader.vision.CodeType
import com.example.vnscreenreader.vision.ShareFiles
import java.io.File
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Các mối nối của tính năng camera mà trình biên dịch không bắt được: manifest, FileProvider, nơi duy nhất được mở kết nối mạng, và việc không bao giờ
 * ghi khóa API, nội dung gửi đi hay ảnh vào nhật ký. Đều là kiểm tra mã nguồn/tài nguyên (không chạy được Android thật).
 */
class CameraWiringTest {

    private fun projectFile(relative: String): File =
        listOf(File(relative), File("app/$relative")).firstOrNull { it.exists() }
            ?: throw AssertionError("Không tìm thấy $relative (thư mục chạy test: ${File(".").absoluteFile.normalize()})")

    private val javaRoot = "src/main/java/com/example/vnscreenreader"

    private fun sources(subDir: String? = null): List<File> {
        val dir = projectFile(if (subDir == null) "src/main/java" else "$javaRoot/$subDir")
        return dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }

    private fun documentOf(file: File) = DocumentBuilderFactory.newInstance().apply {
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        isXIncludeAware = false
        isExpandEntityReferences = false
    }.newDocumentBuilder().parse(file)

    private fun children(parent: Element, name: String): List<Element> {
        val nodes = parent.childNodes
        return (0 until nodes.length).map { nodes.item(it) }.filterIsInstance<Element>().filter { it.tagName == name }
    }

    private fun application(): Element = children(documentOf(projectFile("src/main/AndroidManifest.xml")).documentElement, "application").single()

    private fun component(tag: String, name: String): Element =
        children(application(), tag).singleOrNull { it.getAttribute("android:name") == name }
            ?: throw AssertionError("Manifest thiếu <$tag android:name=\"$name\">")

    @Test
    fun cameraScreensAreDeclaredAndNotExported() {
        assertEquals("false", component("activity", ".camera.CameraActivity").getAttribute("android:exported"))
        assertEquals("false", component("activity", ".camera.CloudSettingsActivity").getAttribute("android:exported"))
    }

    @Test
    fun theGestureActionLaunchesTheDeclaredCameraScreen() {
        val source = projectFile("$javaRoot/service/ActionDispatcher.kt").readText()
        val fqcn = Regex("""const val CAMERA_ACTIVITY_CLASS = "([^"]+)"""").find(source)?.groupValues?.get(1)
        assertNotNull("ActionDispatcher thiếu CAMERA_ACTIVITY_CLASS", fqcn)
        val prefix = "com.example.vnscreenreader"
        assertTrue(fqcn!!.startsWith("$prefix."))
        // Tên đầy đủ trong mã phải ứng với tên rút gọn khai báo trong manifest.
        component("activity", fqcn.removePrefix(prefix))
    }

    @Test
    fun theShareReceiverAcceptsOnlySingleImages() {
        val receiver = component("activity", ".camera.ShareReceiverActivity")
        // Exported vì ứng dụng khác phải gọi được; bù lại chỉ nhận đúng một bộ lọc: SEND ảnh (mã còn kiểm content:// và giới hạn kích thước).
        assertEquals("true", receiver.getAttribute("android:exported"))
        val filter = children(receiver, "intent-filter").single()
        assertEquals(setOf("android.intent.action.SEND"), children(filter, "action").map { it.getAttribute("android:name") }.toSet())
        assertEquals(setOf("android.intent.category.DEFAULT"), children(filter, "category").map { it.getAttribute("android:name") }.toSet())
        assertEquals(setOf("image/*"), children(filter, "data").map { it.getAttribute("android:mimeType") }.toSet())
    }

    @Test
    fun theFileProviderIsPrivateAndServesOnlyTheShareFolder() {
        val provider = component("provider", "androidx.core.content.FileProvider")
        val suffix = Regex("""const val AUTHORITY_SUFFIX = "([^"]+)"""").find(projectFile("$javaRoot/camera/ImageShare.kt").readText())?.groupValues?.get(1)
        assertNotNull("ImageShare thiếu AUTHORITY_SUFFIX", suffix)
        assertEquals("\${applicationId}$suffix", provider.getAttribute("android:authorities"))
        assertEquals("không cho ứng dụng khác truy cập thẳng nhà cung cấp", "false", provider.getAttribute("android:exported"))
        assertEquals("true", provider.getAttribute("android:grantUriPermissions"))
        val meta = children(provider, "meta-data").single()
        assertEquals("android.support.FILE_PROVIDER_PATHS", meta.getAttribute("android:name"))
        assertEquals("@xml/file_paths", meta.getAttribute("android:resource"))

        val paths = documentOf(projectFile("src/main/res/xml/file_paths.xml")).documentElement
        val entries = (0 until paths.childNodes.length).map { paths.childNodes.item(it) }.filterIsInstance<Element>()
        val only = entries.single()
        assertEquals("chỉ thư mục tạm của cache, không phải filesDir hay bộ nhớ ngoài", "cache-path", only.tagName)
        assertEquals("${ShareFiles.DIR}/", only.getAttribute("path"))
    }

    @Test
    fun onlyTheCloudClientOpensNetworkConnections() {
        val network = Regex("""\b(HttpURLConnection|HttpsURLConnection|openConnection|URL\(|Socket\(|HttpClient|okhttp)|java\.net\.""")
        val offenders = sources().filter { it.name != "CloudClient.kt" }.filter { network.containsMatchIn(it.readText()) }.map { it.name }
        assertEquals("chỉ CloudClient được mở kết nối mạng", emptyList<String>(), offenders)
    }

    @Test
    fun noPlainHttpAddressesInCode() {
        val offenders = sources().filter { it.readText().contains("\"http://") }.map { it.name }
        assertEquals("địa chỉ http:// không mã hóa bị cấm", emptyList<String>(), offenders)
    }

    @Test
    fun cloudAiStaysOffUntilTheUserTurnsItOn() {
        val store = projectFile("$javaRoot/camera/CloudSettingsStore.kt").readText()
        assertTrue("mặc định phải TẮT", Regex("""getBoolean\(K_ENABLED,\s*false\)""").containsMatchIn(store))
    }

    /**
     * `ai/mlkit/MlKitBarcodeScanner.kt` chỉ biên dịch được trên CI (cần ML Kit thật) nên trình biên dịch cục bộ không bắt được việc quên ánh xạ một định dạng/loại mã
     * hay ai đó viết số thẳng vào `when`. Kiểm bằng mã nguồn: mỗi giá trị (trừ UNKNOWN) phải có nhánh dùng ĐÚNG hằng của thư viện, và không nhánh nào là số trần.
     */
    @Test
    fun barcodeScannerMapsEveryFormatAndTypeWithTheLibraryConstants() {
        val source = projectFile("$javaRoot/ai/mlkit/MlKitBarcodeScanner.kt").readText()
        for (format in CodeFormat.values().filter { it != CodeFormat.UNKNOWN }) {
            assertTrue("thiếu ánh xạ Barcode.FORMAT_* -> CodeFormat.${format.name}",
                Regex("""Barcode\.FORMAT_[A-Z0-9_]+\s*->\s*CodeFormat\.${format.name}\b""").containsMatchIn(source))
        }
        for (type in CodeType.values().filter { it != CodeType.UNKNOWN }) {
            assertTrue("thiếu ánh xạ Barcode.TYPE_* -> CodeType.${type.name}",
                Regex("""Barcode\.TYPE_[A-Z0-9_]+\s*->\s*CodeType\.${type.name}\b""").containsMatchIn(source))
        }
        assertFalse("không viết số trần trong when (dùng hằng của thư viện)", Regex("""(?m)^\s*-?\d+\s*->""").containsMatchIn(source))
        assertTrue("giá trị lạ phải rơi về UNKNOWN", source.contains("else -> CodeFormat.UNKNOWN") && source.contains("else -> CodeType.UNKNOWN"))
    }

    @Test
    fun cameraCodeNeverUsesPlainLoggingApis() {
        val plain = Regex("""\bLog\.[a-z]\(|\bprintln\(|printStackTrace""")
        val offenders = (sources("camera") + sources("vision")).filter { plain.containsMatchIn(it.readText()) }.map { it.name }
        assertEquals("chỉ ghi nhật ký qua Diag (có tiêu đề riêng và có thể tắt)", emptyList<String>(), offenders)
    }

    @Test
    fun diagLogsNeverCarryKeysRequestBodiesOrImageData() {
        val forbidden = Regex("""(?i)\b(apikey|api_key|secret|bearer|authorization|x-api-key|base64|requestbody|responsebody|body|key|password|token)\b""")
        val problems = ArrayList<String>()
        for (file in sources("camera") + sources("vision")) {
            for (block in logBlocks(file.readText())) {
                forbidden.find(block)?.let { problems += "${file.name}: ${it.value} trong ${block.replace('\n', ' ').take(120)}" }
            }
        }
        assertEquals("nhật ký chỉ được chứa tên lớp lỗi, kích thước, số đếm, thời gian", emptyList<String>(), problems)
    }

    @Test
    fun logBlockExtractorFindsNestedBraces() {
        val sample = "Diag.log(\"X\") { \"a=\${b.size} c=\${if (d) 1 else 2}\" }\nfoo()\nDiag.log(\"Y\") { val r = 1\n \"r=\$r\" }"
        val blocks = logBlocks(sample)
        assertEquals(2, blocks.size)
        assertTrue(blocks[0].contains("if (d)"))
        assertTrue(blocks[1].contains("val r = 1"))
        assertFalse(blocks[0].contains("foo()"))
    }

    /** Lấy phần thân (từ dấu mở ngoặc nhọn đầu tiên đến dấu đóng tương ứng) của từng lời gọi `Diag.log(...) { ... }`. */
    private fun logBlocks(text: String): List<String> {
        val blocks = ArrayList<String>()
        var from = 0
        while (true) {
            val at = text.indexOf("Diag.log(", from)
            if (at < 0) break
            val open = text.indexOf('{', at)
            require(open > 0) { "Diag.log không có lambda" }
            var depth = 0
            var i = open
            var closed = false
            while (i < text.length && !closed) {
                when (text[i]) {
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) closed = true
                    }
                }
                if (!closed) i++
            }
            blocks += text.substring(open, minOf(i + 1, text.length))
            from = i + 1
        }
        return blocks
    }
}
