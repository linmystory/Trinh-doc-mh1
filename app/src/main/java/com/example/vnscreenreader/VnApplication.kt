package com.example.vnscreenreader

import android.app.Application
import android.util.Log
import com.example.vnscreenreader.core.BootTrace
import com.example.vnscreenreader.core.DeviceStorage
import com.example.vnscreenreader.core.ExitReasonLog
import com.example.vnscreenreader.core.Texts
import com.example.vnscreenreader.i18n.ResourceTexts

/** Cài bộ ghi lỗi và nguồn chuỗi theo tài nguyên Android trước mọi Activity/Service. */
class VnApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Mốc đầu tiên của tiến trình, ghi TRƯỚC mọi bước khác và cả khi máy còn khóa (nhật ký ở bộ nhớ bảo vệ theo thiết bị): sau khởi động lại nhật ký cho biết
        // tiến trình có dậy lúc máy còn khóa hay không. BootTrace không bao giờ ném lỗi.
        BootTrace.mark(this, "APP") { "created" }
        // Lý do các lần tiến trình bị kết thúc gần đây (hệ thống tắt vì thiếu bộ nhớ, bộ đóng băng, người dùng dừng...): chạy nền, không bao giờ ném lỗi.
        ExitReasonLog.logRecent(this)
        // Bộ ghi lỗi sập cài TRƯỚC để lỗi khởi tạo phía sau cũng được ghi lại. Mỗi bước tự bọc lỗi: một bước hỏng không
        // được kéo sập cả tiến trình (ứng dụng vẫn chạy với chuỗi tiếng Việt dự phòng của Texts).
        try {
            // Nâng cấp từ bản lưu ở bộ nhớ thường: chuyển cài đặt và nhật ký sang bộ nhớ bảo vệ theo thiết bị (chỉ khi máy đã mở khóa;
            // sau khởi động lại chưa mở khóa thì không làm gì, dịch vụ sẽ làm khi nhận ACTION_USER_UNLOCKED).
            DeviceStorage.migrate(this)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Không chuyển được dữ liệu sang bộ nhớ bảo vệ theo thiết bị", e)
        }
        try {
            CrashLogger.install(this)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Không cài được bộ ghi lỗi", e)
        }
        // Vòng đời các màn hình vào nhật ký hoạt động (chỉ ghi khi người dùng đang bật nhật ký).
        registerActivityLifecycleCallbacks(ScreenLifecycleLogger())
        try {
            Texts.provider = ResourceTexts(this)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Không cài được nguồn chuỗi theo tài nguyên", e)
        }
        BootTrace.mark(this, "APP") { "ready" }
    }

    private companion object {
        const val TAG = "VnApplication"
    }
}
