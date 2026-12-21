package com.example.vnscreenreader.core

/**
 * Quyết định NHÃN cuối cùng để đọc cho một phần tử, theo thứ tự ưu tiên (không chụp màn hình):
 *  1. Nhãn ứng dụng tự khai báo: contentDescription, text, labelFor/labeledBy, tooltip (giữ nguyên).
 *  2. Chữ gộp của các phần tử con (nút/hàng danh sách chứa chữ nhưng không có nhãn riêng).
 *  3. Đoán theo tên view ([UnlabeledNamer]), đánh dấu "nhãn đoán".
 *  4. Không có gì: giữ nguyên, bộ dựng câu sẽ đọc "<vai trò> không có nhãn".
 * Nguồn ở bước 2 chỉ được tính (có thể tốn IPC) khi thực sự cần nhờ tham số lười. (Từ v2.37.0 không còn bước "nhãn do người dùng tự gán":
 * chức năng "Nhãn của tôi" đã gỡ.)
 */
object LabelResolver {

    fun resolve(
        node: NodeSnapshot,
        mergedChildren: () -> String,
    ): NodeSnapshot {
        if (node.isPassword || hasAppLabel(node)) return node
        mergedChildren().takeIf { it.isNotBlank() }?.let { return node.copy(text = it) }
        UnlabeledNamer.guess(node.viewId)?.let { return node.copy(text = it, labelIsGuess = true) }
        return node
    }

    fun hasAppLabel(node: NodeSnapshot): Boolean =
        listOf(node.contentDescription, node.text, node.labeledByText, node.tooltip).any { !it.isNullOrBlank() }
}
