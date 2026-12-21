package com.example.vnscreenreader.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.example.vnscreenreader.R
import com.example.vnscreenreader.core.AccessibilityStatus

/**
 * Công tắc "bật trình đọc màn hình" nằm thẳng ở đầu danh sách chính (từ v2.37.0; trước đây ở trang "Trạng thái và quyền" trong menu "Bắt đầu").
 * Chạm vào công tắc mở Cài đặt Hỗ trợ tiếp cận của hệ thống, nơi người dùng bật hoặc tắt dịch vụ thật sự; trạng thái bật/tắt đọc lại mỗi khi
 * quay về từ màn hình đó. Kèm lời nhắc dùng một trình đọc một lúc, cảnh báo khi một trình đọc khác đang bật, và (chỉ khi dịch vụ còn tắt) lưu ý
 * công tắc bị hệ thống làm mờ với ứng dụng cài ngoài Google Play: khi đã bật rồi thì các lưu ý đó không còn ích gì nên danh sách chính gọn lại.
 *
 * Hàm chỉ thêm MỘT khối vào cột của nơi gọi nó (danh sách chính), không tự cuộn.
 */
@Composable
fun ServiceToggleSection() {
    val context = LocalContext.current
    var serviceEnabled by remember { mutableStateOf(AccessibilityStatus.isServiceEnabled(context)) }
    var otherReaderOn by remember { mutableStateOf(AccessibilityStatus.isOtherReaderEnabled(context)) }
    var message by remember { mutableStateOf<String?>(null) }
    val unavailableText = stringResource(R.string.accessibility_settings_unavailable)
    val onText = stringResource(R.string.ui_state_on)
    val offText = stringResource(R.string.ui_state_off)

    // Cập nhật khi quay lại từ màn hình Cài đặt hệ thống.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        serviceEnabled = AccessibilityStatus.isServiceEnabled(context)
        otherReaderOn = AccessibilityStatus.isOtherReaderEnabled(context)
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 96.dp)
                .toggleable(
                    value = serviceEnabled,
                    role = Role.Switch,
                    onValueChange = {
                        message = if (openSystemSettings(context, Settings.ACTION_ACCESSIBILITY_SETTINGS)) null else unavailableText
                    },
                )
                .semantics { stateDescription = if (serviceEnabled) onText else offText },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(stringResource(R.string.st_service_title), fontSize = 24.sp, color = Color.White, modifier = Modifier.weight(1f))
            Switch(
                checked = serviceEnabled,
                onCheckedChange = null,
                modifier = Modifier.padding(horizontal = 20.dp).scale(1.6f), // chừa chỗ vì scale không đổi kích thước layout
                colors = highContrastSwitchColors(),
            )
        }
        BodyText(stringResource(R.string.service_toggle_hint, stringResource(R.string.service_label)))
        if (otherReaderOn) {
            Text(text = stringResource(R.string.st_other_reader_warn), fontSize = 18.sp, color = HighContrastYellow)
        }
        message?.let {
            Text(
                text = it,
                fontSize = 18.sp,
                color = HighContrastGreen,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (!serviceEnabled) {
            SectionHeading(stringResource(R.string.st_restricted_head))
            BodyText(stringResource(R.string.st_restricted_body, stringResource(R.string.app_name)))
            BodyText(stringResource(R.string.st_other_reader))
        }
    }
}

/**
 * Mở màn hình cài đặt hệ thống theo [action].
 * @return false nếu thiết bị không có màn hình cài đặt đó (một số ROM/TV).
 */
internal fun openSystemSettings(context: Context, action: String): Boolean =
    try {
        // Không dùng NEW_TASK để nút Back quay về đúng màn hình này.
        context.startActivity(Intent(action))
        true
    } catch (e: ActivityNotFoundException) {
        false
    }
