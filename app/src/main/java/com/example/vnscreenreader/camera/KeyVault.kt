package com.example.vnscreenreader.camera

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.example.vnscreenreader.core.Diag
import com.example.vnscreenreader.vision.SecretEnvelope
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Mã hóa khóa API bằng khóa AES-256-GCM nằm trong Android Keystore: khóa mã hóa không rời chip bảo mật/TEE nên ứng dụng (và ai đọc được tệp
 * dữ liệu) không lấy được nội dung khóa API từ bản mã trong SharedPreferences. Gỡ ứng dụng thì khóa Keystore bị xóa theo.
 * Bản mã gắn với một "ngữ cảnh" (nhà cung cấp) qua AAD: không tráo được bản mã của nhà này sang nhà kia.
 * Mọi hàm chặn luồng (Keystore có thể mất hàng trăm ms lần đầu): gọi từ luồng nền. KHÔNG bao giờ ghi nội dung hay độ dài khóa vào nhật ký.
 */
internal object KeyVault {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "vnsr_cloud_key_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private fun aad(context: String): ByteArray = "vnsr.cloud:$context".toByteArray(Charsets.UTF_8)

    /** Xóa khóa Keystore hỏng (hiếm: sau khôi phục máy hay lỗi chip). Mọi bản mã cũ trở nên vô dụng, người dùng dán lại khóa API. */
    private fun deleteKey() {
        try {
            KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.deleteEntry(ALIAS)
        } catch (e: Exception) {
            Diag.log("CLOUD") { "keystore delete failed: ${e.javaClass.simpleName}" }
        }
    }

    private fun encryptOnce(plain: ByteArray, context: String): String? = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        cipher.updateAAD(aad(context))
        SecretEnvelope.encode(cipher.iv, cipher.doFinal(plain))
    } catch (e: Exception) {
        Diag.log("CLOUD") { "encrypt failed: ${e.javaClass.simpleName}" }
        null
    }

    /** Bản mã (`v1:<iv>:<bản mã>`) của [plain], hoặc null nếu Keystore không dùng được trên máy này. */
    @Synchronized
    fun encrypt(plain: String, context: String): String? {
        val bytes = plain.toByteArray(Charsets.UTF_8)
        return try {
            encryptOnce(bytes, context) ?: run {
                deleteKey()
                encryptOnce(bytes, context)
            }
        } finally {
            bytes.fill(0)
        }
    }

    /** Giải mã [blob]; null nếu thiếu, hỏng, sai ngữ cảnh hay khóa Keystore đã mất. */
    @Synchronized
    fun decrypt(blob: String?, context: String): String? {
        val (iv, cipherText) = SecretEnvelope.decode(blob) ?: return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(aad(context))
            val plain = cipher.doFinal(cipherText)
            try {
                String(plain, Charsets.UTF_8)
            } finally {
                plain.fill(0)
            }
        } catch (e: Exception) {
            Diag.log("CLOUD") { "decrypt failed: ${e.javaClass.simpleName}" }
            null
        }
    }
}
