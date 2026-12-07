package vn.edu.actvn.kstudy.api.common

import org.springframework.http.HttpStatus

// Lỗi nghiệp vụ trả về cho client: code để app xử lý, message tiếng Việt để hiển thị
class ApiException(
    val status: HttpStatus,
    val code: String,
    override val message: String,
    // Dùng cho 429 và 503 tạm thời (IMPORT_BUSY): số giây client nên chờ (trả về header Retry-After)
    val retryAfterSeconds: Long? = null,
    // Chi tiết theo trường: chỉ dùng cho VALIDATION_FAILED (kiểm tra ở service, ví dụ thứ tự ngày) và IMPORT_CONFLICT
    val fields: Map<String, String>? = null,
) : RuntimeException(message) {
    companion object {
        fun badRequest(code: String, message: String) = ApiException(HttpStatus.BAD_REQUEST, code, message)
        fun unauthorized(code: String, message: String) = ApiException(HttpStatus.UNAUTHORIZED, code, message)
        fun forbidden(code: String, message: String) = ApiException(HttpStatus.FORBIDDEN, code, message)
        fun notFound(message: String) = ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", message)
        fun conflict(code: String, message: String) = ApiException(HttpStatus.CONFLICT, code, message)
        // Dữ liệu không hợp lệ phát hiện ở service (không phải annotation @Valid): cùng dạng 400 VALIDATION_FAILED có `fields` như lỗi kiểm tra DTO
        fun validation(fields: Map<String, String>) =
            ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Dữ liệu gửi lên không hợp lệ", fields = fields)
        fun tooManyRequests(retryAfterSeconds: Long) = ApiException(
            HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Bạn thao tác quá nhanh, vui lòng thử lại sau", retryAfterSeconds,
        )
    }
}
