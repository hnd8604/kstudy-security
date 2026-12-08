package vn.edu.actvn.kstudy.data.remote

import java.io.IOException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException

// Lỗi trả về từ máy chủ (thân {"code","message"}) hoặc lỗi kết nối, message luôn là tiếng Việt để hiện cho người dùng
class ApiError(
    val httpStatus: Int,
    val code: String,
    override val message: String,
    val retryAfterSeconds: Long? = null,
    // Lý do theo từng trường (VALIDATION_FAILED, IMPORT_CONFLICT dạng "students[3].username"); rỗng với lỗi khác
    val fields: Map<String, String> = emptyMap(),
) : IOException(message) {
    companion object {
        const val NETWORK = "NETWORK"
        const val INSECURE_CONNECTION = "INSECURE_CONNECTION"
        const val SESSION_EXPIRED = "SESSION_EXPIRED"
        const val NOT_CONFIGURED = "NOT_CONFIGURED"
        const val TEMP_PASSWORD_EXPIRED = "TEMP_PASSWORD_EXPIRED"

        // Cố định ở app (không phụ thuộc lời của server) để luôn khác với "sai mật khẩu"
        const val TEMP_PASSWORD_EXPIRED_MESSAGE =
            "Mật khẩu tạm đã hết hạn, hãy liên hệ quản trị viên để được cấp lại"

        fun sessionExpired() = ApiError(401, SESSION_EXPIRED, "Phiên đăng nhập đã hết hạn, vui lòng đăng nhập lại")

        // Chuyển lỗi mạng thành thông báo dễ hiểu; lỗi chứng chỉ/pin nói rõ là kết nối không an toàn
        fun fromIo(e: IOException): ApiError = when (e) {
            is ApiError -> e
            is SSLPeerUnverifiedException -> ApiError(
                0, INSECURE_CONNECTION,
                "Kết nối không an toàn: chứng chỉ máy chủ không khớp với khóa đã ghim. Không gửi dữ liệu."
            )
            is SSLException -> ApiError(
                0, INSECURE_CONNECTION,
                "Không thiết lập được kết nối an toàn tới máy chủ (chứng chỉ không được tin cậy)."
            )
            else -> ApiError(0, NETWORK, "Không kết nối được máy chủ. Vui lòng kiểm tra mạng và thử lại!")
        }
    }
}

// Thông báo cho người dùng từ một lỗi bất kỳ khi gọi API: lỗi API giữ thông báo của server,
// lỗi khác (JSON hỏng, Keystore lỗi...) không làm app crash mà báo chung chung, không lộ chi tiết kỹ thuật.
fun Throwable.userMessage(): String = when (this) {
    is ApiError -> message
    is IOException -> ApiError.fromIo(this).message
    else -> "Đã xảy ra lỗi, vui lòng thử lại"
}
