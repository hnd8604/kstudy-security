package vn.edu.actvn.kstudy.api.notification

import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import vn.edu.actvn.kstudy.api.attendance.AttendanceSessionRepository
import vn.edu.actvn.kstudy.api.classroom.CourseClassRepository
import vn.edu.actvn.kstudy.api.common.ApiException
import vn.edu.actvn.kstudy.api.leave.LeaveRequest
import vn.edu.actvn.kstudy.api.notification.dto.MarkReadRequest
import vn.edu.actvn.kstudy.api.notification.dto.NotificationListResponse
import vn.edu.actvn.kstudy.api.notification.dto.NotificationResponse
import vn.edu.actvn.kstudy.api.security.AuthUser
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// Thông báo của người dùng + tạo thông báo cho các sự kiện.
//
// Tạo thông báo (nhóm "Sự kiện" bên dưới): MANDATORY = bắt buộc gọi bên trong transaction của sự kiện (mở/đóng phiên, gửi/duyệt đơn): sự kiện rollback thì thông báo cũng
// không còn. Mỗi hàm là INSERT ... ON CONFLICT (user_id, dedup_key) DO NOTHING nên tạo lại cùng một sự kiện không nhân đôi và không bao giờ làm hỏng transaction.
// Nội dung chỉ gồm tên lớp, ngày, trạng thái; KHÔNG có lý do nghỉ hay ghi chú của giảng viên.
//
// Đọc/đánh dấu/xóa: chỉ của CHÍNH MÌNH (id lấy từ AuthUser, mọi truy vấn có user_id = ?): đọc/xóa thông báo của người khác không có đường nào.
@Service
class NotificationService(
    private val notifications: NotificationRepository,
    private val classes: CourseClassRepository,
    private val sessions: AttendanceSessionRepository,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // ---- Sự kiện ----

    @Transactional(propagation = Propagation.MANDATORY)
    fun sessionOpened(classId: Long, sessionId: Long) {
        val body = "Lớp ${className(classId)} đang điểm danh (mở lúc ${TIME.format(clock.instant().atZone(ZONE))})."
        notifications.insertForClassStudents(classId, NotificationType.SESSION_OPENED.name, "Điểm danh đã mở", body, "opened:$sessionId", clock.instant())
    }

    // Phiên đã đóng (tay, tự đóng, hoặc đóng do mở phiên mới): báo cho sinh viên có bản ghi ABSENT. Gọi SAU khi các bản ghi ABSENT đã được ghi.
    @Transactional(propagation = Propagation.MANDATORY)
    fun sessionClosed(classId: Long, sessionId: Long) {
        val openedAt = sessions.findById(sessionId).map { DATE.format(it.openedAt.atZone(ZONE)) }.orElse(null)
        val body = "Bạn bị ghi vắng buổi điểm danh lớp ${className(classId)}" + (openedAt?.let { " ngày $it" } ?: "") + "."
        notifications.insertForAbsentOfSession(sessionId, NotificationType.ABSENCE.name, "Bạn bị ghi vắng", body, "absence:$sessionId", clock.instant())
    }

    // Gửi đơn: báo cho giảng viên của lớp. Không nêu tên sinh viên hay lý do.
    @Transactional(propagation = Propagation.MANDATORY)
    fun leaveSubmitted(request: LeaveRequest) {
        val course = classes.findById(request.classId).orElse(null) ?: return
        val body = "Lớp ${course.name} có đơn xin nghỉ mới (${leaveTarget(request)})."
        notifications.insertOne(course.teacherId, NotificationType.LEAVE_SUBMITTED.name, "Đơn xin nghỉ mới", body, "leave:${request.id}", clock.instant())
    }

    // Duyệt/từ chối đơn: báo cho sinh viên chủ đơn. Không nêu ghi chú của giảng viên.
    @Transactional(propagation = Propagation.MANDATORY)
    fun leaveDecided(request: LeaveRequest, approved: Boolean) {
        val title = if (approved) "Đơn xin nghỉ đã được duyệt" else "Đơn xin nghỉ bị từ chối"
        val body = "Đơn xin nghỉ lớp ${className(request.classId)} (${leaveTarget(request)}) " + if (approved) "đã được duyệt." else "đã bị từ chối."
        notifications.insertOne(request.studentId, NotificationType.LEAVE_DECIDED.name, title, body, "leave-decided:${request.id}", clock.instant())
    }

    private fun leaveTarget(request: LeaveRequest): String {
        request.leaveDate?.let { return "ngày ${DATE.format(it)}" }
        val sessionDate = request.sessionId?.let { id -> sessions.findById(id).map { DATE.format(it.openedAt.atZone(ZONE)) }.orElse(null) }
        return sessionDate?.let { "buổi điểm danh ngày $it" } ?: "buổi điểm danh"
    }

    private fun className(classId: Long): String = classes.findNameById(classId) ?: "(đã xóa)"

    // ---- Của chính mình ----

    // Không có afterId: `limit` thông báo mới nhất, mới trước. Có afterId: các thông báo có id > afterId, cũ trước (app chạy nền hỏi định kỳ).
    @Transactional(readOnly = true)
    fun list(user: AuthUser, afterId: Long?, limit: Int?): NotificationListResponse {
        val size = (limit ?: DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)
        val found = if (afterId == null) {
            notifications.findLatest(user.id, PageRequest.of(0, size))
        } else {
            notifications.findAfter(user.id, afterId.coerceAtLeast(0), PageRequest.of(0, size))
        }
        return NotificationListResponse(found.map(NotificationResponse::from), notifications.countByUserIdAndReadAtIsNull(user.id))
    }

    // Id không phải của mình (hoặc không tồn tại) bị bỏ qua lặng lẽ: điều kiện user_id nằm ngay trong câu UPDATE
    @Transactional
    fun markRead(user: AuthUser, req: MarkReadRequest) {
        if (req.all == true) {
            notifications.markAllRead(user.id, clock.instant())
            return
        }
        val ids = req.ids?.distinct().orEmpty()
        if (ids.isEmpty()) throw ApiException.validation(mapOf("ids" to "Cần gửi danh sách id hoặc all = true"))
        notifications.markRead(user.id, ids, clock.instant())
    }

    @Transactional
    fun deleteAll(user: AuthUser) {
        notifications.deleteAllOwned(user.id)
    }

    // Của người khác hoặc không có: 404 (không phân biệt được)
    @Transactional
    fun delete(user: AuthUser, id: Long) {
        if (notifications.deleteOwned(user.id, id) == 0) throw ApiException.notFound("Không tìm thấy thông báo")
    }

    // Job hằng ngày (NotificationCleaner): xóa thông báo cũ hơn 90 ngày
    @Transactional
    fun purgeExpired(): Int {
        val removed = notifications.deleteOlderThan(clock.instant().minus(RETENTION))
        if (removed > 0) log.info("Đã xóa {} thông báo cũ hơn {} ngày", removed, RETENTION.toDays())
        return removed
    }

    companion object {
        val RETENTION: Duration = Duration.ofDays(90)
        private const val DEFAULT_LIMIT = 50
        private const val MAX_LIMIT = 100
        private val ZONE: ZoneId = ZoneId.of("Asia/Ho_Chi_Minh")
        private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy")
        private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy")
    }
}
