package com.example.vnscreenreader.camera

import android.content.ClipboardManager
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.example.vnscreenreader.core.S
import com.example.vnscreenreader.core.t
import com.example.vnscreenreader.vision.CloudFailure
import com.example.vnscreenreader.vision.CloudOutcome
import com.example.vnscreenreader.vision.CloudProvider
import com.example.vnscreenreader.vision.ConsentMode
import com.example.vnscreenreader.vision.ModelCatalog
import com.example.vnscreenreader.vision.ModelListOutcome
import com.example.vnscreenreader.vision.ModelOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Cài đặt AI đám mây (tùy chọn, TẮT mặc định): bật/tắt, nhà cung cấp, khóa API của chính người dùng (dán từ bộ nhớ tạm rồi xóa bộ nhớ tạm,
 * lưu mã hóa bằng Android Keystore, không bao giờ hiện lại), tên mô hình, hỏi trước mỗi lần gửi, và kiểm tra kết nối bằng một ảnh tổng hợp (không chứa dữ liệu của người dùng).
 *
 * Chọn nhà cung cấp thì hiện NGAY danh sách mô hình gợi ý của nhà đó; nút "Tải danh sách mô hình" gọi máy chủ của nhà cung cấp bằng khóa đã lưu (không gửi ảnh)
 * để lấy danh sách thật của tài khoản. Chọn một mô hình trong danh sách sẽ điền và lưu tên mô hình; vẫn có thể tự gõ tên khác vào ô nhập.
 */
class CloudSettingsActivity : ComponentActivity() {

    private lateinit var store: CloudSettingsStore
    private lateinit var announcer: Announcer
    private lateinit var enableSwitch: Switch
    private lateinit var askSwitch: Switch
    private lateinit var providerGroup: RadioGroup
    private lateinit var modelField: EditText
    private lateinit var keyState: TextView
    private lateinit var modelsHeader: TextView
    private lateinit var modelsGroup: RadioGroup
    private val liveModels = HashMap<CloudProvider, List<ModelOption>>()
    private val client = CloudClient()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var shown: CloudProvider = CloudProvider.GEMINI
    private var loading = true
    private var testing = false
    private var loadingModels = false
    private var populating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = CloudSettingsStore(this)
        setContentView(buildUi())
        loadAll()
    }

    override fun onPause() {
        commitModel(announce = false)
        super.onPause()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun buildUi(): View {
        val pad = Ui.dp(this, 16)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        fun add(view: View) = column.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(this@CloudSettingsActivity, 12) })

        add(Ui.text(this, t(S.CS_INTRO)))

        enableSwitch = Switch(this).apply {
            text = t(S.CS_ENABLE)
            textSize = 18f
            setTextColor(Color.WHITE)
            setOnCheckedChangeListener { _, checked ->
                if (loading) return@setOnCheckedChangeListener
                store.enabled = checked
                if (checked && !store.hasKey(shown)) announcer.say(t(S.CS_KEY_NONE))
            }
        }
        add(enableSwitch)

        add(Ui.text(this, t(S.CS_PROVIDER)))
        providerGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            for (p in CloudProvider.entries) {
                addView(
                    RadioButton(this@CloudSettingsActivity).apply {
                        id = View.generateViewId()
                        text = p.displayName
                        textSize = 18f
                        setTextColor(Color.WHITE)
                        tag = p
                    },
                )
            }
            setOnCheckedChangeListener { group, checkedId ->
                if (loading) return@setOnCheckedChangeListener
                (group.findViewById<RadioButton>(checkedId)?.tag as? CloudProvider)?.let(::switchProvider)
            }
        }
        add(providerGroup)

        // Thứ tự theo cách dùng: nhà cung cấp -> khóa (cần để tải danh sách) -> tên mô hình -> danh sách mô hình.
        keyState = Ui.text(this, "")
        add(keyState)
        add(Ui.row(this, Ui.button(this, t(S.CS_KEY_PASTE)) { pasteKey() }, Ui.button(this, t(S.CS_KEY_CLEAR)) { clearKey() }))

        val modelLabel = Ui.text(this, t(S.CS_MODEL))
        add(modelLabel)
        modelField = EditText(this).apply {
            id = View.generateViewId()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
            textSize = 18f
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF909090.toInt())
            setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) commitModel(announce = true) }
        }
        modelLabel.labelFor = modelField.id
        add(modelField)

        modelsHeader = Ui.text(this, "")
        add(modelsHeader)
        add(Ui.button(this, t(S.CS_MODELS_LOAD)) { loadModels() })
        modelsGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            setOnCheckedChangeListener { group, checkedId ->
                if (populating) return@setOnCheckedChangeListener
                val id = group.findViewById<RadioButton>(checkedId)?.tag as? String ?: return@setOnCheckedChangeListener
                chooseModel(id)
            }
        }
        add(modelsGroup)

        askSwitch = Switch(this).apply {
            text = t(S.CS_ASK_EACH)
            textSize = 18f
            setTextColor(Color.WHITE)
            setOnCheckedChangeListener { _, checked ->
                if (!loading) store.consent = if (checked) ConsentMode.ASK_EACH_TIME else ConsentMode.ALWAYS
            }
        }
        add(askSwitch)

        add(Ui.row(this, Ui.button(this, t(S.CS_TEST)) { testConnection() }, Ui.button(this, t(S.CS_CLOSE)) { finish() }))

        val status = Ui.text(this, "", 16f).apply { setTextColor(0xFFB0B0B0.toInt()) }
        announcer = Announcer(status)
        add(status)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(column)
        }
        Ui.applyInsets(scroll)
        return scroll
    }

    private fun loadAll() {
        loading = true
        shown = store.provider
        enableSwitch.isChecked = store.enabled
        askSwitch.isChecked = store.consent == ConsentMode.ASK_EACH_TIME
        for (i in 0 until providerGroup.childCount) {
            val radio = providerGroup.getChildAt(i) as RadioButton
            radio.isChecked = radio.tag == shown
        }
        loadModelField()
        refreshKeyState()
        loading = false
    }

    private fun switchProvider(next: CloudProvider) {
        if (next == shown) return
        commitModel(announce = false)
        store.provider = next
        shown = next
        loadModelField()
        refreshKeyState()
    }

    private fun loadModelField() {
        modelField.setText(store.typedModel(shown))
        modelField.hint = if (shown.needsModelInput) t(S.CS_MODEL_REQUIRED) else shown.defaultModel
        populateModels()
    }

    /** Dựng danh sách chọn mô hình của nhà cung cấp đang hiện: danh sách thật nếu đã tải trong lần mở này, không thì gợi ý dựng sẵn. */
    private fun populateModels() {
        populating = true
        modelsGroup.removeAllViews()
        val live = liveModels[shown]
        val options = live ?: ModelCatalog.suggestions(shown)
        modelsHeader.text = t(
            when {
                live != null -> S.CS_MODELS_LIVE
                options.isEmpty() -> S.CS_MODELS_NONE
                else -> S.CS_MODELS_SUGGESTED
            },
        )
        val current = store.modelFor(shown)
        for (option in options) {
            modelsGroup.addView(
                RadioButton(this).apply {
                    id = View.generateViewId()
                    text = option.label
                    textSize = 18f
                    setTextColor(Color.WHITE)
                    tag = option.id
                    isChecked = option.id == current
                },
            )
        }
        populating = false
    }

    /** Đánh dấu mô hình khớp tên đang dùng (gõ tay hoặc mặc định) mà không kích hoạt việc lưu. */
    private fun syncSelection() {
        val current = store.modelFor(shown)
        populating = true
        for (i in 0 until modelsGroup.childCount) {
            val radio = modelsGroup.getChildAt(i) as RadioButton
            radio.isChecked = radio.tag == current
        }
        populating = false
    }

    private fun chooseModel(id: String) {
        modelField.setText(id)
        store.setModel(shown, id)
        val label = (liveModels[shown] ?: ModelCatalog.suggestions(shown)).firstOrNull { it.id == id }?.label ?: id
        announcer.say(t(S.CS_MODEL_SELECTED, label))
    }

    /** Tải danh sách mô hình thật bằng khóa đã lưu. Không gửi ảnh; chỉ khóa tới đúng máy chủ của nhà cung cấp (xem [CloudClient]). */
    private fun loadModels() {
        if (loadingModels) return
        val provider = shown
        if (!store.hasKey(provider)) {
            announcer.say(t(S.CS_MODELS_NEED_KEY))
            return
        }
        loadingModels = true
        announcer.say(t(S.CS_MODELS_LOADING))
        scope.launch {
            val outcome = try {
                withContext(Dispatchers.IO) {
                    // Giải mã khóa bằng Keystore ở luồng nền; khóa chỉ sống suốt lần gọi này.
                    val apiKey = store.loadKey(provider)
                    if (apiKey == null) ModelListOutcome.Failure(CloudFailure.NOT_READY) else client.listModels(provider, apiKey)
                }
            } finally {
                loadingModels = false
            }
            when (outcome) {
                is ModelListOutcome.Success -> {
                    liveModels[provider] = outcome.models
                    if (provider == shown) {
                        populateModels()
                        announcer.say(t(S.CS_MODELS_LOADED))
                    }
                }
                is ModelListOutcome.Failure -> if (provider == shown) announcer.say(modelsFailure(outcome.kind))
            }
        }
    }

    private fun modelsFailure(kind: CloudFailure): String = when (kind) {
        CloudFailure.AUTH, CloudFailure.LIMIT, CloudFailure.TIMEOUT, CloudFailure.OFFLINE -> t(kind.key)
        CloudFailure.EMPTY -> t(S.CS_MODELS_EMPTY)
        else -> t(S.CS_MODELS_FAILED)
    }

    /** Lưu tên mô hình đang gõ. Để trống = dùng mặc định (OpenAI không có mặc định nên bắt buộc nhập). */
    private fun commitModel(announce: Boolean) {
        if (!::modelField.isInitialized || !::store.isInitialized) return
        val saved = store.setModel(shown, modelField.text.toString())
        if (announce && (!saved || store.modelFor(shown) == null)) announcer.say(t(S.CS_MODEL_REQUIRED))
        if (::modelsGroup.isInitialized) syncSelection()
    }

    private fun refreshKeyState() {
        keyState.text = t(if (store.hasKey(shown)) S.CS_KEY_SAVED else S.CS_KEY_NONE)
    }

    /** Dán khóa từ bộ nhớ tạm: chuẩn hóa, mã hóa bằng Keystore rồi XÓA bộ nhớ tạm để khóa không nằm lại chỗ ứng dụng khác đọc được. Khóa không được ghi nhật ký. */
    private fun pasteKey() {
        val clipboard = getSystemService(ClipboardManager::class.java)
        val raw = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        val provider = shown
        scope.launch {
            val result = withContext(Dispatchers.IO) { store.saveKey(provider, raw) }
            when (result) {
                CloudSettingsStore.KeyResult.SAVED -> {
                    clipboard?.clearPrimaryClip()
                    announcer.say(t(S.CS_KEY_PASTED))
                }
                CloudSettingsStore.KeyResult.INVALID -> announcer.say(t(S.CS_KEY_INVALID))
                CloudSettingsStore.KeyResult.STORE_FAILED -> announcer.say(t(S.CS_KEY_STORE_FAILED))
            }
            refreshKeyState()
        }
    }

    private fun clearKey() {
        store.clearKey(shown)
        refreshKeyState()
        announcer.say(t(S.CS_KEY_CLEARED))
    }

    /**
     * Gửi MỘT ảnh tổng hợp (hình tròn đỏ trên nền xám, không chứa dữ liệu của người dùng) bằng khóa và mô hình đã lưu. Máy chủ trả mã 2xx nghĩa là mạng,
     * khóa và tên mô hình đều đúng, kể cả khi nội dung trả về không dùng được hoặc bị chặn.
     */
    private fun testConnection() {
        if (testing) return
        commitModel(announce = false)
        testing = true
        announcer.say(t(S.CS_TEST_RUNNING))
        scope.launch {
            val outcome = try {
                withContext(Dispatchers.IO) {
                    val config = store.config()
                    val jpeg = ImageTools.syntheticJpeg()
                    if (config == null || jpeg == null) CloudOutcome.Failure(CloudFailure.NOT_READY) else client.describe(config, jpeg, "English")
                }
            } finally {
                testing = false
            }
            announcer.say(
                when (outcome) {
                    is CloudOutcome.Success -> t(S.CS_TEST_OK)
                    is CloudOutcome.Failure ->
                        if (outcome.kind == CloudFailure.EMPTY || outcome.kind == CloudFailure.BLOCKED) t(S.CS_TEST_OK) else t(outcome.kind.key)
                },
            )
        }
    }
}
