package com.example.vnscreenreader

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Lời giải thích quyền cho người dùng (trang Trợ giúp) và tài liệu (README) phải theo kịp manifest: thêm một quyền mà quên mô tả thì bài này đỏ.
 */
class PermissionDocTest {
    private val root = listOf(File("."), File("..")).first { File(it, "settings.gradle.kts").isFile }

    /** Quyền → (từ khóa tiếng Việt, từ khóa tiếng Anh) phải có trong câu trợ giúp về quyền. */
    private val keywords = mapOf(
        "android.permission.VIBRATE" to ("Rung" to "Vibration"),
        "android.permission.INTERNET" to ("mạng Internet" to "Internet"),
        "android.permission.RECEIVE_BOOT_COMPLETED" to ("khởi động xong" to "finished starting"),
        "android.permission.CAMERA" to ("Camera" to "Camera"),
        "android.permission.ACCESS_FINE_LOCATION" to ("vị trí" to "location"),
        "android.permission.ACCESS_COARSE_LOCATION" to ("vị trí" to "location"),
        "android.permission.READ_PHONE_STATE" to ("trạng thái điện thoại" to "phone state"),
        "android.permission.READ_CALL_LOG" to ("nhật ký cuộc gọi" to "call log"),
        "android.permission.READ_CONTACTS" to ("danh bạ" to "contacts"),
    )

    private fun parse(path: String) =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(root, path)).documentElement

    private fun declaredPermissions(): List<String> {
        val nodes = parse("app/src/main/AndroidManifest.xml").getElementsByTagName("uses-permission")
        return (0 until nodes.length).map { nodes.item(it) as Element }
            .filter { it.getAttribute("tools:node") != "remove" }
            .map { it.getAttribute("android:name") }
    }

    private fun helpText(folder: String): String {
        val nodes = parse("app/src/main/res/$folder/strings.xml").getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) as Element }
            .first { it.getAttribute("name") == "hp_perm_body" }.textContent
    }

    @Test
    fun theHelpPageMentionsEveryPermissionTheManifestDeclares() {
        val declared = declaredPermissions()
        assertTrue("không đọc được quyền nào từ manifest", declared.isNotEmpty())
        val vi = helpText("values-vi")
        val en = helpText("values")
        for (permission in declared) {
            val words = keywords[permission]
            assertTrue("$permission chưa được mô tả: thêm vào hp_perm_body (mọi ngôn ngữ), README và bảng trong bài này", words != null)
            assertTrue("tiếng Việt thiếu \"${words!!.first}\" cho $permission: $vi", vi.contains(words.first, ignoreCase = true))
            assertTrue("tiếng Anh thiếu \"${words.second}\" cho $permission: $en", en.contains(words.second, ignoreCase = true))
        }
    }

    @Test
    fun theReadmeListsEveryPermissionByName() {
        val readme = File(root, "README.md").readText()
        val section = readme.substringAfter("\n## Quyền (manifest)", "").substringBefore("\n## ")
        assertTrue("README thiếu mục \"## Quyền (manifest)\"", section.isNotBlank())
        for (permission in declaredPermissions()) {
            val name = permission.substringAfterLast('.')
            assertTrue("README chưa nêu `$name`", section.contains("`$name`"))
        }
    }
}
