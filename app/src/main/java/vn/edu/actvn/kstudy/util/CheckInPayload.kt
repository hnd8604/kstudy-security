package vn.edu.actvn.kstudy.util

import java.util.Locale

// Dựng nội dung yêu cầu điểm danh gửi lên server. signedMessage() PHẢI giống hệt từng ký tự
// CheckInRequest.signedMessage() ở backend, nếu không server trả BAD_SIGNATURE.
object CheckInPayload {

    sealed interface Code {
        data class Qr(val token: String) : Code
        data class Pin(val pin: String) : Code
    }

    private const val QR_PREFIX = "KS1."
    private val PIN = Regex("^[A-Za-z0-9]{6}$")
    private val QR = Regex("^KS1\\.[0-9]{1,19}\\.[0-9]{1,19}\\.[A-Za-z0-9_-]{1,100}$")

    // Nội dung quét được hoặc gõ tay: mã QR của server, mã PIN 6 ký tự, hoặc không hợp lệ (null)
    fun classify(raw: String): Code? {
        val text = raw.trim()
        return when {
            text.startsWith(QR_PREFIX) -> if (QR.matches(text)) Code.Qr(text) else null
            PIN.matches(text) -> Code.Pin(text.uppercase(Locale.ROOT))
            else -> null
        }
    }

    fun signedMessage(qrToken: String?, pin: String?, latitude: Double?, longitude: Double?, timestamp: Long): String =
        listOf(
            "KSTUDY-CHECKIN-V1",
            qrToken.orEmpty(),
            pin?.uppercase(Locale.ROOT).orEmpty(),
            latitude?.let { String.format(Locale.ROOT, "%.7f", it) }.orEmpty(),
            longitude?.let { String.format(Locale.ROOT, "%.7f", it) }.orEmpty(),
            timestamp.toString(),
        ).joinToString("\n")
}
