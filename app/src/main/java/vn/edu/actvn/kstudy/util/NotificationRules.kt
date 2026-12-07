package vn.edu.actvn.kstudy.util

import vn.edu.actvn.kstudy.data.model.AppNotification
import vn.edu.actvn.kstudy.data.model.CourseClass
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// Việc cần làm với thanh trạng thái sau khi lấy thông báo mới, xem NotificationRules.planAnnouncements
data class AnnouncementPlan(
    val post: List<AppNotification>, // để hiện trên thanh trạng thái, cũ nhất trước
    val newLastId: Long? // id lớn nhất máy đã xử lý (lưu lại để lần sau không nhắc lại); null nếu chưa có gì
)

// Một lời nhắc máy tự đặt ngay trước giờ học
data class ClassReminder(
    val atMillis: Long,
    val title: String,
    val body: String
)

// Nhắc lịch học trên máy và cách máy báo thông báo mới ra thanh trạng thái. Thông báo (mở phiên, vắng,
// đơn nghỉ) do SERVER tạo; ở đây chỉ còn phần thuần hiển thị và nhắc lịch. Không phụ thuộc Android để test được.
object NotificationRules {

    const val REMINDER_MINUTES = 15

    // Một lời nhắc cho lần học kế tiếp của mỗi buổi học hằng tuần, trước giờ bắt đầu REMINDER_MINUTES phút.
    // Buổi học bắt đầu sớm hơn mức đó thì không có lời nhắc: thời điểm đã qua.
    fun classReminders(classes: List<CourseClass>, now: Calendar): List<ClassReminder> =
        ScheduleUtils.upcomingLessons(classes, now).mapNotNull { lesson ->
            val at = lesson.startMillis - REMINDER_MINUTES * 60_000L
            if (at <= now.timeInMillis) return@mapNotNull null
            // The room is free text: some classes hold "101", others "Phòng 101"
            val room = lesson.courseClass.room.trim()
            val where = when {
                room.isEmpty() -> ""
                room.startsWith("Phòng", ignoreCase = true) -> " tại $room"
                else -> " tại phòng $room"
            }
            ClassReminder(
                atMillis = at,
                title = "Sắp đến giờ lên lớp • ${lesson.courseClass.name}",
                body = "Bắt đầu lúc ${lesson.slot.substringBefore('-')}$where, còn $REMINDER_MINUTES phút nữa."
            )
        }

    // Khi nào lời nhắc hằng tuần đã nổ lúc atMillis đến hạn lần nữa: cùng giờ một tuần sau, hoặc lần
    // đầu tiên còn ở phía trước nếu máy tắt lâu hơn thế. Đếm theo tuần lịch nên đổi giờ mùa hè vẫn giữ giờ trong ngày.
    fun nextWeek(atMillis: Long, nowMillis: Long): Long {
        val next = Calendar.getInstance().apply { timeInMillis = atMillis }
        do {
            next.add(Calendar.WEEK_OF_YEAR, 1)
        } while (next.timeInMillis <= nowMillis)
        return next.timeInMillis
    }

    fun newestFirst(notifications: List<AppNotification>): List<AppNotification> =
        notifications.sortedWith(compareByDescending<AppNotification> { it.createdAt }.thenBy { it.id })

    // Id thông báo của server tăng dần theo thời gian tạo, nên "mới" = id lớn hơn id đã xử lý lần trước.
    //
    // lastId: id lớn nhất đã xử lý (null: máy chưa từng xử lý, mọi thông báo chưa đọc đều mới).
    // canNotify: Android có cho app hiện thông báo không. Khi chưa cho, KHÔNG đánh dấu đã xử lý để khi người dùng
    // cho phép thì những thông báo đó vẫn hiện. Thông báo đã đọc trong app thì không cần báo nữa.
    fun planAnnouncements(
        notifications: List<AppNotification>,
        lastId: Long?,
        canNotify: Boolean
    ): AnnouncementPlan {
        val ids = notifications.associateBy { idOf(it) }
        if (!canNotify) return AnnouncementPlan(emptyList(), lastId)
        val fresh = notifications
            .filter { !it.read && (lastId == null || idOf(it) > lastId) }
            .sortedBy { idOf(it) }
        val newLast = (ids.keys + listOfNotNull(lastId)).maxOrNull()
        return AnnouncementPlan(fresh, newLast)
    }

    private fun idOf(notification: AppNotification): Long = notification.id.toLongOrNull() ?: 0L

    // "10:05" cho hôm nay, "13/10 10:05" cho ngày khác
    fun timeLabel(createdAt: Long, now: Long): String {
        val then = Calendar.getInstance().apply { timeInMillis = createdAt }
        val today = Calendar.getInstance().apply { timeInMillis = now }
        val sameDay = then.get(Calendar.YEAR) == today.get(Calendar.YEAR) &&
            then.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR)
        val pattern = if (sameDay) "HH:mm" else "dd/MM HH:mm"
        return SimpleDateFormat(pattern, Locale.US).format(Date(createdAt))
    }
}
