package vn.edu.actvn.kstudy.api.crypto

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import vn.edu.actvn.kstudy.api.config.AppProperties
import java.util.Base64

// R3: decryptToBytes giải mã thẳng byte[] -> byte[] (bớt bản sao trong RAM) nhưng PHẢI cùng định dạng và cùng kết quả với decrypt(String):
// tệp đã lưu trên đĩa trước đây vẫn đọc được. Thuần đơn vị, không cần Spring/Docker.
class CryptoServiceBytesTest {
    private val crypto = CryptoService(
        AppProperties(
            jwt = AppProperties.Jwt("unused"),
            crypto = AppProperties.Crypto(
                aesKey = "dGVzdC1hZXMta2V5LWZvci1nY20tMzItYnl0ZXMtISE=",
                hmacKey = "dGVzdC1obWFjLWtleS1ibGluZC1pbmRleC0zMmJ5dGU=",
            ),
            qr = AppProperties.Qr("unused"),
        )
    )

    @Test
    fun `decryptToBytes cho cung ket qua voi decrypt, voi moi kich thuoc ke ca rong va vai MB`() {
        listOf("", "a", "xin chào", "x".repeat(1000), "y".repeat(3 * 1024 * 1024 + 1)).forEach { plain ->
            val stored = crypto.encrypt(plain)
            val viaString = crypto.decrypt(stored)
            val viaBytes = crypto.decryptToBytes(stored.toByteArray(Charsets.US_ASCII))
            assertThat(String(viaBytes, Charsets.UTF_8)).describedAs("độ dài ${plain.length}").isEqualTo(viaString).isEqualTo(plain)
        }
    }

    @Test
    fun `tep luu theo cach cu (encode Base64 roi encrypt) doc duoc bang duong moi`() {
        val content = ByteArray(5000) { (it * 31).toByte() }
        val onDisk = crypto.encrypt(Base64.getEncoder().encodeToString(content)).toByteArray(Charsets.UTF_8)
        val plainBase64 = crypto.decryptToBytes(onDisk)
        assertThat(Base64.getDecoder().decode(plainBase64)).isEqualTo(content)
    }

    @Test
    fun `du lieu sai dinh dang, bi sua hoac thieu tien to deu bi tu choi`() {
        val stored = crypto.encrypt("noi dung bi mat")
        assertThatThrownBy { crypto.decryptToBytes("".toByteArray()) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { crypto.decryptToBytes("v1:".toByteArray()) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { crypto.decryptToBytes("v2:abcd".toByteArray()) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { crypto.decryptToBytes(stored.removePrefix("v1:").toByteArray()) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { crypto.decryptToBytes("v1:AAAA".toByteArray()) }.isInstanceOf(IllegalArgumentException::class.java) // ngắn hơn IV
        // Sửa một ký tự trong thân: thẻ xác thực GCM không khớp
        val tampered = stored.toCharArray().also { it[it.size - 6] = if (it[it.size - 6] == 'A') 'B' else 'A' }.concatToString()
        assertThatThrownBy { crypto.decryptToBytes(tampered.toByteArray()) }.isInstanceOf(java.security.GeneralSecurityException::class.java)
    }
}
