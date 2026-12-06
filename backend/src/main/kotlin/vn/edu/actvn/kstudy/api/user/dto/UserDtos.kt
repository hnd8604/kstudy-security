package vn.edu.actvn.kstudy.api.user.dto

import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import vn.edu.actvn.kstudy.api.common.TextPatterns
import vn.edu.actvn.kstudy.api.user.Role
import vn.edu.actvn.kstudy.api.user.User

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
) {
    companion object {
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
)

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
)

// Mật khẩu tạm chỉ hiện đúng một lần trong phản hồi này, server không lưu bản rõ
data class CreatedUserResponse(val user: UserResponse, val temporaryPassword: String)

data class TemporaryPasswordResponse(val temporaryPassword: String)

data class SetEnabledRequest(@field:NotNull val enabled: Boolean)
