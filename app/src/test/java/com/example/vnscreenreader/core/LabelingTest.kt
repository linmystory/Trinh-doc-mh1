package com.example.vnscreenreader.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnlabeledNamerTest {
    @Test
    fun translatesMeaningfulIds() {
        assertEquals("đóng", UnlabeledNamer.guess("com.app:id/btn_close"))
        assertEquals("tìm kiếm", UnlabeledNamer.guess("com.app:id/ivSearch"))
        assertEquals("quay lại", UnlabeledNamer.guess("com.app:id/ic_back_icon"))
        assertEquals("chia sẻ", UnlabeledNamer.guess("share_button"))
    }

    @Test
    fun combinesTwoWords() {
        assertEquals("tải xuống ảnh", UnlabeledNamer.guess("com.app:id/btnDownloadPhoto"))
    }

    @Test
    fun unknownOrMeaninglessIds_giveNull() {
        assertNull(UnlabeledNamer.guess("com.app:id/btn_xyz"))   // một từ lạ => không đoán
        assertNull(UnlabeledNamer.guess("com.app:id/view_1"))
        assertNull(UnlabeledNamer.guess("com.app:id/btn_close_xyz")) // chỉ cần một từ không dịch được => bỏ
        assertNull(UnlabeledNamer.guess(null))
        assertNull(UnlabeledNamer.guess(""))
    }

    @Test
    fun tooManyWords_isRejected() {
        assertNull(UnlabeledNamer.guess("a:id/close_open_edit_save"))
    }
}

class LabelResolverTest {
    private val bare = NodeSnapshot(className = "android.widget.ImageButton", isClickable = true, viewId = "a:id/btn_close", packageName = "a")

    @Test
    fun appLabelWins_andNothingElseIsComputed() {
        val node = bare.copy(contentDescription = "Đóng cửa sổ")
        val out = LabelResolver.resolve(node) { error("không được gọi") }
        assertEquals(node, out)
    }

    @Test
    fun labeledByAndTooltip_countAsAppLabels() {
        assertEquals("Email, ô nhập", SpeechTextBuilder.buildNodeDescription(NodeSnapshot(labeledByText = "Email", isEditable = true)))
        assertEquals("Gửi, nút", SpeechTextBuilder.buildNodeDescription(NodeSnapshot(tooltip = "Gửi", className = "Button")))
    }

    @Test
    fun priority_children_thenGuess() {
        assertEquals("Con", LabelResolver.resolve(bare) { "Con" }.text)
        val guessed = LabelResolver.resolve(bare) { "" }
        assertEquals("đóng", guessed.text)
        assertTrue(guessed.labelIsGuess)
        assertEquals("đóng, nút, nhãn đoán", SpeechTextBuilder.buildNodeDescription(guessed))
    }

    @Test
    fun noInformation_staysUnlabeled_andPasswordIsUntouched() {
        val none = bare.copy(viewId = "a:id/zzz")
        assertEquals(none, LabelResolver.resolve(none) { "" })
        assertEquals("Nút không có nhãn", SpeechTextBuilder.buildNodeDescription(none))
        val pw = NodeSnapshot(isPassword = true, viewId = "a:id/btn_close")
        assertEquals(pw, LabelResolver.resolve(pw) { "y" })
    }
}
