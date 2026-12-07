package vn.edu.actvn.kstudy.data.model

data class AttendanceRecord(
    val id: String = "",
    val sessionId: String = "",
    val studentId: String = "",
    val studentName: String = "",
    val studentCode: String = "",
    val status: String = "", // "PRESENT", "LATE", "ABSENT", "EXCUSED"
    val timeMarked: String = "",
    val method: String = "" // QR / PIN / MANUAL... (server quyết định, app chỉ hiển thị); rỗng khi chưa điểm danh
)
