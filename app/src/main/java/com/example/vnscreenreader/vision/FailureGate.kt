package com.example.vnscreenreader.vision

/**
 * Đếm các khung hình thất bại LIÊN TIẾP của một chế độ để báo người dùng ĐÚNG MỘT LẦN cho mỗi chuỗi lỗi.
 *
 * Vì sao cần: người khiếm thị không có gì để nhìn nên khi bộ nhận dạng hỏng liên tục (mô hình chưa sẵn sàng, thiếu bộ nhớ...)
 * màn hình camera chỉ im lặng và họ tưởng trước ống kính không có gì. Một khung thành công xóa chuỗi, nên lần hỏng sau lại được báo.
 * Đổi chế độ cũng xóa chuỗi: lỗi của chế độ này không được đổ cho chế độ khác.
 *
 * Không phụ thuộc Android. Chỉ gọi từ luồng chính (cùng luồng với bộ điều phối kết quả) nên không cần khóa.
 */
class FailureGate(private val threshold: Int = DEFAULT_THRESHOLD) {
    private var mode: CameraMode? = null
    private var consecutive = 0
    private var reported = false

    init {
        require(threshold >= 1) { "threshold phải >= 1" }
    }

    /** Gọi khi một khung của [mode] thất bại. Trả true ĐÚNG MỘT LẦN khi số lần hỏng liên tiếp đạt ngưỡng. */
    fun failed(mode: CameraMode): Boolean {
        if (this.mode != mode) {
            this.mode = mode
            consecutive = 0
            reported = false
        }
        if (consecutive < Int.MAX_VALUE) consecutive++
        if (consecutive >= threshold && !reported) {
            reported = true
            return true
        }
        return false
    }

    /** Một khung phân tích thành công: xóa chuỗi lỗi và cho phép báo lại ở lần hỏng kế tiếp. */
    fun succeeded() {
        consecutive = 0
        reported = false
    }

    fun reset() {
        mode = null
        consecutive = 0
        reported = false
    }

    companion object {
        /** 3 khung hỏng liên tiếp (khoảng vài giây ở chế độ chậm nhất) mới báo, để một lần lỗi thoáng qua không làm phiền. */
        const val DEFAULT_THRESHOLD = 3
    }
}
