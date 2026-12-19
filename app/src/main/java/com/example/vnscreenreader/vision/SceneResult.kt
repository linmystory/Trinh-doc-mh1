package com.example.vnscreenreader.vision

import com.example.vnscreenreader.core.S
import com.example.vnscreenreader.core.t

data class SceneObject(val name: String, val placement: Placement?)

/** Kết quả mô tả một ảnh (từ AI đám mây). Mọi chuỗi đã được làm sạch bởi [SceneParser]. */
data class SceneResult(
    val description: String,
    val objects: List<SceneObject>,
    val text: String,
    val warnings: List<String>,
) {
    val isEmpty: Boolean get() = description.isBlank() && objects.isEmpty() && text.isBlank() && warnings.isEmpty()
}

/** Ghép các câu nói từ kết quả nhận diện, theo ngôn ngữ hiện hành. */
object ScenePhrases {
    const val MAX_SPOKEN_OBJECTS = 6

    fun colorAndLight(color: NamedColor, light: LightLevel?): String =
        if (light == null) color.phrase() else t(S.CAM_COLOR_IS, color.phrase(), light.phrase)

    /** "tên, vị trí" cho từng vật thể, nối bằng ". "; vật thể không có vị trí chỉ đọc tên. */
    fun objectList(items: List<SceneObject>, max: Int = MAX_SPOKEN_OBJECTS): String =
        items.take(max).joinToString(". ") { o ->
            if (o.placement == null) o.name else t(S.CAM_ITEM_AT, o.name, o.placement.phrase)
        }

    /** Câu "Vật thể: ..." cho chế độ nhận diện vật thể trên máy; chuỗi rỗng nếu không có gì. */
    fun objectsSentence(items: List<SceneObject>): String =
        if (items.isEmpty()) "" else t(S.CAM_OBJECTS, objectList(items))

    /**
     * Lời đọc cho kết quả AI đám mây: mô tả, rồi danh sách vật thể (chỉ khi có ít nhất một vị trí, vì chỗ giá trị của danh sách là
     * vị trí; không có thì mô tả đã đủ), chữ trong ảnh, và các cảnh báo.
     */
    fun scene(result: SceneResult): String {
        val parts = ArrayList<String>()
        if (result.description.isNotBlank()) parts += result.description
        if (result.objects.any { it.placement != null }) parts += t(S.CAM_OBJECTS, objectList(result.objects))
        if (result.text.isNotBlank()) parts += t(S.CAM_CLOUD_TEXT, result.text)
        result.warnings.forEach { parts += t(S.CAM_CLOUD_WARNING, it) }
        return parts.joinToString(". ") { it.trim().trimEnd('.', ' ') }
    }
}
