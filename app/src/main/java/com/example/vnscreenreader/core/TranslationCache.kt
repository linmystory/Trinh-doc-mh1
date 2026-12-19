package com.example.vnscreenreader.core

/**
 * Khóa bộ nhớ đệm: ngôn ngữ nguồn THEO CÀI ĐẶT ([TranslationLanguages.AUTO] hoặc một mã), ngôn ngữ đích và chữ đã [TranslationPolicy.normalize].
 * Dùng nguồn theo cài đặt (không phải ngôn ngữ đã nhận diện) để tra được ngay trên luồng gọi, trước khi tốn công nhận diện.
 */
data class TranslationKey(val source: String, val target: String, val text: String)

/** Mục trong bộ nhớ đệm: bản dịch, hoặc [reason] "đã xét, không cần dịch" (cũng đáng nhớ để khỏi nhận diện lại). */
class CachedTranslation private constructor(val translation: String?, val engine: EngineKind?, val reason: NotNeededReason?) {
    companion object {
        fun translated(text: String, engine: EngineKind?) = CachedTranslation(text, engine, null)

        fun notNeeded(reason: NotNeededReason) = CachedTranslation(null, null, reason)
    }
}

/**
 * Bộ nhớ đệm LRU an toàn đa luồng, giới hạn theo số mục VÀ tổng số ký tự. Chỉ nằm trong RAM của phiên (không ghi ra đĩa, không nằm trong sao lưu):
 * nội dung trên màn hình có thể riêng tư.
 */
class TranslationCache(private val maxEntries: Int = 300, private val maxChars: Int = 200_000) {
    private val map = LinkedHashMap<TranslationKey, CachedTranslation>(64, 0.75f, true)
    private var chars = 0

    private fun cost(key: TranslationKey, value: CachedTranslation): Int = key.text.length + (value.translation?.length ?: 0)

    @Synchronized
    fun get(key: TranslationKey): CachedTranslation? = map[key]

    @Synchronized
    fun put(key: TranslationKey, value: CachedTranslation) {
        val size = cost(key, value)
        // Một mục lớn hơn cả ngân sách thì không nhớ: nhớ nó sẽ đẩy hết mọi thứ khác ra.
        if (size > maxChars) return
        map.put(key, value)?.let { chars -= cost(key, it) }
        chars += size
        val oldestFirst = map.entries.iterator()
        while ((map.size > maxEntries || chars > maxChars) && oldestFirst.hasNext()) {
            val eldest = oldestFirst.next()
            chars -= cost(eldest.key, eldest.value)
            oldestFirst.remove()
        }
    }

    @Synchronized
    fun clear() {
        map.clear()
        chars = 0
    }

    val size: Int
        @Synchronized get() = map.size
}
