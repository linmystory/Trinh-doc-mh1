package com.example.vnscreenreader.ui

import android.content.Intent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.example.vnscreenreader.R
import com.example.vnscreenreader.ai.mlkit.MlKitTranslationModels
import com.example.vnscreenreader.camera.CloudSettingsActivity
import com.example.vnscreenreader.camera.CloudSettingsStore
import com.example.vnscreenreader.core.SettingsRepository
import com.example.vnscreenreader.core.TranslationEngineMode
import com.example.vnscreenreader.core.TranslationLanguages
import com.example.vnscreenreader.core.TranslationModelException
import com.example.vnscreenreader.core.TranslationModelPlan
import com.example.vnscreenreader.core.TranslationReadMode
import com.example.vnscreenreader.vision.CloudPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Trang "Dịch tự động" (trong "Công cụ và tiện ích" từ v2.37.0): bật/tắt, ngôn ngữ nguồn (Tự động hoặc cố định) và đích (luôn có tiếng Việt), công cụ dịch
 * (chọn trong danh sách), cách đọc bản dịch, đồng ý riêng cho AI đám mây và quản lý gói ngôn ngữ trên máy. Cài đặt lưu qua [SettingsRepository] (dịch vụ đọc có hiệu lực ngay); việc tải/xóa gói chạy ở luồng nền.
 *
 * Quyền riêng tư: mục "gửi chữ tới AI đám mây" chỉ hiện công tắc khi AI đám mây đã bật và có khóa; đồng ý lưu riêng cho từng nhà cung cấp
 * ([CloudSettingsStore.translationAllowed]) và tự thu hồi khi xóa khóa.
 *
 * CHƯA BIÊN DỊCH THỬ ngoại tuyến (Compose): viết theo đúng mẫu của các trang cài đặt khác; lần biên dịch đầu tiên trên CI sẽ xác nhận.
 */
@Composable
fun TranslationScreen() {
    val context = LocalContext.current
    val resources = LocalResources.current
    val locale = LocalLocale.current.platformLocale
    val settings = remember { SettingsRepository(context) }
    val cloud = remember { CloudSettingsStore(context) }
    val models = remember { MlKitTranslationModels() }
    val scope = rememberCoroutineScope()

    var enabled by remember { mutableStateOf(settings.translationEnabled) }
    var source by remember { mutableStateOf(settings.translationSource) }
    var target by remember { mutableStateOf(settings.translationTarget) }
    var engine by remember { mutableStateOf(settings.translationEngine) }
    var readMode by remember { mutableStateOf(settings.translationReadMode) }
    var cellular by remember { mutableStateOf(settings.translationCellular) }
    var copy by remember { mutableStateOf(settings.translationCopy) }

    // Trạng thái đám mây đọc lại mỗi khi quay về trang (người dùng vừa ở màn hình cài đặt AI đám mây).
    var cloudReady by remember { mutableStateOf(false) }
    var cloudAllowed by remember { mutableStateOf(false) }
    var providerName by remember { mutableStateOf("") }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val provider = cloud.provider
        providerName = provider.displayName
        cloudReady = CloudPolicy.translationReady(cloud.state(), true)
        cloudAllowed = cloud.translationAllowed(provider)
    }

    // Gói ngôn ngữ đã tải: null = chưa biết/đang đọc. Lỗi đọc hiện riêng để người dùng không tưởng là "chưa tải gói nào".
    var downloaded by remember { mutableStateOf<Set<String>?>(null) }
    var listFailed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    suspend fun reloadModels() {
        val result = withContext(Dispatchers.IO) { models.downloaded() }
        downloaded = result.getOrNull()
        listFailed = result.isFailure
    }
    LaunchedEffect(Unit) { reloadModels() }

    val languages = remember(locale) { TranslationLanguages.options(locale) }
    val sourceTags = remember(languages) { listOf(TranslationLanguages.AUTO) + languages.map { it.tag } }
    val sourceNames = listOf(stringResource(R.string.tr_source_auto)) + languages.map { it.name }
    val targetTags = remember(languages) { languages.map { it.tag } }
    val targetNames = languages.map { it.name }

    ScreenColumn(stringResource(R.string.sec_translate)) {
        SettingSwitch(
            title = stringResource(R.string.tr_enable_title),
            description = stringResource(R.string.tr_enable_desc),
            checked = enabled,
            onCheckedChange = {
                enabled = it
                settings.translationEnabled = it
            },
        )

        SettingPicker(
            title = stringResource(R.string.tr_source_title),
            description = stringResource(R.string.tr_source_desc),
            options = sourceNames,
            selectedIndex = sourceTags.indexOf(source).coerceAtLeast(0),
            onSelect = { index ->
                source = sourceTags[index]
                settings.translationSource = source
            },
        )
        SettingPicker(
            title = stringResource(R.string.tr_target_title),
            description = stringResource(R.string.tr_target_desc),
            options = targetNames,
            selectedIndex = targetTags.indexOf(target).coerceAtLeast(0),
            onSelect = { index ->
                target = targetTags[index]
                settings.translationTarget = target
            },
        )

        // Công cụ dịch: một nút ghi lựa chọn hiện tại, chạm mở danh sách chọn (SettingPicker) thay vì dàn cả bốn nút chọn giữa trang.
        SettingPicker(
            title = stringResource(R.string.tr_engine_title),
            description = stringResource(R.string.tr_engine_desc),
            options = listOf(
                stringResource(R.string.tr_engine_device),
                stringResource(R.string.tr_engine_device_cloud),
                stringResource(R.string.tr_engine_cloud_device),
                stringResource(R.string.tr_engine_cloud),
            ),
            selectedIndex = TranslationEngineMode.entries.indexOf(engine).coerceAtLeast(0),
            onSelect = { index ->
                engine = TranslationEngineMode.entries[index]
                settings.translationEngine = engine
            },
        )
        SettingChoice(
            title = stringResource(R.string.tr_read_title),
            description = null,
            options = listOf(stringResource(R.string.tr_read_only), stringResource(R.string.tr_read_both)),
            selectedIndex = TranslationReadMode.entries.indexOf(readMode).coerceAtLeast(0),
            onSelect = { index ->
                readMode = TranslationReadMode.entries[index]
                settings.translationReadMode = readMode
            },
        )

        SectionHeading(stringResource(R.string.tr_cloud_title))
        if (cloudReady) {
            SettingSwitch(
                title = stringResource(R.string.tr_cloud_title),
                description = stringResource(R.string.tr_cloud_desc, providerName),
                checked = cloudAllowed,
                onCheckedChange = {
                    cloudAllowed = it
                    cloud.setTranslationAllowed(cloud.provider, it)
                },
            )
        } else {
            BodyText(stringResource(R.string.tr_cloud_unavailable))
        }
        PrimaryButton(stringResource(R.string.tr_cloud_open)) {
            context.startActivity(Intent(context, CloudSettingsActivity::class.java))
        }

        SettingSwitch(
            title = stringResource(R.string.tr_cellular_title),
            description = stringResource(R.string.tr_cellular_desc),
            checked = cellular,
            onCheckedChange = {
                cellular = it
                settings.translationCellular = it
            },
        )
        SettingSwitch(
            title = stringResource(R.string.tr_copy_title),
            description = stringResource(R.string.tr_copy_desc),
            checked = copy,
            onCheckedChange = {
                copy = it
                settings.translationCopy = it
            },
        )

        SectionHeading(stringResource(R.string.tr_models_head))
        val installed = downloaded
        when {
            listFailed -> BodyText(stringResource(R.string.tr_models_error))
            installed == null -> Unit
            installed.isEmpty() -> BodyText(stringResource(R.string.tr_models_none))
            else -> BodyText(
                stringResource(
                    R.string.tr_models_list,
                    installed.sorted().joinToString(", ") { TranslationLanguages.displayName(it, locale) },
                ),
            )
        }
        BodyText(stringResource(R.string.tr_models_hint))
        PrimaryButton(stringResource(R.string.tr_models_download)) {
            if (busy) return@PrimaryButton
            val wanted = TranslationModelPlan.languagesFor(source, target)
            val names = wanted.joinToString(", ") { TranslationLanguages.displayName(it, locale) }
            busy = true
            status = resources.getString(R.string.msg_tr_model_download, names)
            scope.launch {
                val result = withContext(Dispatchers.IO) { models.download(wanted, cellular) }
                status = if (result.isSuccess) {
                    resources.getString(R.string.msg_tr_model_ready, names)
                } else {
                    val failed = (result.exceptionOrNull() as? TranslationModelException)?.languages ?: wanted
                    resources.getString(R.string.msg_tr_model_failed, failed.joinToString(", ") { TranslationLanguages.displayName(it, locale) })
                }
                reloadModels()
                busy = false
            }
        }

        val deletable = installed?.sorted().orEmpty()
        if (deletable.isEmpty()) {
            BodyText(stringResource(R.string.tr_models_delete_none))
        } else {
            SettingPicker(
                title = stringResource(R.string.tr_models_delete_title),
                description = null,
                options = deletable.map { TranslationLanguages.displayName(it, locale) },
                selectedIndex = -1,
                placeholder = stringResource(R.string.tr_models_delete_pick),
                onSelect = { index ->
                    val language = deletable[index]
                    val name = TranslationLanguages.displayName(language, locale)
                    if (!busy) {
                        busy = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) { models.delete(language) }
                            status = resources.getString(
                                if (result.isSuccess) R.string.tr_models_deleted else R.string.tr_models_delete_failed,
                                name,
                            )
                            reloadModels()
                            busy = false
                        }
                    }
                },
            )
        }

        status?.let {
            Text(text = it, color = Color.White, fontSize = 18.sp, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
}
