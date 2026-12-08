package vn.edu.actvn.kstudy.api.crypto

import org.springframework.stereotype.Component
import vn.edu.actvn.kstudy.api.config.AppProperties
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// Mã hóa dữ liệu nhạy cảm bằng AES-256-GCM.
// GCM vừa giữ bí mật vừa xác thực: sửa dù chỉ 1 bit trong ciphertext thì giải mã sẽ báo lỗi.
// Định dạng lưu: "v1:" + base64(IV 12 byte || ciphertext || tag 16 byte). Tiền tố "v1" để sau này đổi khóa/thuật toán.
@Component
class CryptoService(props: AppProperties) {
    private val aesKey = SecretKeySpec(Keys.decode32(props.crypto.aesKey, "app.crypto.aes-key"), "AES")
    private val indexKey = Keys.decode32(props.crypto.hmacKey, "app.crypto.hmac-key")
    private val random = SecureRandom()

    fun encrypt(plaintext: String): String {
        // IV ngẫu nhiên cho mỗi lần mã hóa. Dùng lại IV với cùng khóa là phá vỡ hoàn toàn GCM.
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, aesKey, GCMParameterSpec(TAG_BITS, iv))
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return PREFIX + Base64.getEncoder().encodeToString(iv + ciphertext)
    }

    fun decrypt(stored: String): String {
        require(stored.startsWith(PREFIX)) { "Dữ liệu mã hóa không đúng định dạng" }
        val bytes = Base64.getDecoder().decode(stored.removePrefix(PREFIX))
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, aesKey, GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
        return String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8)
    }

    // Như decrypt nhưng làm việc trên byte[] ASCII ("v1:" + base64) và trả byte[] bản rõ, KHÔNG đi qua String: tệp minh chứng vài MB
    // mà đi qua String thì mỗi lần đổi qua lại (byte -> String -> byte, bỏ tiền tố) là thêm một bản sao nguyên cả tệp trong RAM.
    // Cùng định dạng với decrypt/encrypt, tệp trên đĩa không đổi.
    fun decryptToBytes(stored: ByteArray): ByteArray {
        require(stored.size > PREFIX_BYTES.size && PREFIX_BYTES.indices.all { stored[it] == PREFIX_BYTES[it] }) { "Dữ liệu mã hóa không đúng định dạng" }
        val decoded = Base64.getDecoder().decode(ByteBuffer.wrap(stored, PREFIX_BYTES.size, stored.size - PREFIX_BYTES.size))
        require(decoded.hasArray() && decoded.arrayOffset() == 0 && decoded.limit() > IV_BYTES) { "Dữ liệu mã hóa không đúng định dạng" }
        val bytes = decoded.array()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, aesKey, GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
        return cipher.doFinal(bytes, IV_BYTES, decoded.limit() - IV_BYTES)
    }

    // Blind index: HMAC của giá trị đã chuẩn hóa. Cho phép tìm "email này đã có chưa" mà không phải
    // giải mã cả bảng; không có khóa thì không đoán ngược được email từ giá trị này.
    fun blindIndex(value: String): String = Hashing.hmacSha256Hex(indexKey, value.trim().lowercase())

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        const val PREFIX = "v1:"
        val PREFIX_BYTES = PREFIX.toByteArray(Charsets.US_ASCII)
    }
}
