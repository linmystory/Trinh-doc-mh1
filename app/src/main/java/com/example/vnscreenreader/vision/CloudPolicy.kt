package com.example.vnscreenreader.vision

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import kotlin.math.max

/** Hỏi trước mỗi lần gửi ảnh (mặc định) hay luôn cho phép. */
enum class ConsentMode(val pref: Int) {
    ASK_EACH_TIME(0), ALWAYS(1);

    companion object {
        fun fromPref(value: Int): ConsentMode = entries.firstOrNull { it.pref == value } ?: ASK_EACH_TIME
    }
}

data class CloudState(
    val enabled: Boolean,
    val hasKey: Boolean,
    val modelOk: Boolean,
    val consent: ConsentMode,
    val firstUseAcknowledged: Boolean,
)

sealed interface CloudGate {
    /** Tắt, hoặc thiếu khóa/tên mô hình: không gửi gì, báo người dùng mở cài đặt. */
    data object NotReady : CloudGate

    /** Lần đầu: đọc/hiện lời giải thích đầy đủ; bấm đồng ý thì gửi luôn lần này. */
    data object FirstUseNotice : CloudGate

    /** Hỏi xác nhận cho riêng lần gửi này. */
    data object AskThisTime : CloudGate

    data object Go : CloudGate
}

/** Chính sách gửi ảnh ra ngoài: mặc định TẮT, không gửi nếu người dùng chưa chủ động bật VÀ đồng ý. */
object CloudPolicy {
    const val MAX_EDGE_PX = 1_280
    const val JPEG_QUALITY = 80
    const val CONNECT_TIMEOUT_MS = 10_000
    const val READ_TIMEOUT_MS = 45_000
    const val MAX_RESPONSE_BYTES = 524_288

    /** Dịch chữ chờ ngắn hơn gửi ảnh: đoạn chữ nhỏ, và bản dịch đến quá muộn thì không còn ích cho người đang nghe. */
    const val TRANSLATE_CONNECT_TIMEOUT_MS = 6_000
    const val TRANSLATE_READ_TIMEOUT_MS = 20_000

    /** Trần tổng cho một lần dịch (kể cả lần thử lại bằng generateContent của Gemini). */
    const val TRANSLATE_TOTAL_TIMEOUT_MS = 30_000L

    /**
     * Dịch chữ bằng đám mây cần: bật AI đám mây, có khóa và tên mô hình, VÀ người dùng đã đồng ý RIÊNG việc dịch chữ cho nhà cung cấp hiện tại
     * ([translationAllowed]). Không dùng chế độ "hỏi mỗi lần" của ảnh: chữ được gửi liên tục khi đọc nên không thể hỏi từng lần.
     */
    fun translationReady(s: CloudState, translationAllowed: Boolean): Boolean = s.enabled && s.hasKey && s.modelOk && translationAllowed

    fun gate(s: CloudState): CloudGate = when {
        !s.enabled || !s.hasKey || !s.modelOk -> CloudGate.NotReady
        !s.firstUseAcknowledged -> CloudGate.FirstUseNotice
        s.consent == ConsentMode.ASK_EACH_TIME -> CloudGate.AskThisTime
        else -> CloudGate.Go
    }
}

object ApiKeyRules {
    const val MIN_LENGTH = 16
    const val MAX_LENGTH = 400

    /**
     * Chuẩn hóa khóa dán từ bộ nhớ tạm: cắt khoảng trắng/xuống dòng, bỏ cặp nháy bao quanh. Chỉ nhận ký tự ASCII in được, không có
     * khoảng trắng (mọi khóa API thật đều vậy; đoạn văn dán nhầm sẽ bị loại). null nếu không hợp lệ.
     */
    fun normalize(raw: String?): String? {
        var s = raw?.trim() ?: return null
        if (s.length >= 2 && s.first() == s.last() && (s.first() == '"' || s.first() == '\'' || s.first() == '`')) {
            s = s.substring(1, s.length - 1).trim()
        }
        if (s.length !in MIN_LENGTH..MAX_LENGTH) return null
        return if (s.all { it.code in 0x21..0x7E }) s else null
    }
}

object ImageScaler {
    private const val MAX_PIXELS = 100_000_000L

    /** Có nên giải mã ảnh cỡ này không (kích thước dương và không quá 100 triệu điểm ảnh: chặn ảnh bom giải nén). */
    fun decodable(width: Int, height: Int): Boolean = width > 0 && height > 0 && width.toLong() * height <= MAX_PIXELS

    /** Cỡ đích: cạnh dài nhất không quá [maxEdge], giữ tỉ lệ, KHÔNG phóng to, mỗi cạnh tối thiểu 1. */
    fun targetSize(width: Int, height: Int, maxEdge: Int): Pair<Int, Int> {
        val longest = max(width, height)
        if (longest <= maxEdge || longest <= 0) return width to height
        val scale = maxEdge.toDouble() / longest
        return max(1, Math.round(width * scale).toInt()) to max(1, Math.round(height * scale).toInt())
    }

    /** `inSampleSize` (luỹ thừa của 2) lớn nhất mà ảnh giải mã ra vẫn có cạnh dài >= [minEdge]. */
    fun sampleSize(width: Int, height: Int, minEdge: Int): Int {
        val longest = max(width, height)
        var s = 1
        while (longest / (s * 2) >= minEdge && s < 64) s *= 2
        return s
    }
}

/** Tệp ảnh tạm để chia sẻ qua FileProvider: tên cố định theo mẫu để chỉ xóa đúng tệp của mình, và hết hạn sau [MAX_AGE_MS]. */
object ShareFiles {
    const val DIR = "camera_share"
    const val MAX_AGE_MS = 60L * 60L * 1000L
    private val NAME = Regex("^IMG_\\d{8}_\\d{6}\\.jpg$")
    private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(ZoneOffset.UTC)

    fun fileName(timeMillis: Long): String = "IMG_" + STAMP.format(Instant.ofEpochMilli(timeMillis)) + ".jpg"

    fun isOurs(name: String): Boolean = NAME.matches(name)

    fun isStale(nowMs: Long, lastModifiedMs: Long, maxAgeMs: Long = MAX_AGE_MS): Boolean =
        lastModifiedMs <= 0L || nowMs - lastModifiedMs > maxAgeMs
}

/** Phong bì lưu khóa đã mã hóa: `v1:<iv>:<bản mã>` (base64). Việc mã hóa thật nằm ở `camera/KeyVault` (Android Keystore). */
object SecretEnvelope {
    private const val PREFIX = "v1:"
    private const val MAX_FIELD = 4_096

    fun encode(iv: ByteArray, cipherText: ByteArray): String {
        val b64 = Base64.getEncoder()
        return PREFIX + b64.encodeToString(iv) + ":" + b64.encodeToString(cipherText)
    }

    fun decode(blob: String?): Pair<ByteArray, ByteArray>? {
        if (blob == null || !blob.startsWith(PREFIX)) return null
        val parts = blob.substring(PREFIX.length).split(':')
        if (parts.size != 2 || parts.any { it.isEmpty() || it.length > MAX_FIELD }) return null
        return try {
            val d = Base64.getDecoder()
            d.decode(parts[0]) to d.decode(parts[1])
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}
