package com.example.vnscreenreader.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.example.vnscreenreader.R
import com.example.vnscreenreader.core.PermissionFeatures
import com.example.vnscreenreader.core.SettingsRepository
import com.example.vnscreenreader.core.t

/*
 * Ba trang tính năng cần quyền trong "Công cụ và tiện ích" (từ v2.37.0): Camera, Cuộc gọi và Vị trí. Trước đây quyền của cả ba nằm chung ở cuối trang
 * "Trạng thái và quyền", còn hai công tắc đọc người gọi và nói vị trí nằm ở trang Thông báo. Nay mỗi tính năng có một trang gom đủ: công tắc (nếu có) và
 * phần "Quyền" của riêng nó ([PermissionsSection]). Cách xin quyền không đổi: chỉ xin khi người dùng BẬT công tắc ([rememberPermissionRequest]); từ chối
 * thì công tắc giữ nguyên tắt. Giá trị cài đặt vẫn lưu ở đúng khóa cũ (`announce_calls`, `location_enabled`) nên không ai phải bật lại.
 */

/** Trang "Camera": giải thích vì sao cần quyền camera và cho biết đã cấp chưa. Camera chỉ xin quyền khi người dùng mở màn hình camera nên trang không có công tắc. */
@Composable
fun CameraScreen() {
    ScreenColumn(stringResource(R.string.sec_camera)) {
        BodyText(t(PermissionFeatures.camera.rationale))
        PermissionsSection(listOf(PermissionFeatures.camera))
    }
}

/**
 * Trang "Cuộc gọi": công tắc đọc người gọi đến. Quyền điện thoại và số cuộc gọi là bắt buộc; quyền danh bạ là tùy chọn (không cấp thì chỉ đọc số),
 * nên sau khi cấp quyền cuộc gọi mới hỏi thêm quyền danh bạ.
 */
@Composable
fun CallsScreen() {
    val context = LocalContext.current
    val settings = remember { SettingsRepository(context) }
    var callAnnounce by remember { mutableStateOf(settings.announceCalls) }
    val askContacts = rememberPermissionRequest(PermissionFeatures.contacts) { }
    val askCaller = rememberPermissionRequest(PermissionFeatures.caller) {
        callAnnounce = true
        settings.announceCalls = true
        askContacts()
    }

    ScreenColumn(stringResource(R.string.sec_calls)) {
        SettingSwitch(
            title = stringResource(R.string.rd_call_title),
            description = stringResource(R.string.rd_call_desc),
            checked = callAnnounce,
            onCheckedChange = { on ->
                if (on) {
                    askCaller()
                } else {
                    callAnnounce = false
                    settings.announceCalls = false
                }
            },
        )
        PermissionsSection(listOf(PermissionFeatures.caller, PermissionFeatures.contacts))
    }
}

/** Trang "Vị trí": công tắc cho phép hành động "Nói vị trí của tôi". Quyền vị trí chỉ được xin khi người dùng BẬT công tắc; chưa cấp thì công tắc giữ nguyên tắt. */
@Composable
fun LocationScreen() {
    val context = LocalContext.current
    val settings = remember { SettingsRepository(context) }
    var location by remember { mutableStateOf(settings.locationEnabled) }
    val askLocation = rememberPermissionRequest(PermissionFeatures.location) {
        location = true
        settings.locationEnabled = true
    }

    ScreenColumn(stringResource(R.string.sec_location)) {
        SettingSwitch(
            title = stringResource(R.string.rd_location_title),
            description = stringResource(R.string.rd_location_desc),
            checked = location,
            onCheckedChange = { on ->
                if (on) {
                    askLocation()
                } else {
                    location = false
                    settings.locationEnabled = false
                }
            },
        )
        PermissionsSection(listOf(PermissionFeatures.location))
    }
}
