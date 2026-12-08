package vn.edu.actvn.kstudy.api.device

import java.security.KeyFactory
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

// Device binding bằng chữ ký số:
//  1. Lần đầu đăng nhập, app tạo cặp khóa EC P-256 trong Android Keystore. Khóa riêng không bao giờ rời
//     khỏi chip bảo mật của máy (không đọc ra được, không sao chép sang máy khác được).
//  2. App gửi khóa công khai lên server (định dạng X.509 SubjectPublicKeyInfo, base64).
//  3. Mỗi lần điểm danh, app ký nội dung yêu cầu bằng khóa riêng (SHA256withECDSA); server kiểm bằng khóa công khai.
// Đưa mật khẩu cho bạn đăng nhập trên máy khác cũng không điểm danh hộ được, vì máy đó không có khóa riêng.
object DeviceKeys {
    fun parsePublicKey(base64: String): ECPublicKey? = try {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(base64)))
        (key as? ECPublicKey)?.takeIf { it.params.curve.field.fieldSize == 256 }
    } catch (e: Exception) {
        null
    }

    // Dạng chuẩn để lưu và so sánh: base64 chuẩn (có đệm) của SubjectPublicKeyInfo đã giải mã lại; null nếu không phải EC P-256
    fun canonical(base64: String): String? = parsePublicKey(base64)?.let { Base64.getEncoder().encodeToString(it.encoded) }

    fun verify(publicKeyBase64: String, message: String, signatureBase64: String): Boolean = try {
        val key = parsePublicKey(publicKeyBase64) ?: return false
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(key)
            update(message.toByteArray(Charsets.UTF_8))
            verify(Base64.getDecoder().decode(signatureBase64))
        }
    } catch (e: Exception) {
        false // chữ ký sai định dạng cũng coi như chữ ký sai
    }
}
