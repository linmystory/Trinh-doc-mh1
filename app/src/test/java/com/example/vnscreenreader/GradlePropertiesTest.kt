package com.example.vnscreenreader

import java.io.File
import java.io.StringReader
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Chốt chặn cho `gradle.properties` sau ca CI đỏ 19/12/2026: "Plugin [id: 'org.jetbrains.kotlin.plugin.compose', version: '2.5.0'] was not found in any
 * of the following sources" ở bước Build APK, dù 2.5.0 có thật trên Gradle Plugin Portal và Maven Central.
 *
 * Vì sao hai nhóm dòng dưới đây quan trọng (đọc từ mã nguồn Gradle, `gradle/gradle` commit 0f80b52):
 *  1. `ArtifactRepositoriesPluginResolver.exists` coi plugin là "không tìm thấy" khi việc tải plugin marker có BẤT KỲ lỗi nào (mạng, hết giờ, 5xx), không
 *     chỉ 404, và thông báo không kèm nguyên nhân. `org.gradle.logging.stacktrace=all` (tài liệu Gradle: tương đương --stacktrace) in thêm chuỗi
 *     "Caused by" để lần sau thấy ngay nguyên nhân thật.
 *  2. `ErrorHandlingModuleComponentRepository` mặc định thử lại 3 lần, chờ 1000 ms gấp đôi mỗi lần (1 s + 2 s) rồi bỏ cuộc; theo chú thích của lớp đó, kho gặp
 *     lỗi nghiêm trọng còn bị vô hiệu đến hết lượt dựng.
 *     Hai thuộc tính hệ thống `org.gradle.internal.repository.max.tentatives` và `org.gradle.internal.repository.initial.backoff` nâng ngưỡng đó. Trong
 *     gradle.properties phải viết với tiền tố `systemProp.` (không có thì chỉ là thuộc tính dự án, Gradle không đọc) và KHÔNG được có chú thích cuối
 *     dòng (định dạng .properties coi `5 # ghi chú` là cả một giá trị nên không đọc được thành số).
 *
 * Test chạy với thư mục làm việc là `app/` hoặc thư mục gốc; không thấy gradle.properties thì bỏ qua (assume) thay vì báo sai. Các test "tự kiểm" chạy
 * trên dữ liệu mẫu để chắc rằng chính bộ phát hiện không im lặng khi cấu hình sai (một bộ phát hiện luôn im lặng sẽ không bắt được gì).
 */
class GradlePropertiesTest {

    private companion object {
        const val STACKTRACE = "org.gradle.logging.stacktrace"
        const val TENTATIVES = "systemProp.org.gradle.internal.repository.max.tentatives"
        const val BACKOFF = "systemProp.org.gradle.internal.repository.initial.backoff"

        /** Mặc định của Gradle khi không khai báo: 3 lần thử (chờ ban đầu 1000 ms, gấp đôi mỗi lần). */
        const val GRADLE_DEFAULT_TENTATIVES = 3

        /** Mẫu cấu hình đúng, dùng cho các test tự kiểm. */
        val GOOD = """
            org.gradle.logging.stacktrace=all
            systemProp.org.gradle.internal.repository.max.tentatives=5
            systemProp.org.gradle.internal.repository.initial.backoff=2000
        """.trimIndent()
    }

    private fun parse(text: String): Properties = Properties().apply { load(StringReader(text)) }

    /** Danh sách lỗi cấu hình; rỗng nghĩa là đạt. Đọc bằng đúng lớp [Properties] mà Gradle dùng nên giá trị được hiểu giống hệt. */
    private fun problems(text: String): List<String> {
        val p = parse(text)
        val out = mutableListOf<String>()

        if (p.getProperty(STACKTRACE)?.trim()?.lowercase() !in setOf("all", "full")) {
            out += "Thiếu `$STACKTRACE=all`: lỗi tải plugin sẽ chỉ hiện \"was not found\" mà không có dòng Caused by."
        }

        val tentatives = p.getProperty(TENTATIVES)?.trim()?.toIntOrNull()
        val backoff = p.getProperty(BACKOFF)?.trim()?.toIntOrNull()
        if (tentatives == null) {
            out += "Thiếu hoặc sai `$TENTATIVES` (phải là số nguyên, không chú thích cuối dòng)."
        } else if (tentatives <= GRADLE_DEFAULT_TENTATIVES || tentatives > 8) {
            out += "`$TENTATIVES` = $tentatives nằm ngoài khoảng 4..8 (mặc định của Gradle là $GRADLE_DEFAULT_TENTATIVES)."
        }
        if (backoff == null) {
            out += "Thiếu hoặc sai `$BACKOFF` (phải là số nguyên mili giây, không chú thích cuối dòng)."
        } else if (backoff !in 1000..5000) {
            out += "`$BACKOFF` = $backoff nằm ngoài khoảng 1000..5000 ms."
        }
        if (tentatives != null && backoff != null && tentatives in 1..30) {
            // Chờ giữa các lần thử: backoff, 2·backoff, 4·backoff… (tentatives − 1 lần chờ) = backoff · (2^(tentatives−1) − 1).
            val totalWaitMs = backoff.toLong() * ((1L shl (tentatives - 1)) - 1)
            if (totalWaitMs !in 10_000L..60_000L) {
                out += "Tổng thời gian chờ giữa các lần thử là $totalWaitMs ms, ngoài khoảng 10..60 giây (quá ngắn thì không chịu được nhiễu mạng, quá dài thì làm chậm lượt dựng)."
            }
        }

        // Thiếu tiền tố `systemProp.` thì Gradle chỉ coi là thuộc tính dự án và không bao giờ đọc nó như thuộc tính hệ thống.
        for (bare in listOf(TENTATIVES, BACKOFF).map { it.removePrefix("systemProp.") }) {
            if (p.containsKey(bare)) out += "`$bare` thiếu tiền tố `systemProp.` nên Gradle không đọc."
        }
        return out
    }

    /** Thư mục gốc dự án, hoặc bỏ qua test (assume) nếu chạy ở nơi không có gradle.properties. */
    private fun requireRoot(): File {
        val root = listOf(File("."), File("..")).firstOrNull {
            File(it, "gradle.properties").isFile && File(it, "gradle/libs.versions.toml").isFile
        }
        assumeTrue("Không thấy gradle.properties từ thư mục ${File(".").absolutePath}", root != null)
        return root!!.canonicalFile
    }

    // ---- Kiểm tra trên dự án thật ---------------------------------------------------------------------------------------------------------------

    @Test
    fun realGradleProperties_printStacktraceAndRetryRepositoriesLonger() {
        val text = File(requireRoot(), "gradle.properties").readText()
        assertEquals("gradle.properties không đạt", emptyList<String>(), problems(text))
    }

    // ---- Tự kiểm bộ phát hiện (chạy trên dữ liệu mẫu) -------------------------------------------------------------------------------------------

    @Test
    fun goodSample_hasNoProblems() {
        assertEquals(emptyList<String>(), problems(GOOD))
    }

    @Test
    fun missingStacktrace_isReported() {
        val bad = GOOD.lines().filterNot { it.startsWith(STACKTRACE) }.joinToString("\n")
        assertTrue(problems(bad).any { it.contains(STACKTRACE) })
    }

    @Test
    fun gradleDefaultTentatives_isReported() {
        val bad = GOOD.replace("max.tentatives=5", "max.tentatives=3")
        assertTrue(problems(bad).any { it.contains(TENTATIVES) })
    }

    @Test
    fun missingSystemPropPrefix_isReported() {
        val bad = GOOD.replace(TENTATIVES, TENTATIVES.removePrefix("systemProp."))
        assertTrue(problems(bad).any { it.contains("tiền tố") })
    }

    @Test
    fun trailingInlineComment_isReported() {
        // Định dạng .properties không có chú thích cuối dòng: "5 # lần" là một chuỗi, không phải số 5.
        val bad = GOOD.replace("max.tentatives=5", "max.tentatives=5 # lần")
        assertTrue(problems(bad).any { it.contains(TENTATIVES) })
    }

    @Test
    fun tooLongTotalWait_isReported() {
        val bad = GOOD.replace("max.tentatives=5", "max.tentatives=8").replace("initial.backoff=2000", "initial.backoff=5000")
        assertTrue(problems(bad).any { it.contains("Tổng thời gian chờ") })
    }

    @Test
    fun tooShortTotalWait_isReported() {
        val bad = GOOD.replace("max.tentatives=5", "max.tentatives=4").replace("initial.backoff=2000", "initial.backoff=1000")
        assertTrue(problems(bad).any { it.contains("Tổng thời gian chờ") })
    }
}
