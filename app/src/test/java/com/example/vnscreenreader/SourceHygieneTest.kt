package com.example.vnscreenreader

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Chặn lỗi lint `ByteOrderMark` (mức error, làm đỏ bước lint của CI): ký tự U+FEFF nằm NGUYÊN VĂN trong tệp nguồn.
 *
 * Ký tự vô hình phải viết bằng dạng thoát Unicode trong chuỗi hoặc ký tự để người đọc và công cụ nhìn thấy được. Chỉ quét
 * `src/main` (đúng phạm vi lint kiểm tra theo mặc định); tệp kiểm thử được phép chứa ký tự nguyên văn làm dữ liệu thử.
 */
class SourceHygieneTest {

    /** Dấu thứ tự byte. Viết bằng dạng thoát để chính tệp này không chứa ký tự ẩn nguyên văn. */
    private val bom = '﻿'

    private fun isText(file: File) = file.isFile && file.extension.lowercase() in TEXT_EXTENSIONS

    /** Trả về danh sách "đường/dẫn:dòng" của mọi U+FEFF nguyên văn trong các tệp văn bản dưới [root], theo thứ tự đường dẫn. */
    private fun findRawBoms(root: File): List<String> {
        val found = mutableListOf<String>()
        root.walkTopDown()
            .filter { isText(it) }
            .sortedBy { it.path }
            .forEach { file ->
                val text = file.readText(Charsets.UTF_8)
                var from = text.indexOf(bom)
                while (from >= 0) {
                    val line = 1 + text.substring(0, from).count { it == '\n' }
                    found += "${file.relativeTo(root).path.replace(File.separatorChar, '/')}:$line"
                    from = text.indexOf(bom, from + 1)
                }
            }
        return found
    }

    @Test
    fun mainSources_haveNoRawByteOrderMark() {
        val main = listOf(File("src/main"), File("app/src/main")).firstOrNull { it.isDirectory }
        assumeTrue("Không thấy src/main từ thư mục ${File(".").absolutePath}", main != null)
        requireNotNull(main)
        val scanned = main.walkTopDown().count { isText(it) }
        // Chống "đạt giả": nếu đường dẫn sai và chỉ quét được rất ít tệp thì bài phải đỏ chứ không im lặng.
        assertTrue("Chỉ quét được $scanned tệp trong ${main.path}", scanned >= 100)
        val raw = findRawBoms(main)
        assertTrue("U+FEFF nguyên văn (lint ByteOrderMark báo lỗi) tại: $raw. Hãy viết bằng dạng thoát Unicode.", raw.isEmpty())
    }

    @Test
    fun theScanner_flagsEveryBom_withItsLineNumber_andIgnoresCleanAndNonTextFiles() {
        val dir = Files.createTempDirectory("hygiene").toFile()
        try {
            File(dir, "Sach.kt").writeText("val a = 1\nval b = 2\n", Charsets.UTF_8)
            File(dir, "Dau.kt").writeText(bom + "val x = 1\n", Charsets.UTF_8)
            File(dir, "Hong.kt").writeText("val a = 1\nval b = '" + bom + "'\n", Charsets.UTF_8)
            // Tệp nhị phân (đuôi không thuộc danh sách văn bản) bị bỏ qua dù có chứa byte của BOM.
            File(dir, "anh.bin").writeBytes(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
            File(dir, "sub").mkdir()
            File(dir, "sub/Hong2.xml").writeText("<a>\n\n" + bom + "</a>", Charsets.UTF_8)
            assertEquals(listOf("Dau.kt:1", "Hong.kt:2", "sub/Hong2.xml:3"), findRawBoms(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    private companion object {
        val TEXT_EXTENSIONS = setOf("kt", "kts", "xml", "pro", "txt", "json", "properties")
    }
}
