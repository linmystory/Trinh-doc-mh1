package com.example.vnscreenreader

import android.content.Context
import android.os.Build
import com.example.vnscreenreader.core.CrashLogStore
import com.example.vnscreenreader.core.DeviceStorage
import com.example.vnscreenreader.core.Diag
import com.example.vnscreenreader.core.DiagFormat
import com.example.vnscreenreader.core.SettingsRepository
import com.example.vnscreenreader.core.StoragePolicy
import java.io.File

/**
 * Cài bộ bắt lỗi sập và ghi nhật ký lỗi vào bộ nhớ RIÊNG của ứng dụng (`crash_logs` trong bộ nhớ bảo vệ theo thiết bị, xem
 * [DeviceStorage]: nhờ vậy lỗi xảy ra lúc máy chưa mở khóa cũng được ghi), không bao giờ ra bộ nhớ chung và không cần quyền.
 * Giới hạn dung lượng/số tệp nằm ở [CrashLogStore]. Có công tắc tắt trong cài đặt.
 * Gọi [install] một lần ở [VnApplication.onCreate]; dịch vụ trợ năng chạy cùng tiến trình nên lỗi sập của nó cũng được ghi.
 */
object CrashLogger {

    @Volatile private var store: CrashLogStore? = null
    @Volatile private var settings: SettingsRepository? = null
    @Volatile private var header: String = ""
    private var installed = false

    @Synchronized
    fun install(context: Context) {
        val app = context.applicationContext
        store = store ?: CrashLogStore(File(DeviceStorage.filesDir(app), StoragePolicy.CRASH_DIR))
        settings = settings ?: SettingsRepository(app)
        header = describe(app)
        if (installed) return
        installed = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                // Cả nhật ký chẩn đoán cũng ghi dòng này (ngay, trên luồng đang sập): người dùng chỉ cần chép MỘT nhật ký là thấy lỗi nào làm tiến trình chết.
                Diag.logNow("CRASH") { "thread=${thread.name} ${DiagFormat.exception(error)}" }
            } catch (ignored: Throwable) {
                // như dưới
            }
            try {
                if (enabled()) store?.recordFatal(header, thread.name, error)
            } catch (ignored: Throwable) {
                // Ghi nhật ký hỏng thì thôi: tuyệt đối không được che mất lỗi gốc.
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Kho nhật ký dùng cho màn hình xem/chia sẻ (cùng thư mục với bộ ghi). */
    fun store(context: Context): CrashLogStore {
        store?.let { return it }
        install(context)
        return checkNotNull(store)
    }

    /** Ghi một lỗi đã bắt được (ứng dụng vẫn chạy). Lặp lại liên tục sẽ bị gộp/giới hạn. */
    fun recordNonFatal(tag: String, error: Throwable) {
        try {
            // Dòng ERROR trong nhật ký chẩn đoán: lớp lỗi, thông điệp và vài khung ngăn xếp đầu (xem [DiagFormat.exception]).
            Diag.log("ERROR") { "$tag: ${DiagFormat.exception(error)}" }
            if (enabled()) store?.recordNonFatal(header, tag, error)
        } catch (ignored: Throwable) {
            // như trên
        }
    }

    private fun enabled(): Boolean = settings?.crashLogEnabled ?: true

    private fun describe(context: Context): String {
        val version = try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            "${info.versionName} (${info.longVersionCode})"
        } catch (e: Exception) {
            "?"
        }
        return "app: $version\ndevice: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})"
    }
}
