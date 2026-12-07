package vn.edu.actvn.kstudy.api.classroom.dto

import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.constraints.DecimalMax
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.Digits
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import vn.edu.actvn.kstudy.api.common.TextPatterns
import vn.edu.actvn.kstudy.api.attendance.AttendanceStatus
import vn.edu.actvn.kstudy.api.attendance.CheckInMethod
import vn.edu.actvn.kstudy.api.attendance.dto.SessionResponse
import vn.edu.actvn.kstudy.api.user.User
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

// Dùng chung cho tạo (POST) và sửa (PUT) lớp. startDate/endDate cùng có hoặc cùng không và startDate <= endDate: ClassService kiểm tra (400 VALIDATION_FAILED, fields.endDate)
data class CreateClassRequest(
    @field:NotBlank @field:Size(max = 100)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val name: String,
    @field:NotBlank @field:Size(max = 20)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val academicYear: String,
    @field:Size(max = 50)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val room: String? = null,
    @field:NotNull
    val teacherId: Long,
    // Văn bản tự do, ví dụ "Thứ 2, Thứ 5 (07:30-09:00)"
    @field:NotBlank @field:Size(max = 100)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val schedule: String,
    val startDate: LocalDate? = null,
    val endDate: LocalDate? = null,
)

data class UpdateAbsencePenaltyRequest(
    // 0-10, tối đa 2 chữ số thập phân (cột NUMERIC(4,2))
    @field:NotNull @field:DecimalMin("0") @field:DecimalMax("10") @field:Digits(integer = 2, fraction = 2)
    val absencePenalty: BigDecimal?,
)

data class AddMembersRequest(
    @field:NotEmpty @field:Size(max = 200)
    val studentIds: List<Long>,
)

data class ClassResponse(
    val id: Long,
    val name: String,
    val academicYear: String,
    val room: String?,
    val teacherId: Long,
    val teacherName: String?,
    val studentCount: Long,
    val schedule: String?,
    val startDate: LocalDate?,
    val endDate: LocalDate?,
    val absencePenalty: BigDecimal,
)

data class StudentSummary(
    val id: Long,
    val username: String,
    val fullName: String,
    val studentCode: String?,
) {
    companion object {
        fun from(user: User) = StudentSummary(user.id!!, user.username, user.fullName, user.studentCode)
    }
}

// Bản ghi điểm danh trả cho app tự tính thống kê/xuất Excel. KHÔNG có tọa độ, khoảng cách, thiết bị.
data class AttendanceRecordItem(
    val sessionId: Long,
    val studentId: Long,
    val status: AttendanceStatus,
    val method: CheckInMethod,
    val checkedInAt: Instant?,
)

// GET /api/classes/{classId}/attendance. Sinh viên chỉ nhận chính mình trong `students` và `records`.
data class ClassAttendanceResponse(
    @get:JsonProperty("class") val classInfo: ClassResponse,
    val students: List<StudentSummary>,
    val sessions: List<SessionResponse>,
    val records: List<AttendanceRecordItem>,
)
