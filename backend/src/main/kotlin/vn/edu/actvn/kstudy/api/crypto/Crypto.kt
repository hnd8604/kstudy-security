package vn.edu.actvn.kstudy.api.crypto

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.HexFormat
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object Keys {
    // Khóa 256 bit dạng base64, tạo bằng: openssl rand -base64 32
    fun decode32(base64: String, name: String): ByteArray {
        val bytes = try {
            Base64.getDecoder().decode(base64.trim())
        } catch (e: IllegalArgumentException) {
            throw IllegalStateException("$name phải là chuỗi base64 (tạo bằng: openssl rand -base64 32)")
        }
        check(bytes.size == 32) { "$name phải dài đúng 32 byte, hiện là ${bytes.size} (tạo bằng: openssl rand -base64 32)" }
        return bytes
    }
}

object Hashing {
    private val hex = HexFormat.of()

    fun sha256Hex(value: String): String =
        hex.formatHex(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)))

    fun hmacSha256(key: ByteArray, data: String): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data.toByteArray(Charsets.UTF_8))
        }

    fun hmacSha256Hex(key: ByteArray, data: String): String = hex.formatHex(hmacSha256(key, data))

    // So sánh trong thời gian hằng: không để lộ "đúng được bao nhiêu ký tự đầu" qua thời gian phản hồi
    fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
}

object Randoms {
    private val random = SecureRandom()
    private const val PASSWORD_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"

    fun tokenBase64Url(bytes: Int = 32): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(bytes).also(random::nextBytes))

    // Mật khẩu tạm do admin cấp: luôn có cả chữ và số, bỏ các ký tự dễ nhầm (I, l, O, 0, 1)
    fun password(length: Int = 12): String {
        while (true) {
            val candidate = (1..length)
                .map { PASSWORD_ALPHABET[random.nextInt(PASSWORD_ALPHABET.length)] }
                .joinToString("")
            if (candidate.any(Char::isDigit) && candidate.any(Char::isLetter)) return candidate
        }
    }
}
