package vn.edu.actvn.kstudy.api.attendance

import org.springframework.stereotype.Service
import vn.edu.actvn.kstudy.api.attendance.dto.SessionCodeResponse
import vn.edu.actvn.kstudy.api.common.ApiException
import vn.edu.actvn.kstudy.api.config.AppProperties
import vn.edu.actvn.kstudy.api.crypto.Hashing
import vn.edu.actvn.kstudy.api.crypto.Keys
import java.time.Clock
import java.util.Base64

// Mã QR động và mã PIN, ký bằng HMAC-SHA256 với khóa CHỈ NẰM TRÊN SERVER.
//
//   qrToken = "KS1.<sessionId>.<window>.<HMAC(key, "qr|sessionId|window")>"
//   pin     = 6 ký tự rút ra từ HMAC(key, "pin|sessionId|window")
//   window  = epochSecond / stepSeconds   (đổi mỗi 15 giây)
//
// - Không làm giả được: sửa sessionId/window thì chữ ký sai; không có khóa thì không tự tính được mã
//   (khác với bản cũ trên Firestore, nơi sinh viên đọc được khóa của phiên).
// - Thời hạn ngắn: chỉ chấp nhận cửa sổ hiện tại và `graceSteps` cửa sổ trước đó (tối đa khoảng 30 giây).
//   Chụp ảnh QR gửi bạn ở nhà thì khi bạn quét, mã đã hết hạn.
// - Dùng một lần: một mã được cả lớp quét chung, nhưng ràng buộc UNIQUE(session_id, student_id) bảo đảm
//   mỗi sinh viên chỉ điểm danh được một lần. Kết hợp với chữ ký thiết bị (device binding), không ai điểm danh hộ được.
@Service
class QrCodeService(props: AppProperties, private val clock: Clock) {
    private val key = Keys.decode32(props.qr.secret, "app.qr.secret")
    private val stepSeconds = props.qr.stepSeconds
    private val graceSteps = props.qr.graceSteps

    fun current(sessionId: Long): SessionCodeResponse {
        val nowSeconds = clock.instant().epochSecond
        val window = nowSeconds / stepSeconds
        return SessionCodeResponse(
            qrToken = qrToken(sessionId, window),
            pin = pin(sessionId, window),
            validForSeconds = stepSeconds - nowSeconds % stepSeconds,
            stepSeconds = stepSeconds,
        )
    }

    // Trả về sessionId nếu mã QR đúng chữ ký và còn hạn
    fun verifyQr(token: String): Long {
        val parts = token.split('.')
        if (parts.size != 4 || parts[0] != PREFIX) throw invalidQr()
        val sessionId = parts[1].toLongOrNull() ?: throw invalidQr()
        val window = parts[2].toLongOrNull() ?: throw invalidQr()

        // Kiểm tra chữ ký TRƯỚC, rồi mới tin các giá trị bên trong
        if (!Hashing.constantTimeEquals(sign(sessionId, window), parts[3])) throw invalidQr()
        if (window !in acceptedWindows()) throw ApiException.badRequest("QR_EXPIRED", "Mã QR đã hết hạn, hãy quét mã mới")
        return sessionId
    }

    fun pinMatches(sessionId: Long, pin: String): Boolean {
        val entered = pin.uppercase()
        return acceptedWindows().any { Hashing.constantTimeEquals(pin(sessionId, it), entered) }
    }

    private fun acceptedWindows(): LongRange {
        val current = clock.instant().epochSecond / stepSeconds
        return (current - graceSteps)..current
    }

    private fun qrToken(sessionId: Long, window: Long) = "$PREFIX.$sessionId.$window.${sign(sessionId, window)}"

    private fun sign(sessionId: Long, window: Long): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(Hashing.hmacSha256(key, "qr|$sessionId|$window"))

    // Mỗi byte lấy 5 bit thấp → 1 trong 32 ký tự (256 chia hết cho 32 nên phân bố đều)
    private fun pin(sessionId: Long, window: Long): String =
        Hashing.hmacSha256(key, "pin|$sessionId|$window").take(PIN_LENGTH)
            .map { PIN_ALPHABET[it.toInt() and 0x1f] }
            .joinToString("")

    private fun invalidQr() = ApiException.badRequest("INVALID_QR", "Mã QR không hợp lệ")

    private companion object {
        const val PREFIX = "KS1"
        const val PIN_LENGTH = 6
        // Bỏ I, O, 0, 1 vì dễ nhầm khi gõ tay
        const val PIN_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    }
}
