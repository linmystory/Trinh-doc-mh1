package com.example.vnscreenreader.core

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StoragePolicyTest {

    private lateinit var root: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("storagepolicy").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun prefsDir(dataDir: File) = File(dataDir, StoragePolicy.PREFS_DIR).also { it.mkdirs() }

    private fun dataDir(name: String) = File(root, name).also { it.mkdirs() }

    // ---- Chia kho theo nơi lưu ----

    @Test
    fun everyPreferencesFileLivesInExactlyOneStorage() {
        val device = StoragePolicy.DEVICE_PROTECTED
        val credential = StoragePolicy.CREDENTIAL_PROTECTED
        assertEquals("không kho nào ở cả hai nơi", emptySet<String>(), device.toSet().intersect(credential.toSet()))
        assertEquals("mỗi kho đều có nơi ở", StoragePolicy.PREFS_NAMES.toSet(), (device + credential).toSet())
        assertEquals("không tên nào lặp", StoragePolicy.PREFS_NAMES.size, StoragePolicy.PREFS_NAMES.toSet().size)
    }

    @Test
    fun thePluginStateAndTheCloudSettingsAreCredentialProtected() {
        assertEquals(setOf("plugin_prefs", "cloud_prefs"), StoragePolicy.CREDENTIAL_PROTECTED.toSet())
        assertTrue(StoragePolicy.isCredentialProtected(StoragePolicy.PLUGIN_PREFS))
        assertTrue(StoragePolicy.isCredentialProtected(StoragePolicy.CLOUD_PREFS))
    }

    @Test
    fun theRetiredLabelStoreIsNoLongerAStoreButIsStillCleanedUp() {
        // Chức năng "Nhãn của tôi" đã gỡ ở 2.37.0: tệp kho nhãn không còn thuộc kho nào của ứng dụng...
        assertEquals(listOf("custom_labels"), StoragePolicy.RETIRED_PREFS)
        assertFalse("custom_labels" in StoragePolicy.PREFS_NAMES)
        assertFalse(StoragePolicy.isCredentialProtected("custom_labels"))
        assertEquals(emptySet<String>(), StoragePolicy.RETIRED_PREFS.toSet().intersect(StoragePolicy.PREFS_NAMES.toSet()))
        // ... nhưng vẫn nằm trong danh sách phải dọn, và dọn được cả tệp chính lẫn tệp dự phòng ở cả hai bộ nhớ.
        val device = dataDir("user_de")
        val credential = dataDir("user")
        for (dir in listOf(device, credential)) {
            File(prefsDir(dir), "custom_labels.xml").writeText("<map/>")
            File(prefsDir(dir), "custom_labels.xml.bak").writeText("<map/>")
            File(prefsDir(dir), "plugin_prefs.xml").writeText("<map/>")
        }
        for (name in StoragePolicy.RETIRED_PREFS) for (dir in listOf(device, credential)) assertTrue(StoragePolicy.deletePrefs(dir, name))
        for (dir in listOf(device, credential)) {
            assertFalse(StoragePolicy.prefsExist(dir, "custom_labels"))
            assertTrue("kho khác không bị đụng tới", StoragePolicy.prefsExist(dir, "plugin_prefs"))
        }
    }

    @Test
    fun theCloudSettingsHoldingTheApiKeyAreNotPartOfTheBackupSchema() {
        // Khóa API (đã mã hóa bằng Keystore) không được lọt vào tệp sao lưu/khôi phục cài đặt: kho này phải nằm NGOÀI lược đồ sao lưu.
        assertFalse(StoragePolicy.CLOUD_PREFS in BackupSchema.FILES)
    }

    @Test
    fun whatTheServiceReadsBeforeUnlockStaysDeviceProtected() {
        // Giọng, cử chỉ và bố cục trình đơn phải có ngay ở màn hình nhập mã: nếu ai chuyển chúng sang bộ nhớ thường thì phiên đọc không dựng được lúc khóa.
        assertEquals(
            setOf(BackupSchema.SETTINGS, BackupSchema.GESTURES, BackupSchema.APP_GESTURES, BackupSchema.MENU_LAYOUT),
            StoragePolicy.DEVICE_PROTECTED.toSet(),
        )
        for (name in StoragePolicy.DEVICE_PROTECTED) assertFalse(name, StoragePolicy.isCredentialProtected(name))
    }

    @Test
    fun aNameThatIsNotListedIsNotCredentialProtected() {
        assertFalse(StoragePolicy.isCredentialProtected("kho_la"))
    }

    // ---- Quyết định chuyển kho ----

    @Test
    fun nothingToMoveWhenTheOldPlaceHasNothing() {
        assertEquals(StoragePolicy.PrefsMove.NOTHING, StoragePolicy.planMove(oldExists = false, newExists = false))
        assertEquals(StoragePolicy.PrefsMove.NOTHING, StoragePolicy.planMove(oldExists = false, newExists = true))
    }

    @Test
    fun theOldCopyIsMovedWhenTheNewPlaceHasNone() {
        assertEquals(StoragePolicy.PrefsMove.MOVE, StoragePolicy.planMove(oldExists = true, newExists = false))
    }

    @Test
    fun whenBothExistTheNewCopyWinsAndTheOldOneIsDropped() {
        // Lần chuyển trước dừng giữa chừng: bản mới đã được ghi sau nên mới hơn, không được ghi đè bằng bản cũ.
        assertEquals(StoragePolicy.PrefsMove.DISCARD_OLD, StoragePolicy.planMove(oldExists = true, newExists = true))
    }

    // ---- Nhận ra và xóa tệp kho ----

    @Test
    fun prefsFilesAreTheMainFileAndItsBackup() {
        val data = dataDir("data")
        val files = StoragePolicy.prefsFiles(data, "cloud_prefs")
        assertEquals(
            listOf("cloud_prefs.xml", "cloud_prefs.xml.bak"),
            files.map { it.name },
        )
        assertTrue(files.all { it.parentFile == File(data, "shared_prefs") })
    }

    @Test
    fun aStoreExistsWhenItsMainFileIsThere() {
        val data = dataDir("data")
        assertFalse(StoragePolicy.prefsExist(data, "plugin_prefs"))
        File(prefsDir(data), "plugin_prefs.xml").writeText("<map/>")
        assertTrue(StoragePolicy.prefsExist(data, "plugin_prefs"))
    }

    @Test
    fun aStoreWithOnlyTheBackupCountsAsExistingBecauseAndroidRestoresFromIt() {
        val data = dataDir("data")
        File(prefsDir(data), "plugin_prefs.xml.bak").writeText("<map/>")
        assertTrue(StoragePolicy.prefsExist(data, "plugin_prefs"))
    }

    @Test
    fun aNeighbouringStoreWithAPrefixedNameIsNotMistakenForIt() {
        val data = dataDir("data")
        File(prefsDir(data), "plugin_prefs_extra.xml").writeText("<map/>")
        assertFalse(StoragePolicy.prefsExist(data, "plugin_prefs"))
    }

    @Test
    fun deletingAStoreRemovesBothFilesAndLeavesTheOthers() {
        val data = dataDir("data")
        val dir = prefsDir(data)
        File(dir, "cloud_prefs.xml").writeText("a")
        File(dir, "cloud_prefs.xml.bak").writeText("b")
        File(dir, "plugin_prefs.xml").writeText("c")

        assertTrue(StoragePolicy.deletePrefs(data, "cloud_prefs"))

        assertFalse(StoragePolicy.prefsExist(data, "cloud_prefs"))
        assertTrue(File(dir, "plugin_prefs.xml").exists())
    }

    @Test
    fun deletingAStoreThatIsNotThereIsHarmless() {
        assertTrue(StoragePolicy.deletePrefs(dataDir("data"), "cloud_prefs"))
    }

    @Test
    fun deletingReportsFailureWhenAFileCannotBeRemovedButStillRemovesTheOther() {
        val data = dataDir("data")
        val dir = prefsDir(data)
        // Một THƯ MỤC không rỗng trùng tên tệp chính: File.delete() trả false, giả lập "không xóa được bản cũ".
        val stuck = File(dir, "cloud_prefs.xml").also { it.mkdirs() }
        File(stuck, "x").writeText("x")
        File(dir, "cloud_prefs.xml.bak").writeText("dự phòng")

        assertFalse("không xóa được thì phải báo false để lần sau thử lại", StoragePolicy.deletePrefs(data, "cloud_prefs"))

        assertTrue(StoragePolicy.prefsExist(data, "cloud_prefs"))
        assertFalse("tệp xóa được vẫn phải được xóa", File(dir, "cloud_prefs.xml.bak").exists())
    }

    @Test
    fun deletingTwiceIsTheSameAsOnce() {
        val data = dataDir("data")
        File(prefsDir(data), "cloud_prefs.xml").writeText("a")
        assertTrue(StoragePolicy.deletePrefs(data, "cloud_prefs"))
        assertTrue(StoragePolicy.deletePrefs(data, "cloud_prefs"))
        assertFalse(StoragePolicy.prefsExist(data, "cloud_prefs"))
    }

    // ---- Chuyển ngược cho máy đang chạy 2.25.0/2.26.0, mô phỏng bằng thư mục tạm ----

    /**
     * Làm lại đúng những gì DeviceStorage làm với hai thư mục dữ liệu, để kiểm chứng QUYẾT ĐỊNH (planMove) cho ra kết quả đúng ở mọi tổ hợp. Việc sao chép
     * thật do Context.moveSharedPreferencesFrom của Android làm (copy rồi xóa bản gốc) nên ở đây dùng FileMigration.moveFiles thay thế.
     */
    private fun settle(oldData: File, newData: File, name: String) {
        when (StoragePolicy.planMove(StoragePolicy.prefsExist(oldData, name), StoragePolicy.prefsExist(newData, name))) {
            StoragePolicy.PrefsMove.NOTHING -> Unit
            StoragePolicy.PrefsMove.MOVE ->
                for (file in StoragePolicy.prefsFiles(oldData, name)) if (file.exists()) file.copyTo(File(prefsDir(newData), file.name)).also { file.delete() }
            StoragePolicy.PrefsMove.DISCARD_OLD -> StoragePolicy.deletePrefs(oldData, name)
        }
    }

    @Test
    fun anUpgradeFromTheDeviceProtectedVersionsMovesTheCloudSettingsBack() {
        val device = dataDir("user_de")
        val credential = dataDir("user")
        File(prefsDir(device), "cloud_prefs.xml").writeText("cài đặt của người dùng")

        settle(device, credential, "cloud_prefs")

        assertEquals("cài đặt của người dùng", File(prefsDir(credential), "cloud_prefs.xml").readText())
        assertFalse(StoragePolicy.prefsExist(device, "cloud_prefs"))
    }

    @Test
    fun settlingTwiceChangesNothing() {
        val device = dataDir("user_de")
        val credential = dataDir("user")
        File(prefsDir(device), "cloud_prefs.xml").writeText("cài đặt")
        settle(device, credential, "cloud_prefs")
        File(prefsDir(credential), "cloud_prefs.xml").writeText("cài đặt đã sửa sau đó")

        settle(device, credential, "cloud_prefs")

        assertEquals("cài đặt đã sửa sau đó", File(prefsDir(credential), "cloud_prefs.xml").readText())
    }

    @Test
    fun aHalfFinishedMoveNeverOverwritesTheNewerCopyInTheCredentialStorage() {
        val device = dataDir("user_de")
        val credential = dataDir("user")
        File(prefsDir(device), "plugin_prefs.xml").writeText("bản cũ chưa xóa được")
        File(prefsDir(credential), "plugin_prefs.xml").writeText("bản mới người dùng vừa ghi")

        settle(device, credential, "plugin_prefs")

        assertEquals("bản mới người dùng vừa ghi", File(prefsDir(credential), "plugin_prefs.xml").readText())
        assertFalse("bản cũ phải được dọn đi", StoragePolicy.prefsExist(device, "plugin_prefs"))
    }

    @Test
    fun aDeviceThatNeverHadTheStoreCreatesNothing() {
        val device = dataDir("user_de")
        val credential = dataDir("user")

        settle(device, credential, "cloud_prefs")

        assertFalse(StoragePolicy.prefsExist(device, "cloud_prefs"))
        assertFalse(StoragePolicy.prefsExist(credential, "cloud_prefs"))
    }

    @Test
    fun theBackupFileTravelsWithTheMainFile() {
        val device = dataDir("user_de")
        val credential = dataDir("user")
        File(prefsDir(device), "cloud_prefs.xml").writeText("chính")
        File(prefsDir(device), "cloud_prefs.xml.bak").writeText("dự phòng")

        settle(device, credential, "cloud_prefs")

        assertEquals("chính", File(prefsDir(credential), "cloud_prefs.xml").readText())
        assertEquals("dự phòng", File(prefsDir(credential), "cloud_prefs.xml.bak").readText())
    }
}
