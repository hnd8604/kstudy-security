package vn.edu.actvn.kstudy.data.model

// Thông báo của một người dùng, do SERVER tạo (app chỉ đọc, đánh dấu đã đọc và xóa thông báo của chính mình)
data class AppNotification(
    val id: String = "", // id số của server dạng chuỗi ("" khi chưa có); id tăng dần theo thời gian tạo
    val type: String = "",
    val title: String = "",
    val body: String = "",
    val createdAt: Long = 0L,
    val read: Boolean = false
)

// Các giá trị của `type`
object NotificationType {
    const val SESSION_OPENED = "SESSION_OPENED"
    const val ABSENCE = "ABSENCE"
    const val LEAVE_SUBMITTED = "LEAVE_SUBMITTED"
    const val LEAVE_DECIDED = "LEAVE_DECIDED"
}
