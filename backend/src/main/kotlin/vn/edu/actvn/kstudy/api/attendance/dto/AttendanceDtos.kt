package vn.edu.actvn.kstudy.api.attendance.dto

import jakarta.validation.constraints.DecimalMax
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.PositiveOrZero
import jakarta.validation.constraints.Size
import vn.edu.actvn.kstudy.api.attendance.AttendanceSession
import vn.edu.actvn.kstudy.api.attendance.AttendanceStatus
import vn.edu.actvn.kstudy.api.attendance.CheckInMethod
import vn.edu.actvn.kstudy.api.common.TextPatterns
import java.time.Instant
import java.util.Locale

data class OpenSessionRequest(
    @field:Min(1) @field:Max(180)
    val durationMinutes: Int = 15,
    @field:Min(0) @field:Max(60)
    val lateAfterMinutes: Int = 10,
    val requireLocation: Boolean = true,
    @field:DecimalMin("-90") @field:DecimalMax("90")
    val latitude: Double? = null,
    @field:DecimalMin("-180") @field:DecimalMax("180")
    val longitude: Double? = null,
    @field:Min(20) @field:Max(1000)
    val radiusMeters: Int = 100,
)

data class SessionResponse(
    val id: Long,
    val classId: Long,
    val openedAt: Instant,
    val expiresAt: Instant,
    val closedAt: Instant?,
    val lateAfterMinutes: Int,
    val requireLocation: Boolean,
    val radiusMeters: Int,
    val active: Boolean,
) {
    companion object {
        fun from(s: AttendanceSession, now: Instant) = SessionResponse(
            s.id!!, s.classId, s.openedAt, s.expiresAt, s.closedAt, s.lateAfterMinutes, s.requireLocation, s.radiusMeters, s.isActive(now),
        )
    }
}

// Mã hiển thị trên máy giảng viên. App giảng viên gọi lại API khi validForSeconds về 0.
data class SessionCodeResponse(val qrToken: String, val pin: String, val validForSeconds: Long, val stepSeconds: Long)

data class StudentAttendance(
    val studentId: Long,
    val username: String,
    val fullName: String,
    val studentCode: String?,
    val status: AttendanceStatus?,   // null: chưa điểm danh
    val method: CheckInMethod?,
    val checkedInAt: Instant?,
    val distanceMeters: Int?,
)

data class AdjustRecordRequest(
    @field:NotNull
    val status: AttendanceStatus,
    // Bắt buộc ghi lý do: lưu vào audit log cùng giá trị cũ/mới
    @field:NotBlank @field:Size(min = 3, max = 500)
    @field:Pattern(regexp = TextPatterns.MULTI_LINE, message = TextPatterns.MULTI_LINE_MESSAGE)
    val reason: String,
)

/**
 * Yêu cầu điểm danh của sinh viên. Gửi đúng một trong hai: qrToken (quét QR) hoặc pin (gõ tay).
 *
 * signature = base64( SHA256withECDSA( khóa riêng trong Android Keystore, signedMessage() ) )
 *
 * App Android phải tạo signedMessage() giống hệt từng ký tự, ví dụ:
 *   KSTUDY-CHECKIN-V1\n<qrToken hoặc rỗng>\n<PIN viết hoa hoặc rỗng>\n21.0285110\n105.8048170\n1733300000000
 * (vĩ độ/kinh độ làm tròn 7 chữ số thập phân, dấu chấm thập phân; thiếu vị trí thì để chuỗi rỗng)
 */
data class CheckInRequest(
    @field:Size(max = 200)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val qrToken: String? = null,
    @field:Pattern(regexp = "^[A-Za-z0-9]{6}$", message = "Mã PIN gồm 6 ký tự")
    val pin: String? = null,
    @field:DecimalMin("-90") @field:DecimalMax("90")
    val latitude: Double? = null,
    @field:DecimalMin("-180") @field:DecimalMax("180")
    val longitude: Double? = null,
    @field:PositiveOrZero
    val accuracyMeters: Double? = null,
    // Các cờ do app tự phát hiện. App đã bị can thiệp thì có thể nói dối, nên đây chỉ là lớp phòng thủ phụ
    // (xem IntegrityPolicy).
    val mockLocation: Boolean = false,
    val rooted: Boolean = false,
    val emulator: Boolean = false,
    // Máy bật Tùy chọn nhà phát triển / gỡ lỗi USB. Chỉ chặn khi bật app.security.reject-developer-options
    val developerOptions: Boolean = false,
    @field:Size(max = 10_000)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val integrityToken: String? = null,
    @field:NotNull
    val timestamp: Long?,
    @field:NotBlank @field:Size(max = 200)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val signature: String,
) {
    fun signedMessage(): String = listOf(
        "KSTUDY-CHECKIN-V1",
        qrToken.orEmpty(),
        pin?.uppercase().orEmpty(),
        latitude?.let { String.format(Locale.ROOT, "%.7f", it) }.orEmpty(),
        longitude?.let { String.format(Locale.ROOT, "%.7f", it) }.orEmpty(),
        timestamp.toString(),
    ).joinToString("\n")
}

data class CheckInResponse(
    val sessionId: Long,
    val classId: Long,
    val status: AttendanceStatus,
    val checkedInAt: Instant,
)

data class HistoryItem(
    val sessionId: Long,
    val classId: Long,
    val className: String,
    val sessionOpenedAt: Instant,
    val status: AttendanceStatus,
    val method: CheckInMethod,
    val checkedInAt: Instant?,
)
