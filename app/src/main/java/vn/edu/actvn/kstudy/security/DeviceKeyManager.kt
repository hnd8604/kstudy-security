package vn.edu.actvn.kstudy.security

import android.content.pm.PackageManager
import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.util.Base64
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

// Device Binding: cặp khóa EC P-256 sinh trong Android Keystore (StrongBox nếu máy có).
// Khóa riêng không bao giờ rời chip bảo mật của máy, không sao chép sang máy khác được:
// đưa mật khẩu cho bạn đăng nhập trên máy khác cũng không ký được yêu cầu điểm danh.
class DeviceKeyManager(private val context: Context) {

    // Khóa công khai X.509 SubjectPublicKeyInfo, base64 (định dạng server cần)
    fun publicKeyBase64(): String {
        ensureKey()
        val cert = keyStore().getCertificate(ALIAS)
        return Base64.encodeToString(cert.publicKey.encoded, Base64.NO_WRAP)
    }

    // Dấu vân tay ngắn của khóa công khai, để nhớ khóa nào đã đăng ký với server
    fun fingerprint(): String =
        MessageDigest.getInstance("SHA-256").digest(publicKeyBase64().toByteArray())
            .take(8).joinToString("") { "%02x".format(it) }

    // Chữ ký SHA256withECDSA (DER), base64
    fun sign(message: String): String {
        ensureKey()
        val privateKey = keyStore().getKey(ALIAS, null) as PrivateKey
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey)
            update(message.toByteArray(Charsets.UTF_8))
            sign()
        }
        return Base64.encodeToString(signature, Base64.NO_WRAP)
    }

    private fun keyStore() = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    @Synchronized
    private fun ensureKey() {
        if (keyStore().containsAlias(ALIAS)) return
        val useStrongBox = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        try {
            generate(strongBox = useStrongBox)
        } catch (e: StrongBoxUnavailableException) {
            generate(strongBox = false)
        }
    }

    private fun generate(strongBox: Boolean) {
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .apply { if (strongBox) setIsStrongBoxBacked(true) }
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE).apply { initialize(spec) }.generateKeyPair()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val ALIAS = "kstudy_device_key"
    }
}
