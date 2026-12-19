package com.example.vnscreenreader.core

import android.app.ActivityManager
import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Tên và mô tả lý do một tiến trình của ứng dụng đã bị kết thúc (`ApplicationExitInfo.reason`). Thuần hàm, kiểm thử bằng JVM.
 *
 * Vì sao: dịch vụ trợ năng bị hệ thống tắt (thiếu bộ nhớ, bộ đóng băng ứng dụng, người dùng/hệ thống dừng...) thì không có hàm callback nào của ứng dụng chạy, nên nhật ký
 * thường chỉ có khoảng trống giữa hai lần khởi động. Hệ thống lưu lý do kết thúc của vài tiến trình gần nhất; đọc nó lúc khởi động cho biết lần trước tiến trình chết vì sao.
 *
 * Số nguyên là các hằng công khai `ApplicationExitInfo.REASON_*` (tài liệu developer.android.com); dùng số để không phụ thuộc lớp Android khi kiểm thử.
 */
object ExitReasons {
    fun name(reason: Int): String = when (reason) {
        0 -> "UNKNOWN"
        1 -> "EXIT_SELF"
        2 -> "SIGNALED"
        3 -> "LOW_MEMORY"
        4 -> "CRASH"
        5 -> "CRASH_NATIVE"
        6 -> "ANR"
        7 -> "INITIALIZATION_FAILURE"
        8 -> "PERMISSION_CHANGE"
        9 -> "EXCESSIVE_RESOURCE_USAGE"
        10 -> "USER_REQUESTED"
        11 -> "USER_STOPPED"
        12 -> "DEPENDENCY_DIED"
        13 -> "OTHER"
        14 -> "FREEZER"
        15 -> "PACKAGE_STATE_CHANGE"
        16 -> "PACKAGE_UPDATED"
        else -> "CODE_$reason"
    }

    /** Một dòng mô tả một lần tiến trình bị kết thúc. [description] do hệ thống đặt (không có nội dung màn hình), cắt ngắn. */
    fun describe(timestampMs: Long, reason: Int, status: Int, importance: Int, pid: Int, processName: String?, description: String?): String {
        val at = SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT).format(Date(timestampMs))
        val text = description?.replace('\n', ' ')?.replace('\r', ' ')?.trim().orEmpty().take(MAX_DESCRIPTION)
        return "process exit at=$at reason=${name(reason)}($reason) status=$status importance=$importance pid=$pid " +
            "process=${processName.orEmpty()}" + if (text.isEmpty()) "" else " desc=\"$text\""
    }

    /** Chỉ giữ các lần kết thúc MỚI hơn mốc đã ghi, từ cũ đến mới, tối đa [limit] lần gần nhất. [timestamps] theo thứ tự bất kỳ; trả về chỉ số vào danh sách gốc. */
    fun newerThan(timestamps: List<Long>, lastLogged: Long, limit: Int): List<Int> =
        timestamps.withIndex()
            .filter { it.value > lastLogged }
            .sortedBy { it.value }
            .takeLast(limit.coerceAtLeast(0))
            .map { it.index }

    private const val MAX_DESCRIPTION = 120
}

/**
 * Ghi lý do các lần tiến trình bị kết thúc gần đây vào nhật ký chẩn đoán lúc tiến trình khởi động (thẻ EXIT). Chạy trên luồng nền riêng vì phải hỏi hệ thống;
 * không bao giờ ném lỗi và không làm chậm việc khởi động. Mốc "đã ghi tới đâu" nằm trong một tệp nhỏ cạnh tệp nhật ký (bộ nhớ bảo vệ theo thiết bị, mở được cả lúc còn khóa)
 * để mỗi lần kết thúc chỉ ghi một lần.
 */
object ExitReasonLog {
    private const val MAX_ENTRIES = 5
    private const val MARKER_NAME = "diag_exit_marker"

    fun logRecent(context: Context) {
        val app = context.applicationContext ?: context
        val thread = Thread({ logNow(app) }, "vn-exit-log")
        thread.isDaemon = true
        thread.start()
    }

    /** Chạy trên luồng nền. Không ném lỗi: không đọc được lý do thì thôi, đây chỉ là thông tin chẩn đoán. */
    private fun logNow(app: Context) {
        try {
            BootTrace.attach(app)
            val manager = app.getSystemService(ActivityManager::class.java) ?: return
            val marker = File(DeviceStorage.diagFile(app).absoluteFile.parentFile, MARKER_NAME)
            val exits = manager.getHistoricalProcessExitReasons(app.packageName, 0, MAX_ENTRIES)
            val fresh = ExitReasons.newerThan(exits.map { it.timestamp }, readMarker(marker), MAX_ENTRIES)
            for (index in fresh) {
                val info = exits[index]
                Diag.log("EXIT") {
                    ExitReasons.describe(info.timestamp, info.reason, info.status, info.importance, info.pid, info.processName, info.description)
                }
            }
            if (fresh.isNotEmpty()) writeMarker(marker, fresh.maxOf { exits[it].timestamp })
        } catch (e: RuntimeException) {
            // Không đọc được lý do thì thôi.
        } catch (e: java.io.IOException) {
            // Như trên.
        }
    }

    private fun readMarker(file: File): Long = try {
        if (file.isFile) file.readText(Charsets.UTF_8).trim().toLongOrNull() ?: 0L else 0L
    } catch (e: java.io.IOException) {
        0L
    }

    private fun writeMarker(file: File, timestamp: Long) {
        file.parentFile?.mkdirs()
        file.writeText(timestamp.toString(), Charsets.UTF_8)
    }
}
