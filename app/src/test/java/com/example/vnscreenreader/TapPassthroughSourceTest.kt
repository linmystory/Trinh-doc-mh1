package com.example.vnscreenreader

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Giữ các mối nối của "cú chạm giả lập qua vùng chạm xuyên" (bản 2.31.0). Phần tính toán đã có bài kiểm thử riêng (TapPassthroughPolicyTest, TapRegionLeaseTest);
 * những chỗ dính vào AccessibilityService không chạy được bằng JVM nên quét mã nguồn (đã bỏ chú thích), cùng cách với [DirectBootSourceTest].
 *
 * Vì sao quan trọng: Samsung Keyboard không khai hành động nhấn cho phím, nên sau khi khởi động lại, cú chạm giả lập là cách DUY NHẤT để gõ mã mở khóa.
 * Bỏ vùng chạm xuyên (hoặc đổi thứ tự mở vùng rồi mới chạm) làm cú chạm quay về chỉ "rê tay tới phím" mà không gõ gì, và không bài kiểm thử nào khác báo.
 */
class TapPassthroughSourceTest {

    private fun mainDir(): File? = listOf(File("src/main"), File("app/src/main")).firstOrNull { it.isDirectory }

    /** Bỏ chú thích khối ở đầu dòng (KDoc) và chú thích cuối dòng, như [DirectBootSourceTest]. */
    private fun stripKotlinComments(text: String): String =
        text.replace(Regex("^[ \\t]*/\\*.*?\\*/", setOf(RegexOption.MULTILINE, RegexOption.DOT_MATCHES_ALL)), "")
            .replace(Regex("(?m)//.*$"), "")

    private fun source(name: String): String? {
        val root = mainDir()?.resolve("java") ?: return null
        return root.walkTopDown().firstOrNull { it.isFile && it.name == name }?.readText()?.let(::stripKotlinComments)
    }

    /** Thân hàm từ dòng khai báo [header] tới dấu đóng thụt 4 khoảng trắng đầu tiên (hết hàm cấp lớp). null nếu không thấy. */
    private fun body(code: String, header: String): String? {
        val from = code.indexOf(header)
        if (from < 0) return null
        val end = code.indexOf("\n    }\n", from)
        return if (end < 0) null else code.substring(from, end)
    }

    @Test
    fun aTapOpensTheRegionFirstAndTapsOnlyAfterTheSettleDelay() {
        val code = source("ClickResolver.kt")
        assumeTrue(code != null)
        val start = body(code!!, "private fun startTap(")
        val send = body(code, "private fun sendTap(")
        assertTrue("không thấy startTap/sendTap", start != null && send != null)
        // Mở vùng TRƯỚC, chạm SAU: chạm trước khi hệ thống áp vùng thì vẫn chỉ là rê tay tới phím.
        assertTrue(start!!.contains("openRegion(plan.region)"))
        assertTrue(start.contains("TapPassthroughPolicy.SETTLE_MS"))
        assertFalse("startTap không được chạm ngay sau khi mở vùng", start.contains("dispatchGesture"))
        assertTrue(send!!.contains("service.dispatchGesture(gesture, callback, mainHandler)"))
        // Thẻ chỉ lấy khi vùng đã mở được; cú chạm không mở được vùng vẫn chạm (như trước) chứ không bị bỏ.
        assertTrue(start.indexOf("openRegion(plan.region)") < start.indexOf("lease.acquire()"))
        assertTrue(start.contains("sendTap(plan, TapRegionLease.NONE, REGION_FAILED, startedMs)"))
        assertTrue(start.contains("sendTap(plan, TapRegionLease.NONE, REGION_SKIPPED, startedMs)"))
        // Hẹn giờ hết hạn đi cùng mỗi lần mở vùng.
        assertTrue(start.contains("TapPassthroughPolicy.HOLD_MAX_MS"))
        // Đúng API chính thức, trên màn hình chính, và chỉ có hai chỗ gọi (mở và đóng).
        assertTrue(code.contains("service.setTouchExplorationPassthroughRegion(Display.DEFAULT_DISPLAY, Region(box.left, box.top, box.right, box.bottom))"))
        assertTrue(code.contains("service.setTouchExplorationPassthroughRegion(Display.DEFAULT_DISPLAY, Region())"))
        assertEquals(2, Regex("""setTouchExplorationPassthroughRegion\(""").findAll(code).count())
    }

    @Test
    fun theTapDecidesFromTheServiceFlagAndPlansFromTheVisiblePart() {
        val code = source("ClickResolver.kt")
        assumeTrue(code != null)
        val tap = body(code!!, "fun tap(node: AccessibilityNodeInfo): TapDelivery {")
        assertTrue("không thấy ClickResolver.tap", tap != null)
        assertTrue(tap!!.contains("if (closed) return TapDelivery.FAILED"))
        assertTrue(tap.contains("TapPassthroughPolicy.plan(TapBox(bounds.left, bounds.top, bounds.right, bounds.bottom), metrics.widthPixels, metrics.heightPixels)"))
        // Cờ khám phá bằng chạm lấy từ dịch vụ thật (chế độ an toàn tắt cờ này lúc chạy), không phải hằng.
        assertTrue(tap.contains("TouchExplorationPolicy.isRequested(service.serviceInfo?.flags ?: TouchExplorationPolicy.FLAG_TOUCH_EXPLORATION)"))
        assertTrue(tap.contains("return if (exploring) TapDelivery.THROUGH else TapDelivery.PLAIN"))
        assertTrue("việc mở vùng và chạm chạy trên luồng chính", tap.contains("mainHandler.post {"))
        // Cách cũ (chạm thẳng vào giữa khung rồi coi là xong) không còn.
        assertFalse(code.contains("exactCenterX"))
        assertFalse(code.contains("tapCenter"))
    }

    @Test
    fun theRegionIsClosedByTheResultOrTheTimerButNeverByAStaleTap() {
        val code = source("ClickResolver.kt")
        assumeTrue(code != null)
        val finish = body(code!!, "private fun finishTap(")
        val expire = body(code, "private fun expireRegion(")
        val closeRegion = body(code, "private fun closeRegion(")
        val closeAll = body(code, "fun close() {")
        assertTrue("không thấy các hàm đóng vùng", finish != null && expire != null && closeRegion != null && closeAll != null)
        // Kết quả cú chạm và hẹn giờ hết hạn cùng đóng vùng qua sổ thẻ; bên tới sau nhận false nên không đóng hai lần.
        assertTrue(finish!!.contains("closeRegion(token)"))
        assertTrue(expire!!.contains("if (!closeRegion(token)) return"))
        assertTrue(closeRegion!!.contains("if (!lease.release(token)) return false"))
        assertTrue(closeRegion.contains("clearRegion(report = true)"))
        // Dịch vụ đóng: ngừng nhận việc mới, bỏ việc đang chờ, đóng vùng nếu còn mở.
        assertTrue(closeAll!!.contains("closed = true"))
        assertTrue(closeAll.indexOf("closed = true") < closeAll.indexOf("mainHandler.removeCallbacksAndMessages(null)"))
        assertTrue(closeAll.contains("if (lease.releaseAll()) clearRegion(report = false)"))
        // Mỗi cú chạm kiểm tra cờ đóng trước khi làm gì.
        assertTrue(body(code, "private fun startTap(")!!.contains("if (closed) return"))
        assertTrue(body(code, "private fun sendTap(")!!.contains("if (closed) return"))
    }

    @Test
    fun everyCallbackOnTheMainThreadIsGuardedSoItCannotKillTheService() {
        val code = source("ClickResolver.kt")
        assumeTrue(code != null)
        // Một lỗi chưa bắt trong Runnable của luồng chính giết cả tiến trình dịch vụ trợ năng: người dùng mất giọng đọc giữa lúc gõ mã.
        val posts = Regex("""mainHandler\.post(Delayed)?[({\s]""").findAll(code!!).count()
        val guardedPosts = Regex("""mainHandler\.post(Delayed)?\(?\s*\{\s*guarded\(""").findAll(code).count()
        assertTrue("số lần post: $posts", posts >= 4)
        assertEquals("mọi mainHandler.post phải bọc trong guarded", posts, guardedPosts)
        // Gọi lại của cử chỉ đi vào finishTap, hàm này tự bọc guarded.
        assertTrue(body(code, "private fun finishTap(")!!.contains("guarded(\"kết thúc cú chạm\")"))
        // guarded bắt cả lỗi nạp lớp (lúc máy mới khởi động thư viện có thể chưa nạp được) và chỉ ghi lại, không ném lại.
        val guarded = body(code, "private inline fun guarded(")
        assertTrue(guarded != null && guarded.contains("catch (e: Exception)") && guarded.contains("catch (e: LinkageError)"))
        assertFalse(guarded!!.contains("throw"))
    }

    @Test
    fun theTapLogNeverContainsPositionsBecauseTheyWouldRevealTheUnlockCode() {
        val code = source("ClickResolver.kt")
        assumeTrue(code != null)
        val lines = Regex("""Diag\.log\("TAP"\) \{[^\n]*\}""").findAll(code!!).map { it.value }.toList()
        assertEquals("hai dòng TAP: kết quả và hết hạn", 2, lines.size)
        for (line in lines) {
            assertFalse("dòng TAP không được có vị trí: $line", Regex("""plan|bounds|\bx\b|\by\b|left|top|right|bottom|region\.""").containsMatchIn(line))
        }
        // Dòng kết quả có đủ ba dữ kiện để lần sau biết ngay cú chạm có tác dụng không.
        assertTrue(lines.any { it.contains("result=") && it.contains("region=") && it.contains("textChanged=") })
    }

    @Test
    fun activationTapsThroughTheResolverAndSaysHowTheTapWasDelivered() {
        val code = source("FocusNavigator.kt")
        assumeTrue(code != null)
        val activate = body(code!!, "internal fun activate(): ActivateOutcome {")
        assertTrue("không thấy FocusNavigator.activate", activate != null)
        assertFalse(code.contains("tapCenter"))
        // Cả hai nơi chạm (ứng dụng "chạm thẳng" và chạm dự phòng) đều qua clicker.tap và chỉ coi là thất bại khi FAILED.
        assertEquals(2, Regex("""clicker\.tap\(node\)""").findAll(activate!!).count())
        assertEquals(2, Regex("""if \(delivery != TapDelivery\.FAILED\)""").findAll(activate).count())
        assertTrue(activate.contains("loggedActivation(ActivateOutcome.TAPPED, node, \"rawTap tap=\$delivery\")"))
        assertTrue(activate.contains("loggedActivation(ActivateOutcome.TAPPED, node, \"tapFallback web=\$insideWeb keyguard=\$keyguard key=\$key tap=\$delivery\")"))
        // Bộ điều hướng chuyển tiếp hai việc cho bộ giải quyết nhấn.
        assertTrue(code.contains("fun noteTextChange() = clicker.noteTextChange()"))
        assertTrue(code.contains("fun close() = clicker.close()"))
    }

    @Test
    fun theSessionFeedsTextChangesAndClosesTheRegionWhenItEnds() {
        val code = source("ReaderSession.kt")
        assumeTrue(code != null)
        assertTrue(Regex("""TYPE_VIEW_TEXT_CHANGED -> \{\s*navigator\.noteTextChange\(\)""").containsMatchIn(code!!))
        val close = body(code, "fun close() {")
        assertTrue("không thấy ReaderSession.close", close != null)
        assertTrue("đóng phiên phải đóng cả vùng chạm xuyên", close!!.contains("navigator.close()"))
    }

    @Test
    fun theServiceLogsWhyItWasUnboundWithoutEverFailing() {
        val code = source("ScreenReaderService.kt")
        assumeTrue(code != null)
        // Lần trước dịch vụ bị gỡ lúc máy còn khóa và không dậy lại 53 phút mà không biết vì sao: hai dòng này cho biết người dùng tắt hay hệ thống gỡ.
        assertTrue(code!!.contains("Diag.log(\"SERVICE\") { \"unbind \${lifecycleState()}\" }"))
        assertTrue(code.contains("Diag.log(\"SERVICE\") { \"destroy \${lifecycleState()}\" }"))
        val state = body(code, "private fun lifecycleState(): String {")
        assertTrue("không thấy lifecycleState", state != null)
        assertTrue(state!!.contains("Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)"))
        assertTrue(state.contains("AccessibilitySetting.isEnabled(list, packageName, ScreenReaderService::class.java.name)"))
        assertTrue(state.contains("unlocked=\$unlocked enabled=\$enabled"))
        // Đọc trạng thái hỏng thì ghi "unknown", không làm hỏng việc đóng phiên đọc.
        assertEquals(2, Regex("""guarded\(""").findAll(state).count())
        assertEquals(2, Regex("""\"unknown\"""").findAll(state).count())
    }
}
