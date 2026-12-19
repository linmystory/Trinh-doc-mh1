package com.example.vnscreenreader.camera

import android.content.Context
import android.content.SharedPreferences
import com.example.vnscreenreader.core.DeviceStorage
import com.example.vnscreenreader.vision.ApiKeyRules
import com.example.vnscreenreader.vision.CloudConfig
import com.example.vnscreenreader.vision.CloudProvider
import com.example.vnscreenreader.vision.CloudState
import com.example.vnscreenreader.vision.ConsentMode
import com.example.vnscreenreader.vision.ModelRules

/**
 * Cài đặt AI đám mây. Kho ở bộ nhớ thường (chỉ mở được sau khi mở khóa máy) và NẰM NGOÀI lược đồ sao lưu cài đặt: khóa API chỉ tồn tại ở đây dưới dạng
 * bản mã của Android Keystore ([KeyVault]). Mặc định mọi thứ TẮT. Máy còn khóa thì mọi hàm đọc trả giá trị "chưa sẵn sàng" và hàm ghi không làm gì.
 * Hàm có chữ "Key" mã/giải mã bằng Keystore nên gọi từ luồng nền.
 */
class CloudSettingsStore(context: Context) {
    private val app: Context = context.applicationContext

    /** Mở kho mỗi lần dùng (không giữ trong thuộc tính): lúc máy còn khóa nó là null và phải thử lại sau khi mở khóa. */
    private fun prefs(): SharedPreferences? = DeviceStorage.credentialPrefs(app, PREFS_NAME)

    enum class KeyResult { SAVED, INVALID, STORE_FAILED }

    var enabled: Boolean
        get() = prefs()?.getBoolean(K_ENABLED, false) ?: false
        set(value) {
            prefs()?.edit()?.putBoolean(K_ENABLED, value)?.apply()
        }

    var provider: CloudProvider
        get() = CloudProvider.fromId(prefs()?.getString(K_PROVIDER, null))
        set(value) {
            prefs()?.edit()?.putString(K_PROVIDER, value.id)?.apply()
        }

    var consent: ConsentMode
        get() = ConsentMode.fromPref(prefs()?.getInt(K_CONSENT, ConsentMode.ASK_EACH_TIME.pref) ?: ConsentMode.ASK_EACH_TIME.pref)
        set(value) {
            prefs()?.edit()?.putInt(K_CONSENT, value.pref)?.apply()
        }

    /** Đã đọc lời giải thích lần đầu cho nhà cung cấp này chưa (mỗi nhà một lần: đổi nhà thì ảnh đi tới nơi khác nên phải đọc lại). */
    fun firstUseAcknowledged(p: CloudProvider): Boolean = prefs()?.getBoolean(K_ACK + p.id, false) ?: false

    fun acknowledgeFirstUse(p: CloudProvider) {
        prefs()?.edit()?.putBoolean(K_ACK + p.id, true)?.apply()
    }

    /**
     * Người dùng đã đồng ý gửi CHỮ trên màn hình tới nhà cung cấp này để dịch chưa (mỗi nhà một cờ, mặc định TẮT). Tách khỏi chế độ đồng ý gửi ảnh: chữ được
     * gửi liên tục khi đọc nên không hỏi từng lần được. Nằm trong kho được bảo vệ cùng khóa API, không vào tệp sao lưu.
     */
    fun translationAllowed(p: CloudProvider): Boolean = prefs()?.getBoolean(K_TRANSLATE + p.id, false) ?: false

    fun setTranslationAllowed(p: CloudProvider, allowed: Boolean) {
        prefs()?.edit()?.putBoolean(K_TRANSLATE + p.id, allowed)?.apply()
    }

    /** Tên mô hình đang dùng: tên người dùng nhập (đã lọc) hoặc mặc định của nhà cung cấp; null nếu nhà này bắt buộc tự nhập mà chưa nhập. */
    fun modelFor(p: CloudProvider): String? =
        ModelRules.sanitize(prefs()?.getString(K_MODEL + p.id, null)) ?: p.defaultModel.takeIf { it.isNotEmpty() }

    /** Tên mô hình người dùng đã tự nhập (rỗng nếu đang dùng mặc định), để hiện lại trong ô nhập. */
    fun typedModel(p: CloudProvider): String = ModelRules.sanitize(prefs()?.getString(K_MODEL + p.id, null)).orEmpty()

    /**
     * Lưu tên mô hình. Rỗng = dùng mặc định (xóa bản đã nhập). @return false nếu tên chứa ký tự không hợp lệ (không lưu gì) hoặc máy còn khóa.
     */
    fun setModel(p: CloudProvider, raw: String): Boolean {
        val prefs = prefs() ?: return false
        if (raw.isBlank()) {
            prefs.edit().remove(K_MODEL + p.id).apply()
            return true
        }
        val clean = ModelRules.sanitize(raw) ?: return false
        prefs.edit().putString(K_MODEL + p.id, clean).apply()
        return true
    }

    fun hasKey(p: CloudProvider): Boolean = prefs()?.contains(K_KEY + p.id) ?: false

    /** Chuẩn hóa, mã hóa rồi lưu khóa API dán vào. Chặn luồng (Keystore). */
    fun saveKey(p: CloudProvider, raw: String?): KeyResult {
        val prefs = prefs() ?: return KeyResult.STORE_FAILED
        val key = ApiKeyRules.normalize(raw) ?: return KeyResult.INVALID
        val blob = KeyVault.encrypt(key, p.id) ?: return KeyResult.STORE_FAILED
        prefs.edit().putString(K_KEY + p.id, blob).apply()
        return KeyResult.SAVED
    }

    /** Khóa API đã giải mã, hoặc null nếu chưa có/không giải mã được. Chặn luồng (Keystore). Giữ trong bộ nhớ càng ngắn càng tốt. */
    fun loadKey(p: CloudProvider): String? = KeyVault.decrypt(prefs()?.getString(K_KEY + p.id, null), p.id)

    fun clearKey(p: CloudProvider) {
        // Xóa khóa cũng thu hồi đồng ý dịch chữ: đồng ý gắn với vòng đời của khóa, nhập khóa mới phải đồng ý lại.
        prefs()?.edit()?.remove(K_KEY + p.id)?.remove(K_TRANSLATE + p.id)?.apply()
    }

    /** Ảnh chụp nhanh cho [com.example.vnscreenreader.vision.CloudPolicy.gate]; không giải mã khóa nên chạy được ở luồng chính. */
    fun state(): CloudState {
        val p = provider
        return CloudState(
            enabled = enabled,
            hasKey = hasKey(p),
            modelOk = modelFor(p) != null,
            consent = consent,
            firstUseAcknowledged = firstUseAcknowledged(p),
        )
    }

    /** Cấu hình đầy đủ để gọi mạng (có khóa đã giải mã); null nếu thiếu khóa hoặc tên mô hình. Chặn luồng (Keystore). */
    fun config(): CloudConfig? {
        val p = provider
        val model = modelFor(p) ?: return null
        val key = loadKey(p) ?: return null
        return CloudConfig(p, model, key)
    }

    companion object {
        const val PREFS_NAME = "cloud_prefs"
        private const val K_ENABLED = "enabled"
        private const val K_PROVIDER = "provider"
        private const val K_CONSENT = "consent"
        private const val K_ACK = "ack_"
        private const val K_MODEL = "model_"
        private const val K_KEY = "key_"
        private const val K_TRANSLATE = "translate_"
    }
}
