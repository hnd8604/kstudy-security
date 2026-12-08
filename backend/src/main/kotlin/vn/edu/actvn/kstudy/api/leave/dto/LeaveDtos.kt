package vn.edu.actvn.kstudy.api.leave.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import vn.edu.actvn.kstudy.api.common.TextPatterns
import vn.edu.actvn.kstudy.api.leave.LeaveStatus
import java.time.Instant
import java.time.LocalDate

// Phần JSON ("data") của request multipart. KHÔNG có studentId: người gửi luôn là người đang đăng nhập.
// Phải có đúng một trong hai: sessionId hoặc leaveDate (service kiểm tra).
data class CreateLeaveRequest(
    @field:NotBlank @field:Size(max = 1000)
    @field:Pattern(regexp = TextPatterns.MULTI_LINE, message = TextPatterns.MULTI_LINE_MESSAGE)
    val reason: String,
    val sessionId: Long? = null,
    val leaveDate: LocalDate? = null,
)

data class ReviewRequest(
    @field:Size(max = 500)
    @field:Pattern(regexp = TextPatterns.MULTI_LINE, message = TextPatterns.MULTI_LINE_MESSAGE)
    val note: String? = null,
)

data class AttachmentResponse(
    val id: Long,
    val fileName: String,
    val contentType: String,
    val sizeBytes: Long,
)

data class LeaveRequestResponse(
    val id: Long,
    val classId: Long,
    val className: String?,
    val studentId: Long,
    val studentName: String?,
    val studentCode: String?,
    val sessionId: Long?,
    val leaveDate: LocalDate?,
    val reason: String,
    val status: LeaveStatus,
    val reviewNote: String?,
    val reviewedBy: Long?,
    val reviewedAt: Instant?,
    val createdAt: Instant,
    val attachments: List<AttachmentResponse>,
)

// Nội dung file đã được kiểm tra, để controller trả về với đúng header an toàn.
// Đây còn là "phiếu giữ chỗ" của một lượt tải (S2): nó GIỮ một chỗ trong semaphore tải đồng thời cho tới khi close() được gọi. Người gọi phải
// close() sau khi ĐÃ GHI XONG response (hoặc khi bỏ cuộc: client ngắt, lỗi, quá hạn), vì tới lúc đó mảng bytes (vài MB) mới được giải phóng.
// close() chạy nhiều lần cũng chỉ nhả đúng một lần.
class AttachmentDownload(
    val fileName: String,
    val contentType: String,
    val bytes: ByteArray,
    private val onClose: Runnable = Runnable {},
) : AutoCloseable {
    private val closed = java.util.concurrent.atomic.AtomicBoolean()
    private val lock = Any()
    private var writing = false

    @Volatile
    var abandoned = false
        private set

    override fun close() {
        if (closed.compareAndSet(false, true)) onClose.run()
    }

    // U8: luồng ghi báo bắt đầu ghi. Trả false nếu phiếu đã bị bỏ/đóng trước đó (không ghi nữa). Từ lúc này, chỗ chỉ được nhả khi luồng ghi tự dừng
    // (nó gọi close() ở finally), không phải khi vòng đời async hết hạn: nếu nhả sớm, luồng ghi vẫn còn giữ mảng bytes mà chỗ đã bị người khác lấy.
    fun beginWrite(): Boolean = synchronized(lock) {
        if (abandoned || closed.get()) return false
        writing = true
        true
    }

    // Vòng đời async kết thúc không do ghi xong (quá hạn, lỗi): đánh dấu bỏ. Luồng ghi (nếu có) dừng ở khúc kế tiếp rồi tự close(); chưa có luồng ghi
    // nào (executor từ chối, việc bị hủy) thì nhả chỗ ngay.
    fun abandon() {
        val release = synchronized(lock) {
            abandoned = true
            !writing
        }
        if (release) close()
    }
}
