package com.example.vnscreenreader.camera

import android.content.Context
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import android.view.WindowInsets
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.example.vnscreenreader.service.CameraSpeechBridge
import com.example.vnscreenreader.vision.SpeechClock

/** Dựng giao diện bằng View thuần (màn hình camera/cài đặt AI/nhận ảnh chia sẻ chỉ có vài điều khiển, không cần Compose hay tệp bố cục). */
internal object Ui {
    fun dp(context: Context, value: Int): Int = Math.round(value * context.resources.displayMetrics.density)

    /** Nút lớn (cao tối thiểu 56dp), chữ không viết hoa để giọng đọc không đánh vần. */
    fun button(context: Context, text: String, onClick: () -> Unit): Button = Button(context).apply {
        this.text = text
        isAllCaps = false
        textSize = 18f
        minHeight = dp(context, 56)
        setOnClickListener { onClick() }
    }

    fun text(context: Context, text: CharSequence, sizeSp: Float = 18f): TextView = TextView(context).apply {
        this.text = text
        textSize = sizeSp
        setTextColor(Color.WHITE)
    }

    /** Hàng nút chia đều chiều ngang. */
    fun row(context: Context, vararg views: View): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        val margin = dp(context, 4)
        for (v in views) {
            addView(v, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(margin, margin, margin, margin) })
        }
    }

    /** Ứng dụng nhắm Android 15+ nên nội dung bị vẽ dưới thanh trạng thái/điều hướng: đệm đúng bằng chỗ các thanh chiếm. */
    fun applyInsets(root: View) {
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsets.CONSUMED
        }
    }
}

/**
 * Chỗ nói kết quả: ưu tiên giọng đọc của CHÍNH ứng dụng này ([CameraSpeechBridge], đúng giọng và tốc độ người dùng đã chọn). Nếu không có phiên đọc
 * (người dùng đang dùng trình đọc khác) thì đặt chữ vào vùng thông báo trực tiếp ([status]) để trình đọc đó tự đọc. Chỉ gọi từ luồng chính.
 */
internal class Announcer(private val status: TextView) {
    private val clock = SpeechClock()

    fun say(text: String, interrupt: Boolean = true) {
        if (text.isBlank()) return
        val spoken = CameraSpeechBridge.speak(text, interrupt)
        // Đã có giọng của ứng dụng thì KHÔNG bật vùng trực tiếp, kẻo cùng một câu bị đọc hai lần (một lần bằng cầu nối, một lần do sự kiện thay đổi chữ).
        status.accessibilityLiveRegion = if (spoken) View.ACCESSIBILITY_LIVE_REGION_NONE else View.ACCESSIBILITY_LIVE_REGION_POLITE
        status.text = text
        if (spoken) clock.spoke(text, interrupt, SystemClock.elapsedRealtime())
    }

    /** Ước lượng giọng đọc còn đang nói (xem [SpeechClock]). */
    fun isSpeaking(): Boolean = clock.isBusy(SystemClock.elapsedRealtime())
}

/**
 * Khung bố cục báo cho màn hình biết khi người dùng đang tự duyệt (di chuyển tiêu điểm trợ năng hoặc bấm): lúc đó kết quả quét liên tục tạm im
 * để không cắt ngang lời đọc tên nút người dùng đang nghe.
 */
@Suppress("ViewConstructor") // chỉ tạo bằng mã, không bơm từ XML nên không cần hàm dựng cho trình dựng bố cục
internal class NavAwareLayout(context: Context, private val onUserActivity: () -> Unit) : LinearLayout(context) {
    override fun onRequestSendAccessibilityEvent(child: View, event: AccessibilityEvent): Boolean {
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED || event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            onUserActivity()
        }
        return super.onRequestSendAccessibilityEvent(child, event)
    }
}
