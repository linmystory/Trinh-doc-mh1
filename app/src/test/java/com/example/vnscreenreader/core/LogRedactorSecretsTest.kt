package com.example.vnscreenreader.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Che mật khẩu, mã xác thực, khóa/token trước khi ghi nhật ký. Khóa mẫu được ghép lúc chạy để trong mã không có chuỗi giống khóa thật. */
class LogRedactorSecretsTest {
    private fun clean(text: String) = LogRedactor.redact(text, 500)

    private fun assertMasked(line: String, secret: String) {
        val out = clean(line)
        assertFalse("còn lộ \"$secret\": $out", out.contains(secret))
    }

    @Test
    fun namedSecretsAreMaskedInTheUsualForms() {
        assertMasked("password=hunter2", "hunter2")
        assertMasked("passwd: s3cr3t!", "s3cr3t")
        assertMasked("""{"password":"p4ssw0rd"}""", "p4ssw0rd")
        assertMasked("mật khẩu: abc123", "abc123")
        assertMasked("OTP=4821", "4821")
        assertMasked("mã xác nhận: 9988", "9988")
        assertMasked("api_key=zzzyyy", "zzzyyy")
        assertMasked("Authorization: Bearer abc.def-123456", "abc.def-123456")
        assertMasked("session_id=qq77", "qq77")
    }

    @Test
    fun passwordsAndCodesSpokenInASentenceAreMasked() {
        assertMasked("Mật khẩu của bạn là Xyz789", "Xyz789")
        assertMasked("your password is abcdef", "abcdef")
        assertMasked("Mã xác nhận của bạn là 4821", "4821")
        assertMasked("Your verification code is 123456", "123456")
    }

    @Test
    fun providerTokensAreRecognisedByTheirShape() {
        val samples = listOf(
            "sk-" + "Ab1".repeat(10),
            "AIza" + "x1".repeat(17),
            "gh" + "p_" + "a1".repeat(18),
            "eyJ" + "a1".repeat(6) + "." + "b2".repeat(6) + "." + "c3".repeat(6),
            "a1b2".repeat(10), // chuỗi dài trộn chữ và số
        )
        for (token in samples) assertMasked("gọi lỗi với $token rồi", token)
    }

    @Test
    fun addressesAndLongNumbersAreMasked() {
        assertMasked("GET https://example.com/a?token=1", "example.com")
        assertMasked("gửi cho nguyen.van@example.com", "nguyen.van@example.com")
        assertMasked("số 0912 345 678", "0912 345 678")
    }

    @Test
    fun ordinaryTechnicalMetadataStaysReadable() {
        for (line in listOf(
            "SWIPE_UP -> OnScreen(action=NEXT_ELEMENT)",
            "key=true pkg=com.android.systemui cls=android.widget.Button clickable=true",
            "op=translate chars=1234567 ms=123456 result=ok",
            "2026-12-23 07:00:00.005",
            "shared image 4000x3000",
            "basic authentication required",
        )) assertEquals(line, clean(line))
    }

    @Test
    fun hostileLongInputIsHandledQuickly() {
        val inputs = listOf("a", "1", "1 ", "x@", "http", "a.", "-", "otp ").map { it.repeat(20_000 / it.length) }
        val started = System.nanoTime()
        inputs.forEach { LogRedactor.redact(it, 100) }
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("che mất $ms ms", ms < 1_500)
    }
}
