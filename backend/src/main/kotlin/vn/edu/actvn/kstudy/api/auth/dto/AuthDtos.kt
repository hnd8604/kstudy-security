package vn.edu.actvn.kstudy.api.auth.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import vn.edu.actvn.kstudy.api.common.TextPatterns
import vn.edu.actvn.kstudy.api.user.dto.UserResponse

data class LoginRequest(
    @field:NotBlank @field:Size(max = 50)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val username: String,
    @field:NotBlank @field:Size(max = 200)
    val password: String,
)

data class RefreshRequest(
    @field:NotBlank @field:Size(max = 100)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val refreshToken: String,
)

// Tự đăng ký luôn tạo tài khoản SINH VIÊN: request không có trường role, client không thể tự chọn vai trò
data class RegisterRequest(
    @field:NotBlank
    @field:Pattern(regexp = "^[a-z0-9._]{3,50}$", message = "3–50 ký tự: chữ thường, số, dấu chấm, gạch dưới")
    val username: String,
    @field:NotBlank @field:Size(max = 200)
    val password: String,
    @field:NotBlank @field:Size(max = 100)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val fullName: String,
    @field:NotBlank
    @field:Pattern(regexp = "^[A-Za-z0-9]{1,20}$", message = "Mã sinh viên chỉ gồm chữ và số")
    val studentCode: String,
)

data class ChangePasswordRequest(
    @field:NotBlank @field:Size(max = 200)
    val currentPassword: String,
    @field:NotBlank @field:Size(max = 200)
    val newPassword: String,
)

data class TokenResponse(
    val accessToken: String,
    val refreshToken: String,
    val tokenType: String,
    val expiresIn: Long,
    val user: UserResponse,
)
