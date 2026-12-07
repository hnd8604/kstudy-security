package vn.edu.actvn.kstudy.api.user.dto

import jakarta.validation.Valid
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import vn.edu.actvn.kstudy.api.common.TextPatterns
import vn.edu.actvn.kstudy.api.user.Gender
import vn.edu.actvn.kstudy.api.user.Role
import vn.edu.actvn.kstudy.api.user.User
import java.time.Instant
import java.time.LocalDate

data class UserResponse(
    val id: Long,
    val username: String,
    val role: Role,
    val fullName: String,
    val studentCode: String?,
    val email: String?,
    val phone: String?,
    val mustChangePassword: Boolean,
    val enabled: Boolean,
    // Hồ sơ mở rộng (bước 15): null khi chưa có
    val gender: Gender? = null,
    val dateOfBirth: LocalDate? = null,
    val address: String? = null,
    val major: String? = null,
    val className: String? = null,
    val department: String? = null,
    val degree: String? = null,
    val subject: String? = null,
    // Bước 16: hạn dùng của mật khẩu tạm. CHỈ có giá trị ở /api/admin/users* (forAdmin); /api/me và phản hồi đăng nhập luôn null (người dùng không cần, và tránh lộ lịch cấp mật khẩu)
    val temporaryPasswordExpiresAt: Instant? = null,
) {
    companion object {
        fun forAdmin(user: User) = from(user).copy(temporaryPasswordExpiresAt = user.tempPasswordExpiresAt)

        fun from(user: User) = UserResponse(
            id = user.id!!,
            username = user.username,
            role = user.role,
            fullName = user.fullName,
            studentCode = user.studentCode,
            email = user.email,
            phone = user.phone,
            mustChangePassword = user.mustChangePassword,
            enabled = user.enabled,
            gender = user.gender,
            dateOfBirth = user.dateOfBirth,
            address = user.address,
            major = user.major,
            className = user.className,
            department = user.department,
            degree = user.degree,
            subject = user.subject,
        )
    }
}

// Người dùng chỉ sửa được đúng các trường này. Không có role, enabled... nên không thể tự nâng quyền
// bằng cách gửi thêm "role":"ADMIN" (lỗi mass assignment).
data class UpdateProfileRequest(
    @field:NotBlank @field:Size(max = 100)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val fullName: String,

    // @Email của Hibernate Validator chấp nhận cả ký tự vô hình (U+200B...): chặn thêm bằng SINGLE_LINE (email dùng làm khóa tra cứu
    // blind index, hai email trông giống hệt nhưng khác byte là hai tài khoản khác nhau)
    @field:Email(message = "Email không đúng định dạng") @field:Size(max = 254)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val email: String? = null,

    @field:Pattern(regexp = "^\\+?[0-9]{9,15}$", message = "Số điện thoại không hợp lệ")
    val phone: String? = null,

    // Bước 15. PUT: trường bỏ trống = xóa giá trị. Các trường học vụ (major, className, department, degree, subject, studentCode) KHÔNG nhận ở đây:
    // chỉ admin sửa (PUT /api/admin/users/{id}); trường lạ trong JSON bị bỏ qua.
    val gender: Gender? = null,
    @field:BirthDate
    val dateOfBirth: LocalDate? = null,
    @field:Size(max = 200)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val address: String? = null,
)

// Trường chuỗi một dòng ≤ 100 ký tự của hồ sơ học vụ
private const val ACADEMIC_MAX = 100

data class CreateUserRequest(
    @field:NotBlank
    @field:Pattern(regexp = "^[a-z0-9._]{3,50}$", message = "3–50 ký tự: chữ thường, số, dấu chấm, gạch dưới")
    val username: String,

    @field:NotNull
    val role: Role,

    @field:NotBlank @field:Size(max = 100)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val fullName: String,

    @field:Pattern(regexp = "^[A-Za-z0-9]{1,20}$", message = "Mã sinh viên chỉ gồm chữ và số")
    val studentCode: String? = null,

    @field:Email @field:Size(max = 254)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val email: String? = null,

    @field:Pattern(regexp = "^\\+?[0-9]{9,15}$")
    val phone: String? = null,

    val gender: Gender? = null,
    @field:BirthDate
    val dateOfBirth: LocalDate? = null,
    @field:Size(max = 200)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val address: String? = null,
    @field:Size(max = ACADEMIC_MAX)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val major: String? = null,
    @field:Size(max = ACADEMIC_MAX)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val className: String? = null,
    @field:Size(max = ACADEMIC_MAX)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val department: String? = null,
    @field:Size(max = ACADEMIC_MAX)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val degree: String? = null,
    @field:Size(max = ACADEMIC_MAX)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val subject: String? = null,
)

// PUT /api/admin/users/{id}: admin sửa hồ sơ người khác (không đổi username, role, mật khẩu). Thay thế toàn bộ: trường tùy chọn bỏ trống = xóa giá trị.
data class AdminUpdateUserRequest(
    @field:NotBlank @field:Size(max = 100)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val fullName: String,
    // Chỉ STUDENT (bắt buộc với sinh viên; tài khoản khác phải để trống)
    @field:Pattern(regexp = "^[A-Za-z0-9]{1,20}$", message = "Mã sinh viên chỉ gồm chữ và số")
    val studentCode: String? = null,
    @field:Email @field:Size(max = 254)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val email: String? = null,
    @field:Pattern(regexp = "^\\+?[0-9]{9,15}$", message = "Số điện thoại không hợp lệ")
    val phone: String? = null,
    val gender: Gender? = null,
    @field:BirthDate
    val dateOfBirth: LocalDate? = null,
    @field:Size(max = 200)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val address: String? = null,
    @field:Size(max = ACADEMIC_MAX)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val major: String? = null,
    @field:Size(max = ACADEMIC_MAX)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val className: String? = null,
    @field:Size(max = ACADEMIC_MAX)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val department: String? = null,
    @field:Size(max = ACADEMIC_MAX)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val degree: String? = null,
    @field:Size(max = ACADEMIC_MAX)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val subject: String? = null,
)

// Một dòng của POST /api/admin/users/import (luôn tạo tài khoản STUDENT)
data class ImportStudentRow(
    @field:NotBlank
    @field:Pattern(regexp = "^[a-z0-9._]{3,50}$", message = "3–50 ký tự: chữ thường, số, dấu chấm, gạch dưới")
    val username: String,
    @field:NotBlank @field:Size(max = 100)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val fullName: String,
    @field:NotBlank
    @field:Pattern(regexp = "^[A-Za-z0-9]{1,20}$", message = "Mã sinh viên chỉ gồm chữ và số")
    val studentCode: String,
    @field:Email @field:Size(max = 254)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val email: String? = null,
    @field:Pattern(regexp = "^\\+?[0-9]{9,15}$", message = "Số điện thoại không hợp lệ")
    val phone: String? = null,
    val gender: Gender? = null,
    @field:BirthDate
    val dateOfBirth: LocalDate? = null,
    @field:Size(max = 200)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val address: String? = null,
    @field:Size(max = ACADEMIC_MAX)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val major: String? = null,
    @field:Size(max = ACADEMIC_MAX)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val className: String? = null,
)

// Quá 200 dòng: 400 IMPORT_TOO_LARGE (UserImportService kiểm tra, không dùng @Size để có mã lỗi riêng). `classId` tùy chọn: thêm luôn vào lớp.
data class ImportUsersRequest(
    @field:NotEmpty @field:Valid
    val students: List<ImportStudentRow>,
    val classId: Long? = null,
)

data class ImportUsersResponse(val created: List<CreatedUserResponse>)

// Mật khẩu tạm chỉ hiện đúng một lần trong phản hồi này, server không lưu bản rõ
data class CreatedUserResponse(val user: UserResponse, val temporaryPassword: String)

data class TemporaryPasswordResponse(val temporaryPassword: String)

data class SetEnabledRequest(@field:NotNull val enabled: Boolean)
