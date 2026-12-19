package com.example.vnscreenreader.core

/**
 * Sổ ghi "ai đang giữ vùng chạm xuyên" (xem [TapPassthroughPolicy]). Hệ thống chỉ có MỘT vùng cho mỗi màn hình: cú chạm sau mở vùng mới là thay vùng của cú
 * chạm trước. Nếu cú chạm trước (kết thúc trễ hơn) vẫn đóng vùng khi xong thì nó đóng NHẦM vùng của cú chạm sau, và cú chạm sau mất chạm xuyên giữa chừng,
 * quay về chỉ rê tay tới phím mà không gõ.
 *
 * Quy tắc: chỉ lần mở MỚI NHẤT được đóng vùng, và mỗi lần mở chỉ đóng một lần (kết quả chạm và hẹn giờ hết hạn cùng gọi [release], bên tới sau nhận false).
 * Không thread-safe: chỉ dùng trên luồng chính. O(1) thời gian và bộ nhớ.
 */
class TapRegionLease {

    private var latest = 0L
    private var open = false

    /** Mở một vùng mới (thay vùng đang mở, nếu có). Trả về thẻ để đóng đúng lần mở này. Thẻ luôn > [NONE]. */
    fun acquire(): Long {
        latest++
        open = true
        return latest
    }

    /**
     * true = [token] là lần mở mới nhất và vùng còn mở: người gọi phải đóng vùng NGAY. false = vùng đã được đóng, hoặc đã có lần mở mới hơn
     * (vùng đó thuộc về cú chạm khác, không được đóng).
     */
    fun release(token: Long): Boolean {
        if (!open || token != latest) return false
        open = false
        return true
    }

    /** Dịch vụ đóng: mọi thẻ cũ hết hiệu lực (vùng không còn mở nên [release] luôn trả false). true = còn vùng đang mở cần đóng. */
    fun releaseAll(): Boolean {
        val wasOpen = open
        open = false
        return wasOpen
    }

    companion object {
        /** Thẻ "không mở vùng nào" (cú chạm không cần vùng); [release] không bao giờ chấp nhận thẻ này vì [acquire] bắt đầu từ 1. */
        const val NONE = 0L
    }
}
