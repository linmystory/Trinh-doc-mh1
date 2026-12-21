package com.example.vnscreenreader.core

/**
 * Một trang cài đặt: màn hình người dùng thật sự chỉnh. [key] được lưu qua lần xoay màn hình (rememberSaveable) và dùng làm
 * khóa chỉ mục tìm kiếm nên không đổi tên tùy tiện; khóa của bản trước khi có menu vẫn mở được (xem [SettingsNav.resolve]).
 * Thứ tự khai báo ở đây KHÔNG phải thứ tự hiển thị: thứ tự hiển thị là thứ tự trong [SettingsMenu.pages].
 */
enum class SettingsPage(val key: String) {
    VOICE("voice"),
    FEEDBACK("feedback"),
    READ_ELEMENTS("read_elements"),
    FOCUS("focus"),
    NOTIFICATIONS("notifications"),
    GESTURES("gestures"),
    APP_GESTURES("appgestures"),
    /** Trình đơn chung: cách mở và danh sách mọi chức năng, chia nhóm (chỉ xem). */
    MENUS_GENERAL("menus_general"),
    /** Trình đơn hành động nhanh: trình đơn phần tử do người dùng tự sắp xếp (thêm, bớt, đổi thứ tự, thay chức năng). */
    MENUS_QUICK("menus_quick"),
    TOUCH_TYPING("touch_typing"),
    HARDWARE_KEYS("hardware_keys"),

    /** Tối ưu hóa pin: giữ dịch vụ chạy lâu dài (v2.37.0; trước đây là một phần của trang "Trạng thái và quyền"). */
    BATTERY("battery"),

    /** Camera: quyền dùng camera cho nhận diện chữ, vật thể và màu (v2.37.0; trước đây là một dòng ở phần "Quyền"). */
    CAMERA("camera"),

    /** Cuộc gọi: công tắc đọc người gọi đến cùng quyền điện thoại và danh bạ (v2.37.0; trước đây nằm ở trang Thông báo). */
    CALLS("calls"),

    /** Vị trí: công tắc nói vị trí của tôi cùng quyền vị trí (v2.37.0; trước đây nằm ở trang Thông báo). */
    LOCATION("location"),

    /** Dịch chữ nước ngoài sang ngôn ngữ người dùng chọn khi đọc (v2.36.0; từ v2.37.0 nằm trong "Công cụ và tiện ích"). */
    TRANSLATION("translation"),
    PLUGINS("plugins"),
    BACKUP("backup"),
    LOG("log"),
    HELP("help"),
}

/**
 * Một menu: nhóm các trang cùng chủ đề, theo đúng thứ tự hiển thị. Danh sách chính chỉ hiện các menu; mở một menu mới thấy
 * các trang con của nó. Công tắc bật trình đọc màn hình KHÔNG thuộc menu nào: nó nằm thẳng ở đầu danh sách chính (xem AppRoot).
 */
enum class SettingsMenu(val key: String, val pages: List<SettingsPage>) {
    AUDIO("hub_audio", listOf(SettingsPage.VOICE, SettingsPage.FEEDBACK)),
    CONTENT("hub_content", listOf(SettingsPage.READ_ELEMENTS, SettingsPage.FOCUS, SettingsPage.NOTIFICATIONS)),
    CONTROL(
        "hub_control",
        listOf(
            SettingsPage.GESTURES,
            SettingsPage.APP_GESTURES,
            SettingsPage.MENUS_GENERAL,
            SettingsPage.MENUS_QUICK,
            SettingsPage.TOUCH_TYPING,
            SettingsPage.HARDWARE_KEYS,
        ),
    ),
    TOOLS(
        "hub_tools",
        listOf(
            SettingsPage.BATTERY,
            SettingsPage.CAMERA,
            SettingsPage.CALLS,
            SettingsPage.LOCATION,
            SettingsPage.TRANSLATION,
            SettingsPage.PLUGINS,
            SettingsPage.BACKUP,
            SettingsPage.LOG,
        ),
    ),
    HELP("hub_help", listOf(SettingsPage.HELP));

    /** Menu chỉ có một trang thì mở thẳng trang đó, không bắt người dùng qua một danh sách một mục. */
    val directPage: SettingsPage? get() = pages.singleOrNull()
}

/** Nơi người dùng đang đứng trong cây cài đặt. */
sealed interface SettingsDestination {
    /** Danh sách chính (công tắc bật trình đọc, ô tìm kiếm và các menu). */
    data object Root : SettingsDestination

    /** Danh sách trang con của một menu (chỉ dùng cho menu có từ hai trang trở lên). */
    data class Menu(val menu: SettingsMenu) : SettingsDestination

    /** Một trang cài đặt. */
    data class Page(val page: SettingsPage) : SettingsDestination
}

/**
 * Điều hướng trong cây menu: đổi khóa đã lưu thành [SettingsDestination] và ngược lại, nút Back lùi từng tầng, và trang
 * hiển thị ở bố cục rộng. Toàn bộ là hàm thuần để kiểm thử (SettingsMenuTest); giao diện chỉ gọi lại.
 */
object SettingsNav {
    /**
     * Khóa của các trang ở bản trước mà nay đã tách hoặc đổi chỗ: "Chi tiết đọc" (reading) tách thành nhiều trang, lấy trang
     * đầu; "Kiểm tra cử chỉ" (gesturetest) đã bỏ, về trang Cử chỉ; "Trình đơn nhanh" (menus) tách thành hai trang riêng, về trang
     * chỉnh được (hành động nhanh) vì đó là phần người dùng hay vào.
     *
     * KHÔNG có ở đây (và nay về danh sách chính, như mọi khóa lạ): "status" và "permissions" (trang "Trạng thái và quyền" đã giải thể
     * ở v2.37.0: công tắc bật trình đọc lên danh sách chính, pin/camera/cuộc gọi/vị trí sang "Công cụ và tiện ích") và "labels"
     * (chức năng "Nhãn của tôi" đã gỡ). Danh sách chính chính là nơi có công tắc bật trình đọc nên là chỗ hợp lý nhất để rơi về.
     */
    private val LEGACY_PAGE_KEYS: Map<String, SettingsPage> = mapOf(
        "reading" to SettingsPage.READ_ELEMENTS,
        "gesturetest" to SettingsPage.GESTURES,
        "menus" to SettingsPage.MENUS_QUICK,
    )

    private val pageByKey: Map<String, SettingsPage> = SettingsPage.entries.associateBy { it.key }
    private val menuByKey: Map<String, SettingsMenu> = SettingsMenu.entries.associateBy { it.key }
    private val menuByPage: Map<SettingsPage, SettingsMenu> =
        SettingsMenu.entries.flatMap { menu -> menu.pages.map { page -> page to menu } }.toMap()

    /** Trang hiển thị ở bố cục rộng khi chưa chọn gì: trang đầu của menu đầu. */
    val defaultPage: SettingsPage = SettingsMenu.entries.first().pages.first()

    /** Menu chứa [page] (mỗi trang đúng một menu, được kiểm thử). */
    fun menuOf(page: SettingsPage): SettingsMenu = checkNotNull(menuByPage[page]) { "Trang ${page.key} không thuộc menu nào" }

    /** Menu mà nút "Quay lại" của [page] đưa về; null nghĩa là về thẳng danh sách chính (menu chỉ có một trang). */
    fun parentMenu(page: SettingsPage): SettingsMenu? = menuOf(page).takeIf { it.directPage == null }

    /** Trang ứng với [key] (khóa hiện tại hoặc khóa cũ); null nếu không có. */
    fun pageForKey(key: String?): SettingsPage? = key?.let { pageByKey[it] ?: LEGACY_PAGE_KEYS[it] }

    /** Khóa đã lưu → nơi đứng; null hoặc khóa lạ về danh sách chính nên dữ liệu lưu hỏng không làm sập giao diện. */
    fun resolve(key: String?): SettingsDestination {
        if (key == null) return SettingsDestination.Root
        menuByKey[key]?.let { return open(it) }
        pageForKey(key)?.let { return SettingsDestination.Page(it) }
        return SettingsDestination.Root
    }

    /** Nơi đứng → khóa để lưu; danh sách chính là null. */
    fun keyOf(destination: SettingsDestination): String? = when (destination) {
        SettingsDestination.Root -> null
        is SettingsDestination.Menu -> destination.menu.key
        is SettingsDestination.Page -> destination.page.key
    }

    /** Chọn một menu ở danh sách chính: menu một trang mở thẳng trang đó, còn lại mở danh sách trang con. */
    fun open(menu: SettingsMenu): SettingsDestination =
        menu.directPage?.let { SettingsDestination.Page(it) } ?: SettingsDestination.Menu(menu)

    /** Back lùi đúng một tầng: trang → menu của nó (hoặc danh sách chính nếu menu chỉ có một trang) → danh sách chính. */
    fun back(destination: SettingsDestination): SettingsDestination = when (destination) {
        SettingsDestination.Root -> SettingsDestination.Root
        is SettingsDestination.Menu -> SettingsDestination.Root
        is SettingsDestination.Page ->
            parentMenu(destination.page)?.let { SettingsDestination.Menu(it) } ?: SettingsDestination.Root
    }

    /**
     * Bố cục rộng luôn có một trang ở khung nội dung (cây menu nằm cố định bên trái): trang đang mở, hoặc trang đầu của menu
     * đang mở, hoặc trang mặc định khi đang ở danh sách chính.
     */
    fun pageForWide(destination: SettingsDestination): SettingsPage = when (destination) {
        SettingsDestination.Root -> defaultPage
        is SettingsDestination.Menu -> destination.menu.pages.first()
        is SettingsDestination.Page -> destination.page
    }
}
