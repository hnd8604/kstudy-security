package vn.edu.actvn.kstudy.api.common

import com.fasterxml.jackson.annotation.JsonInclude
import org.hibernate.JDBCException
import org.hibernate.exception.ConstraintViolationException
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.OptimisticLockingFailureException
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.security.access.AccessDeniedException
import org.springframework.web.ErrorResponse
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import org.springframework.web.multipart.MaxUploadSizeExceededException
import org.springframework.web.multipart.MultipartException
import tools.jackson.core.exc.StreamConstraintsException

// "fields" CHỈ có ở VALIDATION_FAILED (docs/api-contract.md): NON_NULL bỏ hẳn khóa khi null thay vì trả "fields": null ở mọi lỗi
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ErrorBody(val code: String, val message: String, val fields: Map<String, String>? = null)

// Mọi lỗi đều trả về JSON gọn gàng; không bao giờ lộ stack trace, câu SQL hay tên bảng cho client
@RestControllerAdvice
class GlobalExceptionHandler {
    private val log = LoggerFactory.getLogger(javaClass)

    @ExceptionHandler(ApiException::class)
    fun handleApi(e: ApiException): ResponseEntity<ErrorBody> {
        val response = ResponseEntity.status(e.status)
        e.retryAfterSeconds?.let { response.header("Retry-After", it.toString()) }
        return response.body(ErrorBody(e.code, e.message, e.fields))
    }

    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun handleInvalid(e: MethodArgumentNotValidException): ResponseEntity<ErrorBody> {
        val fields = e.bindingResult.fieldErrors.associate { it.field to (it.defaultMessage ?: "không hợp lệ") }
        return ResponseEntity.badRequest()
            .body(ErrorBody("VALIDATION_FAILED", "Dữ liệu gửi lên không hợp lệ", fields))
    }

    @ExceptionHandler(HttpMessageNotReadableException::class, MethodArgumentTypeMismatchException::class)
    fun handleMalformed(e: Exception): ResponseEntity<ErrorBody> =
        // Đọc thân quá lớn/quá chậm (T1, T2) bị Spring/Jackson bọc thành "thân không đọc được": đổi lại đúng mã
        findBodyLimitException(e)?.let(::bodyLimitResponse)
            // Lớp phòng thủ thứ hai (JacksonLimitsConfig): chuỗi/tài liệu JSON dài quá trần cũng là "dữ liệu quá lớn", không phải JSON hỏng
            ?: if (hasCause(e, StreamConstraintsException::class.java)) bodyLimitResponse(BodyTooLargeException("JSON vượt giới hạn độ dài"))
            else malformed()

    // Yêu cầu hỏng (JSON sai, thân bị cắt giữa chừng, client ngắt, hết thời gian chờ byte của Tomcat): đóng kết nối sau khi trả lời. Phần thân còn lại trên kết nối
    // này không đáng tin và có thể là thân chưa gửi hết; nếu để keep-alive thì kết nối nằm chờ tới hết keep-alive-timeout thay vì được trả lại ngay.
    private fun malformed(): ResponseEntity<ErrorBody> =
        ResponseEntity.badRequest().header("Connection", "close").body(ErrorBody("MALFORMED_REQUEST", "Yêu cầu sai định dạng"))

    // Lỗi phân tích multipart. Quá lớn do Tomcat/FileUpload đo (MaxUploadSizeExceededException) có handler riêng bên dưới; ở đây là các lỗi còn lại:
    // đọc quá chậm (408), hỏng định dạng (400) thay vì rơi xuống handleOther (500).
    @ExceptionHandler(MultipartException::class)
    fun handleMultipart(e: MultipartException): ResponseEntity<ErrorBody> =
        findBodyLimitException(e)?.let(::bodyLimitResponse) ?: malformed()

    // Hai ngoại lệ của luồng đọc thân có thể tới thẳng đây khi controller đọc thân qua cách khác ngoài message converter
    @ExceptionHandler(BodyTooLargeException::class, BodyReadTimeoutException::class)
    fun handleBodyLimit(e: java.io.IOException): ResponseEntity<ErrorBody> = bodyLimitResponse(e)

    private fun hasCause(e: Throwable, type: Class<out Throwable>): Boolean {
        var current: Throwable? = e
        var depth = 0
        while (current != null && depth++ < 20) {
            if (type.isInstance(current)) return true
            current = current.cause.takeIf { it !== current }
        }
        return false
    }

    // 408 (quá hạn đọc thân) và 413 (thân quá lớn) đều kèm Connection: close: phần thân chưa đọc hết trên kết nối này không được dùng lại
    private fun bodyLimitResponse(e: java.io.IOException): ResponseEntity<ErrorBody> =
        if (e is BodyReadTimeoutException) {
            ResponseEntity.status(HttpStatus.REQUEST_TIMEOUT).header("Connection", "close")
                .body(ErrorBody("REQUEST_TIMEOUT", "Gửi dữ liệu quá chậm, vui lòng thử lại"))
        } else {
            ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE).header("Connection", "close")
                .body(ErrorBody("BODY_TOO_LARGE", "Dữ liệu gửi lên quá lớn"))
        }

    // Khóa lạc quan (@Version trên User): dòng đã bị thao tác khác sửa giữa lúc đọc và lúc ghi (T4). Không ghi đè, trả 409 để client tải lại và thử lại.
    @ExceptionHandler(OptimisticLockingFailureException::class, jakarta.persistence.OptimisticLockException::class)
    fun handleConflict(e: Exception): ResponseEntity<ErrorBody> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorBody(UPDATE_CONFLICT_CODE, UPDATE_CONFLICT_MESSAGE))

    // Vượt trần kích thước do Tomcat áp dụng (spring.servlet.multipart.*)
    @ExceptionHandler(MaxUploadSizeExceededException::class)
    fun handleTooLarge(e: MaxUploadSizeExceededException): ResponseEntity<ErrorBody> =
        ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE).body(ErrorBody("FILE_TOO_LARGE", "Tệp tải lên quá lớn"))

    @ExceptionHandler(AccessDeniedException::class)
    fun handleDenied(e: AccessDeniedException): ResponseEntity<ErrorBody> =
        ResponseEntity.status(HttpStatus.FORBIDDEN).body(ErrorBody("FORBIDDEN", "Bạn không có quyền thực hiện thao tác này"))

    @ExceptionHandler(DataIntegrityViolationException::class)
    fun handleConstraint(e: DataIntegrityViolationException): ResponseEntity<ErrorBody> {
        // Chỉ ghi tên ràng buộc và SQLState. KHÔNG ghi message của Postgres: nó chứa cả giá trị khóa
        // ("Key (student_id, session_id)=(12, 7) already exists"), tức dữ liệu người dùng (R14).
        val jdbc = generateSequence<Throwable>(e) { it.cause }.filterIsInstance<JDBCException>().firstOrNull()
        val sqlState = jdbc?.sqlState
        val constraint = (jdbc as? ConstraintViolationException)?.constraintName
        log.warn("Vi phạm ràng buộc dữ liệu: constraint={} sqlState={}", constraint, sqlState)
        // 22021: chuỗi có byte không hợp lệ (ký tự NUL). Do client gửi dữ liệu sai, không phải xung đột
        if (sqlState == INVALID_BYTE_SEQUENCE) {
            return ResponseEntity.badRequest().body(ErrorBody("INVALID_INPUT", "Dữ liệu chứa ký tự không hợp lệ"))
        }
        return ResponseEntity.status(HttpStatus.CONFLICT)
            .body(ErrorBody("CONFLICT", "Dữ liệu bị trùng hoặc vi phạm ràng buộc"))
    }

    @ExceptionHandler(Exception::class)
    fun handleOther(e: Exception): ResponseEntity<ErrorBody> {
        // Lỗi chuẩn của Spring MVC (404 không có route, 405 sai method...) giữ nguyên mã trạng thái
        if (e is ErrorResponse) {
            return ResponseEntity.status(e.statusCode)
                .body(ErrorBody("HTTP_${e.statusCode.value()}", "Yêu cầu không hợp lệ"))
        }
        // KHÔNG log e.message hay truyền e vào logger (nó in cả message của mọi nguyên nhân): lỗi từ Postgres/Hibernate có thể chứa dữ liệu
        // người dùng, ví dụ "Failing row contains (12, <lý do nghỉ>...)" hay "Key (email)=(...)". Chỉ ghi kiểu ngoại lệ và vị trí trong mã.
        val root = generateSequence<Throwable>(e) { it.cause?.takeIf { cause -> cause !== it } }.last()
        log.error(
            "Lỗi không mong muốn: {} (nguyên nhân gốc: {}) tại:\n    {}",
            e.javaClass.name, root.javaClass.name, root.stackTrace.take(MAX_LOGGED_FRAMES).joinToString("\n    "),
        )
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
            .body(ErrorBody("INTERNAL_ERROR", "Lỗi máy chủ, vui lòng thử lại sau"))
    }

    companion object {
        const val UPDATE_CONFLICT_CODE = "UPDATE_CONFLICT"
        const val UPDATE_CONFLICT_MESSAGE = "Tài khoản vừa được thay đổi bởi thao tác khác, vui lòng tải lại rồi thử lại"
        private const val INVALID_BYTE_SEQUENCE = "22021"
        private const val MAX_LOGGED_FRAMES = 15
    }
}
