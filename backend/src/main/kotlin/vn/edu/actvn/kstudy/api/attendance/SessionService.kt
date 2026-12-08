package vn.edu.actvn.kstudy.api.attendance

import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import vn.edu.actvn.kstudy.api.attendance.dto.AdjustRecordRequest
import vn.edu.actvn.kstudy.api.attendance.dto.OpenSessionRequest
import vn.edu.actvn.kstudy.api.attendance.dto.SessionCodeResponse
import vn.edu.actvn.kstudy.api.attendance.dto.SessionResponse
import vn.edu.actvn.kstudy.api.attendance.dto.StudentAttendance
import vn.edu.actvn.kstudy.api.audit.AuditAction
import vn.edu.actvn.kstudy.api.audit.AuditService
import vn.edu.actvn.kstudy.api.classroom.ClassMemberRepository
import vn.edu.actvn.kstudy.api.classroom.CourseClassRepository
import vn.edu.actvn.kstudy.api.common.ApiException
import vn.edu.actvn.kstudy.api.crypto.GeoPoint
import vn.edu.actvn.kstudy.api.notification.NotificationService
import vn.edu.actvn.kstudy.api.security.AccessGuard
import vn.edu.actvn.kstudy.api.security.AuthUser
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

// Các thao tác của giảng viên trên phiên điểm danh. Mọi hàm nhận sessionId/classId từ client
// đều đi qua AccessGuard: giảng viên chỉ thao tác được trên lớp mình dạy.
@Service
class SessionService(
    private val sessions: AttendanceSessionRepository,
    private val records: AttendanceRecordRepository,
    private val members: ClassMemberRepository,
    private val classes: CourseClassRepository,
    private val notifications: NotificationService,
    private val qrCodes: QrCodeService,
    private val guard: AccessGuard,
    private val audit: AuditService,
    private val clock: Clock,
    private val entityManager: EntityManager,
    txManager: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val perSessionTx = TransactionTemplate(txManager)

    companion object {
        // Múi giờ của trường: cùng giá trị với NotificationService/LeaveRequestService (chưa có cấu hình múi giờ trong AppProperties)
        private val SCHOOL_ZONE: ZoneId = ZoneId.of("Asia/Ho_Chi_Minh")
    }

    @Transactional
    fun open(classId: Long, req: OpenSessionRequest, user: AuthUser): SessionResponse {
        guard.classForTeacher(classId, user)
        // Khóa CHIA SẺ dòng lớp tới hết transaction và kiểm lại lớp chưa bị xóa mềm: xóa mềm (FOR UPDATE ở ClassService.archive) chờ lượt mở phiên này xong rồi mới
        // kiểm "còn phiên mở không", nên không thể có lớp đã xóa mềm mà vẫn còn phiên mở. Lớp vừa bị xóa mềm trong lúc chờ: 404.
        val course = classes.findActiveForShare(classId) ?: throw ApiException.notFound("Không tìm thấy lớp học")
        val now = clock.instant()
        // Giờ học do BACKEND kiểm (kiểm ở app chỉ để bật/tắt nút, client có thể bị qua mặt). Lịch rỗng/không phân tích được cũng bị từ chối.
        if (!ClassSchedule.isOpenAllowed(course.schedule, course.startDate, course.endDate, now.atZone(SCHOOL_ZONE).toLocalDateTime())) {
            throw ApiException.conflict("OUTSIDE_SCHEDULE", "Chỉ được mở phiên điểm danh trong giờ học của lớp")
        }

        sessions.findFirstByClassIdAndClosedAtIsNull(classId)?.let { existing ->
            if (existing.isActive(now)) throw ApiException.conflict("SESSION_ALREADY_OPEN", "Lớp đang có phiên điểm danh mở")
            // Phiên cũ đã hết hạn nhưng chưa đóng. KHÓA DÒNG phiên cũ (như closeIfStillOpen của SessionAutoCloser) trước khi đóng:
            // nếu không, open() và closeExpired() cùng đóng một phiên sẽ cùng ghi bản ghi ABSENT cho sinh viên rồi va nhau (deadlock /
            // vi phạm UNIQUE) (R8). Khóa xong nạp lại trạng thái: nếu SessionAutoCloser vừa đóng xong thì không đóng lần hai.
            entityManager.refresh(existing, LockModeType.PESSIMISTIC_WRITE)
            if (existing.closedAt == null) {
                closeInternal(existing, now)
                sessions.flush() // phải ghi xuống trước, vì chỉ mục UNIQUE chỉ cho 1 phiên chưa đóng mỗi lớp
            }
        }

        val location = if (req.requireLocation) {
            if (req.latitude == null || req.longitude == null) {
                throw ApiException.badRequest("LOCATION_REQUIRED", "Cần vị trí lớp học để bật kiểm tra vị trí")
            }
            GeoPoint(req.latitude, req.longitude)
        } else {
            null
        }

        val session = sessions.save(
            AttendanceSession(
                classId = classId,
                openedBy = user.id,
                openedAt = now,
                expiresAt = now.plusSeconds(req.durationMinutes * 60L),
                lateAfterMinutes = req.lateAfterMinutes,
                requireLocation = req.requireLocation,
                location = location,
                radiusMeters = req.radiusMeters,
            )
        )
        audit.log(
            AuditAction.SESSION_OPENED, "SESSION", session.id,
            mapOf("classId" to classId, "durationMinutes" to req.durationMinutes, "requireLocation" to req.requireLocation),
        )
        // Cùng transaction với việc mở phiên: báo cho mọi sinh viên của lớp (bỏ qua nếu đã có, dedup opened:<sessionId>)
        notifications.sessionOpened(classId, session.id!!)
        return SessionResponse.from(session, now)
    }

    @Transactional(readOnly = true)
    fun listForClass(classId: Long, user: AuthUser): List<SessionResponse> {
        guard.classForTeacher(classId, user)
        val now = clock.instant()
        return sessions.findAllByClassIdOrderByOpenedAtDesc(classId).map { SessionResponse.from(it, now) }
    }

    @Transactional(readOnly = true)
    fun currentCode(sessionId: Long, user: AuthUser): SessionCodeResponse {
        val session = loadForTeacher(sessionId, user)
        if (!session.isActive(clock.instant())) throw ApiException.conflict("SESSION_CLOSED", "Phiên điểm danh đã kết thúc")
        return qrCodes.current(sessionId)
    }

    @Transactional(readOnly = true)
    fun records(sessionId: Long, user: AuthUser): List<StudentAttendance> {
        val session = loadForTeacher(sessionId, user)
        val byStudent = records.findAllBySessionId(sessionId).associateBy { it.studentId }
        return members.findStudents(session.classId).map { student ->
            val r = byStudent[student.id]
            StudentAttendance(student.id!!, student.username, student.fullName, student.studentCode, r?.status, r?.method, r?.checkedInAt, r?.distanceMeters)
        }
    }

    // Chỉnh sửa thủ công: bắt buộc có lý do, ghi audit log kèm giá trị cũ và mới
    @Transactional
    fun adjust(sessionId: Long, studentId: Long, req: AdjustRecordRequest, user: AuthUser): StudentAttendance {
        val session = loadForTeacher(sessionId, user)
        guard.requireMember(session.classId, studentId)
        // Khóa dòng phiên (độc quyền) tới hết transaction, trước khi đọc/ghi bản ghi (X1): findForUpdate bên dưới trả null khi sinh viên CHƯA có bản ghi và khi đó không khóa
        // được gì, nên sửa tay tạo bản ghi mới đua được với đóng phiên (ghi ABSENT trùng khóa UNIQUE) hoặc với check-in. Cùng thứ tự khóa (phiên trước, bản ghi sau)
        // với đóng phiên và check-in nên không deadlock; hai lượt sửa tay cùng sinh viên chạy lần lượt.
        entityManager.refresh(session, LockModeType.PESSIMISTIC_WRITE)
        val now = clock.instant()

        val record = records.findForUpdate(sessionId, studentId)
            ?: AttendanceRecord(sessionId, studentId, req.status, CheckInMethod.MANUAL, now)
        val oldStatus = if (record.id == null) null else record.status
        record.status = req.status
        record.updatedAt = now
        records.save(record)

        audit.log(
            AuditAction.ATTENDANCE_EDITED, "ATTENDANCE_RECORD", record.id,
            mapOf("sessionId" to sessionId, "studentId" to studentId, "from" to oldStatus?.name, "to" to req.status.name, "reason" to req.reason.trim()),
        )
        val student = members.findStudents(session.classId).first { it.id == studentId }
        return StudentAttendance(student.id!!, student.username, student.fullName, student.studentCode, record.status, record.method, record.checkedInAt, record.distanceMeters)
    }

    @Transactional
    fun close(sessionId: Long, user: AuthUser): SessionResponse {
        val session = loadForTeacher(sessionId, user)
        // Khóa dòng và nạp lại trạng thái mới nhất: nếu SessionAutoCloser vừa đóng xong thì thấy closedAt và trả 409
        entityManager.refresh(session, LockModeType.PESSIMISTIC_WRITE)
        if (session.closedAt != null) throw ApiException.conflict("SESSION_CLOSED", "Phiên điểm danh đã đóng")
        val now = clock.instant()
        closeInternal(session, now)
        return SessionResponse.from(session, now)
    }

    // Gọi bởi SessionAutoCloser: đóng các phiên đã hết hạn mà giảng viên quên đóng.
    // Mỗi phiên đóng trong transaction RIÊNG: một phiên lỗi (ví dụ tranh chấp với sửa tay) chỉ rollback phiên đó,
    // các phiên còn lại vẫn đóng được, và phiên lỗi sẽ được thử lại ở lần chạy sau.
    fun closeExpired(): Int {
        val ids = sessions.findAllByClosedAtIsNullAndExpiresAtBefore(clock.instant()).map { it.id!! }
        var closed = 0
        for (id in ids) {
            try {
                val done = perSessionTx.execute { closeIfStillOpen(id) } == true
                if (done) closed++
            } catch (e: Exception) {
                log.warn("Không đóng được phiên {} (sẽ thử lại): {}", id, e.javaClass.simpleName)
            }
        }
        return closed
    }

    private fun closeIfStillOpen(sessionId: Long): Boolean {
        val session = sessions.findForUpdateById(sessionId) ?: return false
        if (session.closedAt != null) return false // đã có người đóng trong lúc chờ
        closeInternal(session, clock.instant())
        return true
    }

    // Đóng phiên: sinh viên chưa điểm danh bị tính vắng
    private fun closeInternal(session: AttendanceSession, now: Instant) {
        val checkedIn = records.findAllBySessionId(session.id!!).map { it.studentId }.toSet()
        val absent = members.findStudents(session.classId).filter { it.id !in checkedIn }
        records.saveAll(absent.map { AttendanceRecord(session.id!!, it.id!!, AttendanceStatus.ABSENT, CheckInMethod.AUTO, now) })
        session.closedAt = now
        audit.log(AuditAction.SESSION_CLOSED, "SESSION", session.id, mapOf("absentCount" to absent.size))
        // MỌI đường đóng phiên đều đi qua đây (đóng tay, tự đóng, đóng phiên hết hạn khi mở phiên mới): báo vắng cho sinh viên có bản ghi ABSENT, cùng transaction
        notifications.sessionClosed(session.classId, session.id!!)
    }

    private fun loadForTeacher(sessionId: Long, user: AuthUser): AttendanceSession {
        val session = sessions.findById(sessionId).orElseThrow { ApiException.notFound("Không tìm thấy phiên điểm danh") }
        try {
            guard.classForTeacher(session.classId, user)
        } catch (e: ApiException) {
            throw ApiException.notFound("Không tìm thấy phiên điểm danh") // không lộ phiên của lớp khác có tồn tại
        }
        return session
    }
}

@Component
class SessionAutoCloser(private val sessionService: SessionService) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT1M")
    fun run() {
        val closed = sessionService.closeExpired()
        if (closed > 0) log.info("Đã tự động đóng {} phiên điểm danh hết hạn", closed)
    }
}
