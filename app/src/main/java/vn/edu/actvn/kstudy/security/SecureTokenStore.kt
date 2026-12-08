package vn.edu.actvn.kstudy.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import vn.edu.actvn.kstudy.data.remote.TokenStore
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// Lưu refresh token (và hồ sơ người dùng do server trả) đã mã hóa AES-256-GCM.
// Khóa AES sinh và nằm trong Android Keystore (phần cứng nếu máy hỗ trợ), không đọc ra được:
// sao chép tệp SharedPreferences sang máy khác hoặc đọc qua backup cũng chỉ thấy bản mã.
class SecureTokenStore(context: Context) : TokenStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun refreshToken(): String? = read(KEY_REFRESH)
    override fun saveRefreshToken(token: String) = write(KEY_REFRESH, token)

    fun userJson(): String? = read(KEY_USER)
    fun saveUserJson(json: String) = write(KEY_USER, json)

    override fun clear() {
        prefs.edit().clear().commit()
    }

    @Synchronized
    private fun write(name: String, value: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        // IV 12 byte do Keystore tự sinh ngẫu nhiên cho mỗi lần mã hóa; lưu kèm trước bản mã
        val blob = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(name, Base64.encodeToString(blob, Base64.NO_WRAP)).commit()
    }

    @Synchronized
    private fun read(name: String): String? {
        val stored = prefs.getString(name, null) ?: return null
        return try {
            val blob = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, blob, 0, IV_BYTES))
            }
            String(cipher.doFinal(blob, IV_BYTES, blob.size - IV_BYTES), Charsets.UTF_8)
        } catch (e: Exception) {
            // Bản mã bị sửa (GCM báo lỗi) hoặc khóa đã mất: coi như chưa đăng nhập
            clear()
            null
        }
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).apply {
            init(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .build()
            )
        }.generateKey()
    }

    companion object {
        // Tên tệp cũng được loại khỏi backup (res/xml/backup_rules.xml, data_extraction_rules.xml)
        const val PREFS = "kstudy_secure"
        private const val KEY_REFRESH = "rt"
        private const val KEY_USER = "user"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "kstudy_token_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
    }
}
