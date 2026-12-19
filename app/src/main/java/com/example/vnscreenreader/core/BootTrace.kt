package com.example.vnscreenreader.core

import android.content.Context
import android.os.Process

/**
 * Mốc khởi động ghi vào nhật ký chẩn đoán ([Diag]) từ giây đầu tiên của tiến trình, kể cả lúc máy còn khóa.
 *
 * Vì sao: người dùng khiếm thị không nhập được mã mở khóa sau khi khởi động lại, mà nhật ký cũ chỉ có dòng START LÚC ĐÃ MỞ KHÓA, tức không biết gì về giai đoạn
 * còn khóa. Các mốc dưới đây (APP, SERVICE, BOOT, SESSION) cho biết tiến trình có dậy lúc đó không, dịch vụ có được gắn không, phiên đọc dựng được không và
 * lỗi nào làm nó hỏng. Chỉ ghi siêu dữ liệu (mã tiến trình, trạng thái mở khóa), không ghi nội dung màn hình.
 *
 * Không bao giờ ném lỗi: không ghi được nhật ký thì thôi, tuyệt đối không làm hỏng việc khởi động.
 */
object BootTrace {

    @Volatile private var attached = false

    /**
     * Gắn nhật ký vào tệp ở bộ nhớ bảo vệ theo thiết bị (mở được ngay khi máy khởi động xong) và áp công tắc "nhật ký chẩn đoán" của người dùng, TRƯỚC khi ghi
     * dòng nào. Gọi lại vô hại; chỉ đánh dấu đã gắn khi thành công nên lần sau còn thử lại.
     */
    fun attach(context: Context?) {
        if (attached || context == null) return
        try {
            val app = context.applicationContext ?: context
            Diag.enabled = SettingsRepository(app).diagnosticsEnabled
            Diag.init(DeviceStorage.diagFile(app))
            attached = true
        } catch (e: RuntimeException) {
            // Không có nhật ký thì thôi.
        } catch (e: LinkageError) {
            // Khởi tạo tĩnh hỏng lúc máy còn khóa: như trên.
        }
    }

    /** Ghi một mốc [tag] kèm mã tiến trình, trạng thái mở khóa và [detail]. */
    fun mark(context: Context?, tag: String, detail: () -> String = { "" }) {
        attach(context)
        Diag.log(tag) {
            val unlocked = try {
                context?.let { DeviceStorage.isUnlocked(it) }
            } catch (e: RuntimeException) {
                null
            }
            "pid=${Process.myPid()} unlocked=$unlocked ${detail()}".trimEnd()
        }
    }
}
