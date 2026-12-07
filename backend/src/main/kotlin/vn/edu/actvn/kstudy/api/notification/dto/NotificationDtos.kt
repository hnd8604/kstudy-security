package vn.edu.actvn.kstudy.api.notification.dto

import jakarta.validation.constraints.Size
import vn.edu.actvn.kstudy.api.notification.Notification
import vn.edu.actvn.kstudy.api.notification.NotificationType
import java.time.Instant

data class NotificationResponse(
    val id: Long,
    val type: NotificationType,
    val title: String,
    val body: String,
    val createdAt: Instant,
    val read: Boolean,
) {
    companion object {
        fun from(n: Notification) = NotificationResponse(n.id!!, n.type, n.title, n.body, n.createdAt, n.readAt != null)
    }
}

// `unread`: tổng số chưa đọc của người dùng (không chỉ trong `items`)
data class NotificationListResponse(val items: List<NotificationResponse>, val unread: Long)

// Gửi `all = true` (đánh dấu tất cả) hoặc `ids` (≤ 200, id không phải của mình bị bỏ qua lặng lẽ)
data class MarkReadRequest(
    @field:Size(max = 200)
    val ids: List<Long>? = null,
    val all: Boolean? = null,
)
