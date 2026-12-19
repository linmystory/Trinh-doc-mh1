package com.example.vnscreenreader

import com.example.vnscreenreader.core.PermissionFeatures
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Quyền khai báo trong manifest phải đúng bằng quyền mà các tính năng thật sự cần: rung, nhận tin khởi động xong (đều loại thường), quyền của từng
 * tính năng trong [PermissionFeatures] (camera) và INTERNET (chỉ để gọi AI đám mây bằng khóa API của chính người dùng; mặc định TẮT, xem
 * `NetworkSecurityConfigTest` về danh sách máy chủ được phép).
 */
class ManifestPermissionsTest {

    private fun manifest(): String? =
        listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"))
            .firstOrNull { it.isFile }?.readText()

    private val declared = Regex("""<uses-permission\b[^>]*>""")
    private val nameOf = Regex("""android:name="([^"]+)"""")

    @Test
    fun declaredPermissions_matchTheFeaturesThatNeedThem() {
        val text = manifest()
        assumeTrue(text != null)
        val active = declared.findAll(text!!).map { it.value }.filter { !it.contains("tools:node=\"remove\"") }
            .mapNotNull { nameOf.find(it)?.groupValues?.get(1) }.toSet()
        // Ba quyền cố định đều loại thường (không hỏi người dùng): rung phản hồi; nhận LOCKED_BOOT_COMPLETED để nối lại giọng đọc ngay lúc khởi động máy;
        // INTERNET cho AI đám mây (chỉ chạy khi người dùng tự bật và dán khóa của mình).
        val expected = setOf(
            "android.permission.VIBRATE",
            "android.permission.RECEIVE_BOOT_COMPLETED",
            "android.permission.INTERNET",
        ) + PermissionFeatures.all.flatMap { it.permissions }
        assertEquals(expected, active)
    }

    @Test
    fun networkStateAndBroadAccessStayOut() {
        val text = manifest()
        assumeTrue(text != null)
        val removed = declared.findAll(text!!).map { it.value }.filter { it.contains("tools:node=\"remove\"") }.toList()
        // INTERNET nay được khai báo thật (AI đám mây); thư viện kéo theo quyền xem trạng thái mạng thì vẫn bị gỡ: ứng dụng không cần biết mạng bật hay tắt,
        // chỉ thử gọi và báo lỗi "không có mạng" khi thất bại.
        assertFalse("INTERNET không được bị gỡ khi AI đám mây còn tồn tại", removed.any { it.contains("android.permission.INTERNET") })
        assertTrue(removed.any { it.contains("android.permission.ACCESS_NETWORK_STATE") })
        for (forbidden in listOf("QUERY_ALL_PACKAGES", "READ_EXTERNAL_STORAGE", "CALL_PHONE", "ANSWER_PHONE_CALLS", "WRITE_CONTACTS", "WRITE_CALL_LOG", "RECORD_AUDIO", "ACCESS_BACKGROUND_LOCATION")) {
            val active = declared.findAll(text).map { it.value }.filter { !it.contains("tools:node=\"remove\"") }
            assertFalse("$forbidden không được khai báo khi chưa có tính năng cần nó", active.any { it.contains(forbidden) })
        }
    }

    @Test
    fun theCameraIsOptionalHardwareAndGoesThroughTheFeatureRegistry() {
        val text = manifest()
        assumeTrue(text != null)
        // Máy không có camera vẫn cài được (ứng dụng là trình đọc màn hình trước hết); quyền CAMERA chỉ nằm trong PermissionFeatures nên luôn đi kèm lời giải thích.
        assertTrue(Regex("""<uses-feature\s+android:name="android.hardware.camera"\s+android:required="false"\s*/>""").containsMatchIn(text!!))
        assertTrue(PermissionFeatures.camera.permissions == listOf("android.permission.CAMERA"))
        assertTrue(PermissionFeatures.camera in PermissionFeatures.all)
    }
}
