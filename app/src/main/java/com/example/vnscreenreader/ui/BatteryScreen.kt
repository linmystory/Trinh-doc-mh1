package com.example.vnscreenreader.ui

import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.example.vnscreenreader.R

/**
 * Trang "Tối ưu hóa pin" (trong "Công cụ và tiện ích"): phần "Chạy ổn định lâu dài" của trang "Trạng thái và quyền" cũ, giữ nguyên nội dung và
 * cách làm. Cho biết ứng dụng đang bị hạn chế pin hay không và mở thẳng màn hình cài đặt tối ưu hóa pin của hệ thống; trạng thái đọc lại mỗi khi
 * quay về từ màn hình đó.
 */
@Composable
fun BatteryScreen() {
    val context = LocalContext.current
    var ignoringBattery by remember { mutableStateOf(isIgnoringBatteryOptimizations(context)) }
    var message by remember { mutableStateOf<String?>(null) }
    val unavailableText = stringResource(R.string.st_battery_unavailable)

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        ignoringBattery = isIgnoringBatteryOptimizations(context)
    }

    ScreenColumn(stringResource(R.string.sec_battery)) {
        SectionHeading(stringResource(R.string.st_stable_head))
        BodyText(stringResource(R.string.st_stable_body))
        BodyText(stringResource(if (ignoringBattery) R.string.st_battery_unrestricted else R.string.st_battery_optimized))
        PrimaryButton(stringResource(R.string.st_battery_button)) {
            message = if (openSystemSettings(context, Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) null else unavailableText
        }
        message?.let {
            Text(
                text = it,
                fontSize = 18.sp,
                color = HighContrastGreen,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean =
    context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true
