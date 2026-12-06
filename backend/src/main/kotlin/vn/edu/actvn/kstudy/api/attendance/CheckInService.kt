package vn.edu.actvn.kstudy.api.attendance

import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import vn.edu.actvn.kstudy.api.attendance.dto.CheckInRequest
import vn.edu.actvn.kstudy.api.attendance.dto.CheckInResponse
import vn.edu.actvn.kstudy.api.attendance.dto.HistoryItem
import vn.edu.actvn.kstudy.api.audit.AuditAction
import vn.edu.actvn.kstudy.api.audit.AuditService
import vn.edu.actvn.kstudy.api.classroom.ClassMemberRepository
import vn.edu.actvn.kstudy.api.common.ApiException
import vn.edu.actvn.kstudy.api.config.AppProperties
import vn.edu.actvn.kstudy.api.crypto.GeoPoint
import vn.edu.actvn.kstudy.api.device.DeviceKeys
import vn.edu.actvn.kstudy.api.device.DeviceService
import vn.edu.actvn.kstudy.api.security.AccessGuard
import vn.edu.actvn.kstudy.api.security.AuthUser
import java.time.Clock
import java.time.Instant
import kotlin.math.abs
import kotlin.math.roundToInt
import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException

@Service
class CheckInService(
    private val sessions: AttendanceSessionRepository,
    private val records: AttendanceRecordRepository,
    private val members: ClassMemberRepository,
    private val devices: DeviceService,
    private val qrCodes: QrCodeService,
    private val integrity: IntegrityPolicy,
    private val guard: AccessGuard,
    private val audit: AuditService,
    private val props: AppProperties,
    private val clock: Clock,
    private val entityManager: EntityManager,
    txManager: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val checkInTx = TransactionTemplate(txManager)

    // KHÔNG @Transactional: hàm này chỉ bọc phần nghiệp vụ (processCheckIn) trong một transaction, và chỉ ghi audit
    // CHECKIN_REJECTED SAU KHI transaction đó đã rollback và trả connection DB. MỌI lỗi nghiệp vụ (ApiException) đều được ghi, không chỉ nhóm đáng ngờ (X3, luật CLAUDE.md:
    // check-in bị từ chối phải gọi AuditService); chỉ ghi mã lý do và người gửi, không ghi tọa độ hay nội dung yêu cầu. Trước đây audit được ghi bằng transaction
    // REQUIRES_NEW lồng bên trong, tức một request bị từ chối giữ HAI connection cùng lúc: vài chục lượt bị từ chối đồng thời
    // (hoặc cố tình gửi chữ ký sai) là cạn pool, treo cả API và mất luôn dòng audit (R1).
    fun checkIn(req: CheckInRequest, user: AuthUser): CheckInResponse {
        try {
            return checkInTx.execute { processCheckIn(req, user) }!!
        } catch (e: ApiException) {
            recordRejection(e, user)
            throw e
        } catch (e: DataIntegrityViolationException) {
            // I2: hai lượt check-in trùng gửi cùng lúc đều qua bước kiểm existsBy…, lượt sau vấp UNIQUE(session_id, student_id) lúc flush.
            // Đổi thành đúng lỗi nghiệp vụ (cùng mã như khi kiểm tuần tự) để có audit CHECKIN_REJECTED và phản hồi nhất quán. Bắt ở đây, SAU khi transaction
            // đã rollback (không bắt trong transaction: session Hibernate hỏng sau lỗi flush). Ràng buộc khác thì để GlobalExceptionHandler xử lý như cũ.
            if (constraintName(e) != DUPLICATE_RECORD_CONSTRAINT) throw e
            val conflict = ApiException.conflict("ALREADY_CHECKED_IN", "Bạn đã điểm danh phiên này rồi")
            recordRejection(conflict, user)
            throw conflict
        }
    }

    private fun constraintName(e: DataIntegrityViolationException): String? =
        generateSequence<Throwable>(e) { it.cause }.filterIsInstance<ConstraintViolationException>().firstOrNull()?.constraintName

    // Ghi audit trong transaction riêng của AuditService.log (lúc này không còn transaction nào đang mở).
    // Ghi audit lỗi thì vẫn trả đúng lỗi nghiệp vụ cho client (request vốn đã bị từ chối), nhưng phải để lại log lỗi để người vận hành biết.
    private fun recordRejection(e: ApiException, user: AuthUser) {
        try {
            audit.log(AuditAction.CHECKIN_REJECTED, "USER", user.id, mapOf("reason" to e.code))
        } catch (auditError: Exception) {
            log.error("Không ghi được audit CHECKIN_REJECTED (lý do {}) cho người dùng {}", e.code, user.id, auditError)
        }
    }

    // Các bước kiểm tra theo thứ tự; bước nào không đạt thì từ chối ngay (ném ApiException, transaction rollback).
    private fun processCheckIn(req: CheckInRequest, user: AuthUser): CheckInResponse {
        val now = clock.instant()
        if ((req.qrToken == null) == (req.pin == null)) {
            throw ApiException.badRequest("CODE_REQUIRED", "Cần gửi đúng một trong hai: mã QR hoặc mã PIN")
        }

        // 1. Device binding: yêu cầu phải được ký bằng khóa riêng của thiết bị đã đăng ký
        val device = devices.requireActive(user.id)
        // 2. Chống gửi lại: chữ ký có kèm thời điểm tạo yêu cầu, quá cũ thì từ chối
        if (abs(now.toEpochMilli() - req.timestamp!!) > props.security.maxClockSkew.toMillis()) {
            throw ApiException.badRequest("STALE_REQUEST", "Yêu cầu đã quá hạn, hãy kiểm tra đồng hồ điện thoại")
        }
        if (!DeviceKeys.verify(device.publicKey, req.signedMessage(), req.signature)) {
            throw ApiException.forbidden("BAD_SIGNATURE", "Chữ ký thiết bị không hợp lệ")
        }
        // 3. Thiết bị đáng ngờ (root / emulator / Play Integrity)
        integrity.check(req)
        // 4. Mã QR/PIN đúng chữ ký và còn hạn; phiên còn mở
        val (session, method) = resolveSession(req, user, now)
        // 5. Sinh viên thuộc lớp của phiên này
        guard.requireMember(session.classId, user.id)
        // 6. Geofence: vị trí nằm trong bán kính lớp học
        val (location, distance) = checkLocation(session, req)
        // 7. Mỗi sinh viên một lần mỗi phiên (DB còn có ràng buộc UNIQUE phòng hai yêu cầu đến cùng lúc)
        if (records.existsBySessionIdAndStudentId(session.id!!, user.id)) {
            throw ApiException.conflict("ALREADY_CHECKED_IN", "Bạn đã điểm danh phiên này rồi")
        }

        val status = if (now.isAfter(session.openedAt.plusSeconds(session.lateAfterMinutes * 60L))) {
            AttendanceStatus.LATE
        } else {
            AttendanceStatus.PRESENT
        }
        val record = AttendanceRecord(session.id!!, user.id, status, method, now).apply {
            checkedInAt = now
            this.location = location
            distanceMeters = distance
            deviceId = device.id
        }
        records.saveAndFlush(record)
        return CheckInResponse(session.id!!, session.classId, status, now)
    }

    @Transactional(readOnly = true)
    fun history(user: AuthUser): List<HistoryItem> = records.findHistory(user.id)

    private fun resolveSession(req: CheckInRequest, user: AuthUser, now: Instant): Pair<AttendanceSession, CheckInMethod> {
        val (session, method) = if (req.qrToken != null) {
            val sessionId = qrCodes.verifyQr(req.qrToken)
            val session = sessions.findById(sessionId).orElseThrow { ApiException.badRequest("INVALID_QR", "Mã QR không hợp lệ") }
            session to CheckInMethod.QR
        } else {
            // PIN không chứa sessionId: dò trong các phiên đang mở của những lớp sinh viên này học
            val classIds = members.findClassIdsByStudentId(user.id)
            val candidates = if (classIds.isEmpty()) emptyList() else sessions.findActiveForClasses(classIds, now)
            val session = candidates.firstOrNull { qrCodes.pinMatches(it.id!!, req.pin!!) }
                ?: throw ApiException.badRequest("INVALID_PIN", "Mã PIN không đúng hoặc đã hết hạn")
            session to CheckInMethod.PIN
        }
        // Khóa CHIA SẺ dòng phiên tới hết transaction (X1), rồi nạp lại trạng thái mới nhất, TRƯỚC khi kiểm phiên còn mở và trước khi ghi bản ghi:
        //  - đóng phiên (FOR UPDATE ở SessionService/SessionAutoCloser) phải chờ check-in đang ghi dở xong và mới thấy bản ghi của nó, nên không ghi ABSENT trùng
        //    khóa UNIQUE(session_id, student_id) rồi hủy cả giao dịch đóng;
        //  - nếu đóng phiên chạy trước, check-in chờ nó commit rồi thấy closedAt và nhận SESSION_CLOSED (thay vì ghi PRESENT trùng ABSENT và nhận 409).
        // Các check-in với nhau dùng khóa chia sẻ nên không chờ nhau. Thứ tự khóa luôn là phiên rồi mới tới bản ghi, giống đóng phiên, nên không deadlock.
        try {
            entityManager.refresh(session, LockModeType.PESSIMISTIC_READ)
        } catch (e: jakarta.persistence.EntityNotFoundException) {
            throw ApiException.badRequest("INVALID_QR", "Mã QR không hợp lệ")
        }
        if (!session.isActive(now)) throw ApiException.badRequest("SESSION_CLOSED", "Phiên điểm danh đã kết thúc")
        return session to method
    }

    private fun checkLocation(session: AttendanceSession, req: CheckInRequest): Pair<GeoPoint?, Int?> {
        // Phiên không yêu cầu vị trí thì không lưu vị trí (chỉ thu thập dữ liệu thật sự cần)
        if (!session.requireLocation) return null to null

        val lat = req.latitude
        val lng = req.longitude
        if (lat == null || lng == null) throw ApiException.badRequest("LOCATION_REQUIRED", "Phiên này yêu cầu bật định vị")
        if (req.mockLocation && props.security.rejectMockLocation) {
            throw ApiException.forbidden("MOCK_LOCATION", "Phát hiện ứng dụng giả lập vị trí")
        }
        val accuracy = req.accuracyMeters ?: Double.MAX_VALUE
        if (accuracy > props.security.maxLocationAccuracyMeters) {
            throw ApiException.badRequest("LOCATION_INACCURATE", "Vị trí chưa đủ chính xác, hãy thử lại ở nơi thoáng hơn")
        }

        val point = GeoPoint(lat, lng)
        val distance = session.location!!.distanceMetersTo(point).roundToInt()
        if (distance > session.radiusMeters) {
            // KHÔNG nêu khoảng cách (W2): thử từ nhiều vị trí rồi đọc số mét là tam giác hóa được tọa độ lớp học. Giá trị thật chỉ nằm trong bản ghi điểm danh đã được chấp nhận.
            throw ApiException.forbidden("OUT_OF_RANGE", "Bạn đang ở ngoài phạm vi lớp học, hãy đến gần lớp học hơn rồi thử lại")
        }
        return point to distance
    }
}

// Tên Postgres tự đặt cho UNIQUE (session_id, student_id) của attendance_records (V1 không đặt tên)
private const val DUPLICATE_RECORD_CONSTRAINT = "attendance_records_session_id_student_id_key"
