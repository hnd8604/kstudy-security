package vn.edu.actvn.kstudy.data.model

// Đơn xin nghỉ của sinh viên cho một buổi học của lớp (dữ liệu từ backend /api/leave-requests)
data class LeaveRequest(
    val id: String = "",
    val classId: String = "",
    val studentId: String = "",
    val studentName: String = "",
    val studentCode: String = "",
    val date: String = "", // day of the lesson, "dd/MM/yyyy"
    val reason: String = "",
    val status: String = LeaveStatus.PENDING,
    val createdAt: Long = 0L,
    val reviewNote: String = "", // ghi chú của giảng viên khi duyệt/từ chối
    val attachments: List<LeaveAttachment> = emptyList() // tệp minh chứng đã gửi kèm (nội dung nằm ở server)
) {
    val attachmentNames: List<String> get() = attachments.map { it.fileName }
}

// Thông tin một tệp minh chứng; muốn xem thì tải qua GET /api/leave-requests/{id}/attachments/{attachmentId}
data class LeaveAttachment(val id: String, val fileName: String, val contentType: String, val sizeBytes: Long)

// Trạng thái của đơn xin nghỉ
object LeaveStatus {
    const val PENDING = "PENDING"
    const val APPROVED = "APPROVED"
    const val REJECTED = "REJECTED"

    fun label(status: String): String = when (status) {
        PENDING -> "Chờ duyệt"
        APPROVED -> "Đã duyệt"
        REJECTED -> "Từ chối"
        else -> "-"
    }
}
