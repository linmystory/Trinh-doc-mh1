package com.example.vnscreenreader

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Chốt chặn cấu hình build. Các lỗi dưới đây chỉ lộ ra khi Gradle biên dịch file *.gradle.kts trên CI — rất muộn, và làm hỏng cả bản dựng trước khi
 * có bất kỳ dòng mã ứng dụng nào được biên dịch:
 *  1. Alias trong gradle/libs.versions.toml có phân đoạn trùng từ khóa cứng của Kotlin. "mlkit-object-detection" sinh ra `libs.mlkit.object.detection`,
 *     mà `object` đứng sau dấu chấm là lỗi cú pháp ("The expression cannot be a selector") — nguyên nhân CI đỏ ở các bản v70–v72.
 *  2. Tham chiếu `libs.xxx` trong *.gradle.kts trỏ tới alias không tồn tại (đổi tên alias mà quên sửa chỗ dùng).
 *  3. `version.ref` trỏ tới khóa không có trong [versions]; mục thư viện/plugin thiếu tọa độ.
 *  4. Thư viện không khai báo phiên bản nhưng không thuộc phạm vi của BOM nào, hoặc BOM không được áp bằng `platform(...)`.
 *  5. gradle-wrapper.properties không ghim bản phân phối -bin chính thức kèm sha256 đúng dạng.
 *
 * Test chạy với thư mục làm việc là `app/` (Gradle và verify.sh đều vậy) hoặc thư mục gốc; không thấy catalog thì bỏ qua (assume) thay vì báo sai.
 * Các test "tự kiểm" ở cuối chạy trên dữ liệu mẫu để chắc rằng chính bộ phát hiện không bị hỏng (một bộ phát hiện luôn im lặng sẽ không bắt được gì).
 */
class VersionCatalogTest {

    /** Một dòng `alias = giá_trị` của catalog; [alias] giữ nguyên ký tự gốc (- _ .), [value] đã bỏ chú thích cuối dòng. */
    private data class Entry(val alias: String, val value: String)

    private class Catalog(private val sections: Map<String, List<Entry>>, val assignmentLines: Int) {
        fun entries(section: String): List<Entry> = sections[section].orEmpty()
        val parsedCount: Int get() = sections.values.sumOf { it.size }
    }

    // ---- Công cụ đọc catalog / script -----------------------------------------------------------------------------------------------------------

    /** Từ khóa cứng của Kotlin (mục Keywords and operators trong tài liệu Kotlin): không thể đứng sau dấu chấm trong `libs.xxx.yyy`. */
    private val kotlinHardKeywords = setOf(
        "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if", "in", "interface", "is", "null",
        "object", "package", "return", "super", "this", "throw", "true", "try", "typealias", "typeof", "val", "var", "when", "while",
    )

    private val sectionHeader = Regex("""^\[([A-Za-z0-9_.-]+)\]$""")
    private val assignment = Regex("""^([A-Za-z0-9_.-]+)\s*=\s*(.+)$""")

    /** Gradle tách alias bởi `-`, `_`, `.` rồi nối lại bằng dấu chấm thành đường dẫn truy cập (accessor) trong `libs`. */
    private fun accessor(alias: String): String = alias.split('-', '_', '.').joinToString(".")

    /** Các phân đoạn của alias trùng từ khóa cứng Kotlin (rỗng = an toàn). So sánh đúng chữ hoa/thường: Kotlin chỉ có từ khóa viết thường. */
    private fun keywordSegments(alias: String): List<String> = alias.split('-', '_', '.').filter { it in kotlinHardKeywords }

    /** Cắt chú thích `#` cuối dòng, bỏ qua dấu `#` nằm trong chuỗi có nháy kép. */
    private fun stripComment(text: String): String {
        var inQuote = false
        var escaped = false
        for ((i, c) in text.withIndex()) {
            when {
                escaped -> escaped = false
                c == '\\' && inQuote -> escaped = true
                c == '"' -> inQuote = !inQuote
                c == '#' && !inQuote -> return text.substring(0, i).trimEnd()
            }
        }
        return text.trimEnd()
    }

    /** Bộ đọc TOML tối giản đủ cho catalog của Gradle: `[mục]` và `khóa = giá_trị` trên một dòng. Cú pháp lạ sẽ bị [parserSeesEveryAssignmentLine] bắt. */
    private fun parseCatalog(toml: String): Catalog {
        val sections = linkedMapOf<String, MutableList<Entry>>()
        var current: MutableList<Entry>? = null
        var assignmentLines = 0
        for (raw in toml.lines()) {
            val line = stripComment(raw.trim())
            if (line.isEmpty()) continue // dòng trống hoặc cả dòng là chú thích
            val header = sectionHeader.matchEntire(line)
            if (header != null) {
                current = sections.getOrPut(header.groupValues[1]) { mutableListOf() }
                continue
            }
            if (line.contains('=')) assignmentLines++
            val kv = assignment.matchEntire(line) ?: continue
            current?.add(Entry(kv.groupValues[1], kv.groupValues[2]))
        }
        return Catalog(sections, assignmentLines)
    }

    /** Mọi đường dẫn `libs.<...>` hợp lệ: thư viện, plugins.*, versions.*, bundles.*. */
    private fun accessors(c: Catalog): Set<String> =
        c.entries("libraries").map { accessor(it.alias) }.toSet() +
            c.entries("plugins").map { "plugins." + accessor(it.alias) } +
            c.entries("versions").map { "versions." + accessor(it.alias) } +
            c.entries("bundles").map { "bundles." + accessor(it.alias) }

    /** Đọc script Gradle và bỏ chú thích (khối /* */ chỉ khi mở ở đầu dòng; `//` không tính khi nằm sau `:` để giữ nguyên địa chỉ URL). */
    private fun scriptWithoutComments(file: File): String =
        file.readText()
            .replace(Regex("""(?m)^\s*/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ")
            .lines().joinToString("\n") { it.replace(Regex("""(?<!:)//.*$"""), "") }

    /** Giá trị sau khi thay mọi chuỗi trong nháy bằng `""`, để dò khóa (`version`, `module`...) mà không dính chữ nằm trong chuỗi. */
    private fun withoutStrings(value: String): String = value.replace(Regex(""""[^"]*""""), "\"\"")

    private fun hasVersion(e: Entry): Boolean = Regex("""\bversion\b""").containsMatchIn(withoutStrings(e.value))

    private fun groupOf(e: Entry): String? =
        Regex("""\bmodule\s*=\s*"([^":]+):[^"]*"""").find(e.value)?.groupValues?.get(1)
            ?: Regex("""\bgroup\s*=\s*"([^"]+)"""").find(e.value)?.groupValues?.get(1)

    private fun artifactOf(e: Entry): String? =
        Regex("""\bmodule\s*=\s*"[^":]+:([^"]*)"""").find(e.value)?.groupValues?.get(1)
            ?: Regex("""\bname\s*=\s*"([^"]+)"""").find(e.value)?.groupValues?.get(1)

    /** Thư mục gốc dự án, hoặc bỏ qua test (assume) nếu chạy ở nơi không có catalog. */
    private fun requireRoot(): File {
        val root = listOf(File("."), File("..")).firstOrNull { File(it, "gradle/libs.versions.toml").isFile }
        assumeTrue("Không thấy gradle/libs.versions.toml từ thư mục ${File(".").absolutePath}", root != null)
        return root!!.canonicalFile
    }

    private fun realCatalog(root: File): Catalog = parseCatalog(File(root, "gradle/libs.versions.toml").readText())

    // ---- Kiểm tra trên dự án thật ---------------------------------------------------------------------------------------------------------------

    @Test
    fun noCatalogAliasSegmentIsAKotlinHardKeyword() {
        val catalog = realCatalog(requireRoot())
        assertTrue("Catalog rỗng — bộ đọc có thể đã hỏng", catalog.parsedCount > 0)
        val offenders = listOf("versions", "libraries", "bundles", "plugins").flatMap { section ->
            catalog.entries(section).filter { keywordSegments(it.alias).isNotEmpty() }
                .map { "[$section] ${it.alias} (từ khóa: ${keywordSegments(it.alias)})" }
        }
        assertTrue(
            "Alias có phân đoạn trùng từ khóa cứng của Kotlin — libs.xxx.<từ khóa> không biên dịch được trong *.gradle.kts " +
                "(\"The expression cannot be a selector\"). Hãy đổi tên alias, ví dụ gộp lại thành một từ: $offenders",
            offenders.isEmpty(),
        )
    }

    @Test
    fun parserSeesEveryAssignmentLine() {
        // Mọi dòng có dấu '=' (ngoài chú thích) phải đọc được thành một mục; nếu không, có cú pháp lạ (khóa trong nháy, bảng lồng...) mà các test
        // khác sẽ lặng lẽ bỏ qua.
        val catalog = realCatalog(requireRoot())
        assertEquals("Có dòng gán giá trị mà bộ đọc không hiểu", catalog.assignmentLines, catalog.parsedCount)
    }

    @Test
    fun everyLibsReferenceInTheBuildScriptsResolvesToACatalogAlias() {
        val root = requireRoot()
        val valid = accessors(realCatalog(root))
        val scripts = listOf("build.gradle.kts", "settings.gradle.kts", "app/build.gradle.kts").map { File(root, it) }.filter { it.isFile }
        assertTrue("Không tìm thấy file *.gradle.kts nào để kiểm tra", scripts.isNotEmpty())
        val reference = Regex("""\blibs\.([A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)*)""")
        val found = scripts.flatMap { file ->
            reference.findAll(scriptWithoutComments(file)).map { file.name to it.groupValues[1] }.toList()
        }
        assertTrue("Không tìm thấy tham chiếu libs.* nào — biểu thức tìm có thể đã hỏng", found.isNotEmpty())
        // `libs.findLibrary(...)`, `libs.findVersion(...)`... là API tra cứu của Gradle, không phải alias.
        val broken = found.filterNot { (_, ref) -> ref.startsWith("find") || valid.any { ref == it || ref.startsWith("$it.") } }
            .map { (file, ref) -> "$file: libs.$ref" }
        assertTrue("Tham chiếu không có alias tương ứng trong libs.versions.toml: $broken", broken.isEmpty())
    }

    @Test
    fun everyVersionRefPointsToAnExistingVersionKeyAndEveryEntryDeclaresItsCoordinates() {
        val catalog = realCatalog(requireRoot())
        val versionKeys = catalog.entries("versions").map { it.alias }.toSet()
        assertTrue("[versions] rỗng", versionKeys.isNotEmpty())
        val ref = Regex("""\bref\s*=\s*"([^"]+)"""")
        val dangling = (catalog.entries("libraries") + catalog.entries("plugins")).mapNotNull { e ->
            ref.find(e.value)?.groupValues?.get(1)?.takeIf { it !in versionKeys }?.let { "${e.alias} → $it" }
        }
        assertTrue("version.ref trỏ tới khóa không có trong [versions]: $dangling", dangling.isEmpty())

        val noCoordinates = catalog.entries("libraries").filter { e ->
            val plain = withoutStrings(e.value)
            !(Regex("""\bmodule\s*=""").containsMatchIn(plain) || (Regex("""\bgroup\s*=""").containsMatchIn(plain) && Regex("""\bname\s*=""").containsMatchIn(plain)))
        }.map { it.alias } + catalog.entries("plugins").filter { !Regex("""\bid\s*=""").containsMatchIn(withoutStrings(it.value)) }.map { it.alias }
        assertTrue("Mục thiếu tọa độ (module hoặc group+name với thư viện, id với plugin): $noCoordinates", noCoordinates.isEmpty())
    }

    @Test
    fun onlyLibrariesCoveredByAnAppliedBomMayOmitTheirVersion() {
        val root = requireRoot()
        val libraries = realCatalog(root).entries("libraries")
        val boms = libraries.filter { artifactOf(it)?.endsWith("-bom") == true }
        assertTrue("Không thấy BOM nào trong catalog (thư viện Compose không khai báo phiên bản nên cần BOM)", boms.isNotEmpty())
        boms.forEach { assertTrue("BOM ${it.alias} phải có phiên bản", hasVersion(it)) }

        val bomGroups = boms.mapNotNull { groupOf(it) }
        val orphans = libraries.filter { it !in boms && !hasVersion(it) }.filter { lib ->
            val group = groupOf(lib)
            group == null || bomGroups.none { group == it || group.startsWith("$it.") }
        }.map { it.alias }
        assertTrue("Thư viện không có phiên bản và không thuộc BOM nào (sẽ không phân giải được): $orphans", orphans.isEmpty())

        // Có BOM mà không áp bằng platform(...) thì các thư viện không phiên bản ở trên vẫn không phân giải được.
        val app = scriptWithoutComments(File(root, "app/build.gradle.kts"))
        boms.forEach { bom ->
            val applied = Regex("""\bplatform\(\s*libs\.${Regex.escape(accessor(bom.alias))}\s*\)""").containsMatchIn(app)
            assertTrue("app/build.gradle.kts phải áp BOM ${bom.alias} bằng platform(libs.${accessor(bom.alias)})", applied)
        }
    }

    @Test
    fun gradleWrapperPinsAnOfficialBinaryDistributionWithAChecksum() {
        val props = File(requireRoot(), "gradle/wrapper/gradle-wrapper.properties")
        assertTrue("Thiếu gradle-wrapper.properties", props.isFile)
        val map = props.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
            .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
        // Trong file .properties dấu ':' được viết thành "\:".
        val url = map["distributionUrl"].orEmpty().replace("\\:", ":")
        assertTrue(
            "distributionUrl phải là bản -bin chính thức trên services.gradle.org: $url",
            Regex("""https://services\.gradle\.org/distributions/gradle-\d+\.\d+(\.\d+)?-bin\.zip""").matches(url),
        )
        assertTrue(
            "distributionSha256Sum phải đúng 64 ký tự hex thường (chống tải về bản bị thay đổi)",
            Regex("[0-9a-f]{64}").matches(map["distributionSha256Sum"].orEmpty()),
        )
        assertEquals("true", map["validateDistributionUrl"])
    }

    // ---- Tự kiểm bộ phát hiện (dữ liệu mẫu, không đụng tới file thật) --------------------------------------------------------------------------

    @Test
    fun selfCheck_keywordDetectorFlagsTheAliasThatBrokeCi() {
        assertEquals(listOf("object"), keywordSegments("mlkit-object-detection"))
        assertEquals(listOf("object"), keywordSegments("mlkit.object_detection"))
        assertEquals(listOf("in", "class"), keywordSegments("in-class"))
        // Đã sửa bằng cách viết liền thành một từ; từ khóa mềm (value, data, get...) và dạng camelCase không bị chặn.
        assertTrue(keywordSegments("mlkit-objectdetection").isEmpty())
        assertTrue(keywordSegments("mlkitObjectDetection").isEmpty())
        assertTrue(keywordSegments("kotlinx-coroutines-android").isEmpty())
        assertTrue(keywordSegments("org-json").isEmpty())
        assertTrue(keywordSegments("some-value-data-get").isEmpty())
    }

    @Test
    fun selfCheck_accessorMatchesGradleNormalization() {
        assertEquals("mlkit.object.detection", accessor("mlkit-object-detection"))
        assertEquals("a.b.c.d", accessor("a-b_c.d"))
        assertEquals("mlkitObjectDetection", accessor("mlkitObjectDetection"))
    }

    @Test
    fun selfCheck_parserHandlesCommentsQuotedHashAndSections() {
        val sample = """
            # chú thích đầu file
            [versions]
            agp = "9.5.3"   # chú thích cuối dòng với "dấu nháy" và khóa giả ref = "nope"
            kotlin = "2.4.21"

            [libraries]
            # cả dòng chú thích: bad-alias = { module = "x:y" }
            a-b = { module = "g:a#b", version.ref = "agp" } # còn chú thích nữa
            lib-no-version = { group = "androidx.compose.ui", name = "ui" }

            [plugins]
            p = { id = "x.y", version.ref = "kotlin" }
        """.trimIndent()
        val c = parseCatalog(sample)
        assertEquals(listOf("agp", "kotlin"), c.entries("versions").map { it.alias })
        assertEquals("\"9.5.3\"", c.entries("versions").first().value)
        assertEquals(listOf("a-b", "lib-no-version"), c.entries("libraries").map { it.alias })
        // Dấu '#' nằm trong chuỗi có nháy phải được giữ nguyên.
        assertEquals("""{ module = "g:a#b", version.ref = "agp" }""", c.entries("libraries").first().value)
        assertEquals(listOf("p"), c.entries("plugins").map { it.alias })
        assertEquals(5, c.parsedCount)
        assertEquals(c.parsedCount, c.assignmentLines)
        // Cú pháp khóa trong nháy không đọc được → số dòng gán lớn hơn số mục đọc được, và test parserSeesEveryAssignmentLine sẽ báo đỏ.
        val odd = parseCatalog("[libraries]\n\"quoted.key\" = { module = \"g:a\" }\n")
        assertTrue(odd.assignmentLines > odd.parsedCount)
    }

    @Test
    fun selfCheck_versionAndCoordinateHelpersIgnoreTextInsideStrings() {
        val managed = Entry("androidx-compose-ui", """{ module = "androidx.compose.ui:ui" }""")
        val pinned = Entry("x", """{ module = "g:version-catalog-tool", version.ref = "v" }""")
        val trap = Entry("y", """{ module = "g:version-catalog-tool" }""") // chữ "version" chỉ nằm trong chuỗi → vẫn là KHÔNG có phiên bản
        assertFalse(hasVersion(managed))
        assertTrue(hasVersion(pinned))
        assertFalse(hasVersion(trap))
        assertEquals("androidx.compose.ui", groupOf(managed))
        assertEquals("ui", artifactOf(managed))
        assertEquals("g", groupOf(Entry("z", """{ group = "g", name = "n" }""")))
        assertEquals("n", artifactOf(Entry("z", """{ group = "g", name = "n" }""")))
    }

    @Test
    fun selfCheck_commentStrippingKeepsUrlsAndRemovesCommentedReferences() {
        val dir = createTempDirectory()
        try {
            val file = File(dir, "x.gradle.kts")
            file.writeText(
                "/* khối\n   libs.in.block.comment */\n" +
                    "// libs.in.line.comment\n" +
                    "url = \"https://example.org/x\"; implementation(libs.real.one) // libs.trailing.comment\n",
            )
            val text = scriptWithoutComments(file)
            assertTrue(text.contains("libs.real.one"))
            assertTrue(text.contains("https://example.org/x"))
            assertFalse(text.contains("libs.in.block.comment"))
            assertFalse(text.contains("libs.in.line.comment"))
            assertFalse(text.contains("libs.trailing.comment"))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun createTempDirectory(): File = java.nio.file.Files.createTempDirectory("vncatalog").toFile()
}
