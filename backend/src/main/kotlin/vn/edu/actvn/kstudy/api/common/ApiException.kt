package vn.edu.actvn.kstudy.api.common

import org.springframework.http.HttpStatus

// Lỗi nghiệp vụ trả về cho client: code để app xử lý, message tiếng Việt để hiển thị
class ApiException(
    val status: HttpStatus,
    val code: String,
    override val message: String,
    // Chỉ dùng cho 429: số giây client nên chờ (trả về header Retry-After)
    val retryAfterSeconds: Long? = null,
) : RuntimeException(message) {
    companion object {
        fun badRequest(code: String, message: String) = ApiException(HttpStatus.BAD_REQUEST, code, message)
        fun unauthorized(code: String, message: String) = ApiException(HttpStatus.UNAUTHORIZED, code, message)
        fun forbidden(code: String, message: String) = ApiException(HttpStatus.FORBIDDEN, code, message)
        fun notFound(message: String) = ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", message)
        fun conflict(code: String, message: String) = ApiException(HttpStatus.CONFLICT, code, message)
        fun tooManyRequests(retryAfterSeconds: Long) = ApiException(
            HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Bạn thao tác quá nhanh, vui lòng thử lại sau", retryAfterSeconds,
        )
    }
}
