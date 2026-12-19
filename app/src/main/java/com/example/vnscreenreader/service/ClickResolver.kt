package com.example.vnscreenreader.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Region
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import com.example.vnscreenreader.CrashLogger
import com.example.vnscreenreader.core.ClickTargetPolicy
import com.example.vnscreenreader.core.DescendantProbe
import com.example.vnscreenreader.core.Diag
import com.example.vnscreenreader.core.TapBox
import com.example.vnscreenreader.core.TapPassthroughPolicy
import com.example.vnscreenreader.core.TapPlan
import com.example.vnscreenreader.core.TapRegionLease
import com.example.vnscreenreader.core.TouchExplorationPolicy
import com.example.vnscreenreader.node.NodeCollector

/** Kết quả của thao tác kích hoạt; [ActionDispatcher] đọc câu báo tương ứng. */
internal enum class ActivateOutcome { NOTHING_SELECTED, GONE, CLICKED, CLICKED_NEARBY, TAPPED, CANNOT_CLICK, CLICK_FAILED }

/**
 * Cách một cú chạm giả lập được phát đi ([ClickResolver.tap]); chỉ [FAILED] nghĩa là KHÔNG có cú chạm nào được phát.
 *  - [THROUGH]: khám phá bằng chạm đang bật, cú chạm đi qua một "vùng chạm xuyên" tạm thời để tới thẳng ứng dụng như chạm thật.
 *  - [PLAIN]: khám phá bằng chạm đang tắt (chế độ an toàn) nên cú chạm giả lập vốn đã là chạm thật.
 *  - [FAILED]: khung phần tử rỗng/ngoài màn hình, hoặc dịch vụ đã đóng.
 */
internal enum class TapDelivery { THROUGH, PLAIN, FAILED }

/**
 * Chọn và thực hiện thao tác nhấn cho một phần tử, kể cả liên kết/vùng tương tác trong WebView.
 * Quy tắc chọn nằm ở [ClickTargetPolicy] (thuần hàm, có test); lớp này chỉ gắn với AccessibilityNodeInfo.
 * [candidates], [isInsideWeb], [isWebRoot], [isKeyguardShowing] và [tap] chỉ gọi từ luồng nền của phiên đọc; [close] gọi từ luồng chính.
 */
internal class ClickResolver(private val service: AccessibilityService) {

    // ---- Trạng thái của cú chạm giả lập. Mọi việc mở/đóng vùng và hẹn giờ chạy trên luồng chính, nên `lease` không cần khóa. ----

    private val mainHandler = Handler(Looper.getMainLooper())
    private val lease = TapRegionLease()
    @Volatile private var closed = false

    /** Lần cuối có sự kiện đổi chữ (uptimeMillis); để nhật ký cú chạm nói được cú chạm có gõ ra ký tự không. */
    @Volatile private var lastTextChangeMs = 0L

    /** Ghi mốc vừa có sự kiện đổi chữ của ô nhập. Gọi từ luồng xử lý sự kiện. */
    fun noteTextChange() {
        lastTextChangeMs = SystemClock.uptimeMillis()
    }

    /**
     * Dịch vụ đóng: bỏ mọi việc đang chờ của cú chạm dở dang và đóng vùng chạm xuyên nếu còn mở (không để một vùng nhỏ trên màn hình
     * mất khám phá bằng chạm mãi mãi). Chạy trên luồng chính. Idempotent; không ném lỗi.
     */
    fun close() {
        closed = true
        mainHandler.removeCallbacksAndMessages(null)
        if (lease.releaseAll()) clearRegion(report = false)
    }

    /**
     * Các nút nên nhận ACTION_CLICK, theo thứ tự thử: tổ tiên/chính nó bấm được gần nhất (không leo qua vùng cuộn hay
     * gốc WebView), rồi phần tử con bấm được tốt nhất (thẻ `<a>` nằm TRONG khối tiêu đề). Rỗng = không có gì để nhấn.
     */
    fun candidates(node: AccessibilityNodeInfo, includeDescendants: Boolean = true): List<AccessibilityNodeInfo> {
        val result = ArrayList<AccessibilityNodeInfo>(2)
        val chain = chainOf(node)
        ClickTargetPolicy.ancestorToClick(chain.map { NodeCollector.probe(it) })?.let { result += chain[it] }
        // Tìm con tốn tới ~60 lần gọi hệ thống: chỉ dùng khi thật sự nhấn, không dùng khi chỉ cần biết "có bấm được không".
        if (result.isEmpty() && includeDescendants) bestDescendant(node)?.let { result += it }
        return result
    }

    /** Phần tử nằm trong nội dung web (có tổ tiên là WebView/GeckoView)? */
    fun isInsideWeb(node: AccessibilityNodeInfo): Boolean =
        chainOf(node).any { NodeCollector.isWebRoot(it) || NodeCollector.hasHtmlNavigation(it) }

    fun isWebRoot(node: AccessibilityNodeInfo): Boolean = NodeCollector.isWebRoot(node)

    /** Màn hình khóa đang hiện (kể cả màn hình nhập mã lúc máy vừa khởi động)? Hệ thống không trả lời được thì coi như không. */
    fun isKeyguardShowing(): Boolean = try {
        service.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
    } catch (e: RuntimeException) {
        false
    }

    /**
     * Giả lập một cú chạm THẬT vào giữa phần tử khi ACTION_CLICK không có tác dụng: nút web tự vẽ, phím bàn phím không khai hành động nhấn
     * (Samsung Keyboard), và ứng dụng người dùng đã chọn "chạm thẳng" ([ClickTargetPolicy.shouldTapFallback]). Cần canPerformGestures.
     *
     * Khi khám phá bằng chạm đang bật, một cú chạm đơn do `dispatchGesture` phát bị bộ khám phá của hệ thống biến thành "rê tay tới phím" chứ không phải
     * nhấn, nên phím không gõ ra ký tự (xem [TapPassthroughPolicy]). Vì vậy: mở một vùng chạm xuyên nhỏ đúng quanh điểm chạm
     * (`setTouchExplorationPassthroughRegion`), chờ hệ thống áp vùng, chạm, rồi đóng vùng khi cú chạm xong (có hẹn giờ hết hạn). Mỗi cú chạm ghi một dòng
     * nhật ký "TAP" (vùng mở được không, kết quả, có sự kiện đổi chữ sau đó không); không ghi toạ độ vì chạm lên bàn phím mã khóa sẽ để lộ mã.
     *
     * Trả về ngay: việc mở vùng, chạm và đóng vùng chạy trên luồng chính. [TapDelivery.FAILED] chỉ khi không có gì để chạm.
     */
    fun tap(node: AccessibilityNodeInfo): TapDelivery {
        if (closed) return TapDelivery.FAILED
        val bounds = Rect().also { node.getBoundsInScreen(it) }
        val metrics = service.resources.displayMetrics
        val plan = TapPassthroughPolicy.plan(TapBox(bounds.left, bounds.top, bounds.right, bounds.bottom), metrics.widthPixels, metrics.heightPixels)
            ?: return TapDelivery.FAILED
        // Không có thông tin dịch vụ (đã ngắt kết nối) thì coi như khám phá bằng chạm đang bật: mở vùng không hại gì.
        val exploring = TouchExplorationPolicy.isRequested(service.serviceInfo?.flags ?: TouchExplorationPolicy.FLAG_TOUCH_EXPLORATION)
        val startedMs = SystemClock.uptimeMillis()
        if (!mainHandler.post { guarded("chạm vào giữa phần tử") { startTap(plan, exploring, startedMs) } }) return TapDelivery.FAILED
        return if (exploring) TapDelivery.THROUGH else TapDelivery.PLAIN
    }

    /** Luồng chính. Mở vùng (nếu cần) rồi hẹn chạm sau [TapPassthroughPolicy.SETTLE_MS]; không mở được vùng thì vẫn chạm ngay như trước. */
    private fun startTap(plan: TapPlan, exploring: Boolean, startedMs: Long) {
        if (closed) return
        if (!exploring) {
            sendTap(plan, TapRegionLease.NONE, REGION_SKIPPED, startedMs)
            return
        }
        if (!openRegion(plan.region)) {
            sendTap(plan, TapRegionLease.NONE, REGION_FAILED, startedMs)
            return
        }
        val token = lease.acquire()
        // Hẹn giờ hết hạn: dù không nhận được kết quả của cú chạm, vùng vẫn được đóng (mở quá lâu là mất khám phá bằng chạm ở chỗ đó).
        mainHandler.postDelayed({ guarded("hết hạn vùng chạm xuyên") { expireRegion(token, startedMs) } }, TapPassthroughPolicy.HOLD_MAX_MS)
        mainHandler.postDelayed(
            { guarded("chạm vào giữa phần tử") { sendTap(plan, token, REGION_OPENED, startedMs) } },
            TapPassthroughPolicy.SETTLE_MS,
        )
    }

    /** Luồng chính. Phát cú chạm; kết quả (hoặc bị từ chối) đi tới [finishTap]. */
    private fun sendTap(plan: TapPlan, token: Long, region: String, startedMs: Long) {
        if (closed) return
        val path = Path().apply { moveTo(plan.x, plan.y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, TapPassthroughPolicy.TAP_DURATION_MS))
            .build()
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) = finishTap(token, region, RESULT_COMPLETED, startedMs)
            override fun onCancelled(gestureDescription: GestureDescription?) = finishTap(token, region, RESULT_CANCELLED, startedMs)
        }
        if (!service.dispatchGesture(gesture, callback, mainHandler)) finishTap(token, region, RESULT_REJECTED, startedMs)
    }

    /**
     * Luồng chính (gọi lại từ callback của cử chỉ). Đóng vùng rồi, sau [TapPassthroughPolicy.PROBE_DELAY_MS], ghi MỘT dòng "TAP": sự kiện đổi chữ của ứng dụng
     * tới sau cú chạm vài chục mili giây nên phải chờ mới biết cú chạm có gõ ra ký tự không (phím chức năng như Shift, Enter thì đương nhiên không).
     */
    private fun finishTap(token: Long, region: String, result: String, startedMs: Long) {
        guarded("kết thúc cú chạm") {
            closeRegion(token)
            val elapsedMs = SystemClock.uptimeMillis() - startedMs
            mainHandler.postDelayed(
                {
                    guarded("ghi nhật ký cú chạm") {
                        val textChanged = lastTextChangeMs >= startedMs
                        Diag.log("TAP") { "region=$region result=$result ms=$elapsedMs textChanged=$textChanged" }
                    }
                },
                TapPassthroughPolicy.PROBE_DELAY_MS,
            )
        }
    }

    /** Luồng chính. Hết hạn mà chưa có kết quả cú chạm: đóng vùng (nếu còn của chính cú chạm này) và ghi nhật ký. */
    private fun expireRegion(token: Long, startedMs: Long) {
        if (!closeRegion(token)) return
        val elapsedMs = SystemClock.uptimeMillis() - startedMs
        Diag.log("TAP") { "region=$REGION_OPENED result=$RESULT_TIMEOUT ms=$elapsedMs" }
    }

    /** Mở vùng chạm xuyên quanh [box] trên màn hình chính. false nếu hệ thống từ chối (nhật ký lỗi có dòng ERROR). */
    private fun openRegion(box: TapBox): Boolean = try {
        service.setTouchExplorationPassthroughRegion(Display.DEFAULT_DISPLAY, Region(box.left, box.top, box.right, box.bottom))
        true
    } catch (e: RuntimeException) {
        report("mở vùng chạm xuyên", e)
        false
    }

    /** Đóng vùng của [token] nếu đó vẫn là lần mở mới nhất ([TapRegionLease]). true = đã đóng. */
    private fun closeRegion(token: Long): Boolean {
        if (!lease.release(token)) return false
        clearRegion(report = true)
        return true
    }

    /** Đặt vùng rỗng = tắt chạm xuyên. [report] = false khi dịch vụ đang đóng (kết nối có thể đã mất, lỗi lúc đó là bình thường). */
    private fun clearRegion(report: Boolean) {
        try {
            service.setTouchExplorationPassthroughRegion(Display.DEFAULT_DISPLAY, Region())
        } catch (e: RuntimeException) {
            if (report) report("đóng vùng chạm xuyên", e)
        }
    }

    /**
     * Chạy [block] trên luồng chính; ngoại lệ hoặc lỗi nạp lớp được ghi lại thay vì làm sập tiến trình (một lỗi chưa bắt trong Runnable của luồng chính
     * giết cả dịch vụ trợ năng, người dùng mất giọng đọc giữa chừng).
     */
    private inline fun guarded(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            report(what, e)
        } catch (e: LinkageError) {
            report(what, e)
        }
    }

    private fun report(what: String, e: Throwable) {
        Log.w(TAG, "Lỗi khi $what", e)
        CrashLogger.recordNonFatal(what, e)
    }

    private fun chainOf(node: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < NodeCollector.MAX_ANCESTOR_DEPTH) {
            out += current
            current = current.parent
            depth++
        }
        return out
    }

    /** Duyệt rộng các con (tối đa [MAX_DESCENDANTS] nút, sâu [MAX_DESCENDANT_DEPTH]); không đi vào vùng cuộn. */
    private fun bestDescendant(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val nodes = ArrayList<AccessibilityNodeInfo>()
        val probes = ArrayList<DescendantProbe>()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.addLast(node to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_DESCENDANTS) {
            val (current, depth) = queue.removeFirst()
            visited++
            if (depth > 0) {
                if (!current.isVisibleToUser) continue
                val probe = NodeCollector.probe(current)
                if (probe.scrollable) continue
                if (probe.canClick) {
                    nodes += current
                    probes += DescendantProbe(probe, depth)
                    continue // đã tìm thấy mục tiêu: không cần đi sâu hơn
                }
            }
            if (depth < MAX_DESCENDANT_DEPTH) {
                for (i in 0 until current.childCount) current.getChild(i)?.let { queue.addLast(it to depth + 1) }
            }
        }
        return ClickTargetPolicy.descendantToClick(probes)?.let { nodes[it] }
    }

    private companion object {
        const val TAG = "ClickResolver"
        const val MAX_DESCENDANTS = 60
        const val MAX_DESCENDANT_DEPTH = 3

        // Giá trị ghi vào dòng nhật ký "TAP".
        const val REGION_OPENED = "opened"
        const val REGION_FAILED = "failed"
        const val REGION_SKIPPED = "skipped"
        const val RESULT_COMPLETED = "completed"
        const val RESULT_CANCELLED = "cancelled"
        const val RESULT_REJECTED = "rejected"
        const val RESULT_TIMEOUT = "timeout"
    }
}
