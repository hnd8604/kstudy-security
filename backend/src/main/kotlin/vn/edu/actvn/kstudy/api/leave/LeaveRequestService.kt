package vn.edu.actvn.kstudy.api.leave

import jakarta.persistence.EntityManager
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.domain.Page
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.multipart.MultipartFile
import vn.edu.actvn.kstudy.api.attendance.AttendanceRecord
import vn.edu.actvn.kstudy.api.attendance.AttendanceRecordRepository
import vn.edu.actvn.kstudy.api.attendance.AttendanceSessionRepository
import vn.edu.actvn.kstudy.api.attendance.AttendanceStatus
import vn.edu.actvn.kstudy.api.attendance.CheckInMethod
import vn.edu.actvn.kstudy.api.audit.AuditAction
import vn.edu.actvn.kstudy.api.audit.AuditService
import vn.edu.actvn.kstudy.api.classroom.ClassMemberRepository
import vn.edu.actvn.kstudy.api.classroom.CourseClassRepository
import vn.edu.actvn.kstudy.api.common.ApiException
import vn.edu.actvn.kstudy.api.common.PageResponse
import vn.edu.actvn.kstudy.api.common.PerKeyPermits
import vn.edu.actvn.kstudy.api.common.Paging
import vn.edu.actvn.kstudy.api.config.AppProperties
import vn.edu.actvn.kstudy.api.leave.dto.AttachmentDownload
import vn.edu.actvn.kstudy.api.leave.dto.AttachmentResponse
import vn.edu.actvn.kstudy.api.leave.dto.CreateLeaveRequest
import vn.edu.actvn.kstudy.api.leave.dto.LeaveRequestResponse
import vn.edu.actvn.kstudy.api.notification.NotificationService
import vn.edu.actvn.kstudy.api.security.AccessGuard
import vn.edu.actvn.kstudy.api.security.AuthUser
import vn.edu.actvn.kstudy.api.user.Role
import vn.edu.actvn.kstudy.api.user.UserRepository
import java.time.Clock
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.concurrent.Semaphore
import java.time.ZoneId

// Đơn xin nghỉ. Quy tắc truy cập (mọi id từ client đều đi qua đây, không có quyền thì trả 404):
//  - Sinh viên: chỉ gửi cho lớp mình học, chỉ xem/tải đơn của chính mình. studentId luôn lấy từ AuthUser.
//  - Giảng viên: xem, duyệt, từ chối đơn thuộc lớp MÌNH dạy (AccessGuard.classForTeacher).
//  - Admin: xem và tải minh chứng của mọi lớp, KHÔNG duyệt/từ chối (@PreAuthorize chặn, review() kiểm tra lại vai trò).
//  - Xem đơn của người khác và MỌI lần tải tệp minh chứng đều ghi audit (dữ liệu sức khỏe).
//  - Hạn mức mỗi sinh viên: số đơn PENDING mỗi lớp và tổng byte tệp trong cửa sổ ngày, kiểm tra dưới khóa advisory
//    theo sinh viên nên gửi đồng thời không vượt được hạn mức.
// Lý do nghỉ và nội dung file là dữ liệu cá nhân: không bao giờ ghi vào log hay audit.
@Service
class LeaveRequestService(
    private val leaveRequests: LeaveRequestRepository,
    private val attachments: LeaveAttachmentRepository,
    private val storage: AttachmentStorage,
    private val sessions: AttendanceSessionRepository,
    private val records: AttendanceRecordRepository,
    private val members: ClassMemberRepository,
    private val classes: CourseClassRepository,
    private val users: UserRepository,
    private val guard: AccessGuard,
    private val audit: AuditService,
    private val notifications: NotificationService,
    private val clock: Clock,
    private val entityManager: EntityManager,
    props: AppProperties,
    txManager: PlatformTransactionManager,
) {
    private val limits = props.leave
    private val storageLimits = props.storage
    private val shortTx = TransactionTemplate(txManager)

    // Giới hạn số lượt tải tệp đồng thời (R3): mỗi lượt giữ vài bản sao của cả tệp (tối đa vài chục MB) trong RAM.
    // Không công bằng (fair = false) và không xếp hàng: hết chỗ thì từ chối ngay bằng 429.
    private val downloadPermits = Semaphore(storageLimits.maxConcurrentDownloads.coerceAtLeast(1))

    // T5: một người đọc chậm không được chiếm cả các chỗ tải. (1) mỗi người dùng tối đa maxConcurrentDownloadsPerUser lượt; (2) sinh viên chỉ được dùng
    // tối đa (tổng - tổng/4) chỗ, phần còn lại (mặc định 1/4 = 1 chỗ trong 4) dành riêng cho giảng viên/admin.
    private val perUserDownloads = PerKeyPermits<Long>(storageLimits.maxConcurrentDownloadsPerUser.coerceAtLeast(1))
    // U8: phần dành cho nhân viên là max(1, tổng/4) khi tổng >= 2 (trước đây tổng 2 hoặc 3 làm tổng/4 = 0 nên không chừa chỗ nào). Tổng = 1 thì không chia được.
    private val studentDownloadPermits = Semaphore(studentShare(storageLimits.maxConcurrentDownloads))

    // rollbackFor = Exception: lỗi I/O khi ghi tệp (hoặc bất kỳ ngoại lệ checked nào) cũng rollback đơn, không để đơn ma
    @Transactional(rollbackFor = [Exception::class])
    fun submit(classId: Long, req: CreateLeaveRequest, files: List<MultipartFile>, user: AuthUser): LeaveRequestResponse {
        guard.classForViewer(classId, user) // sinh viên không thuộc lớp này → 404
        val studentId = user.id

        if ((req.sessionId == null) == (req.leaveDate == null)) {
            throw ApiException.badRequest("INVALID_TARGET", "Đơn phải gắn với đúng một phiên điểm danh hoặc một ngày")
        }
        if (files.size > storage.maxFiles) {
            throw ApiException.badRequest("TOO_MANY_FILES", "Tối đa ${storage.maxFiles} tệp minh chứng mỗi đơn")
        }
        val now = clock.instant()
        val today = LocalDate.now(clock.withZone(ZONE))
        req.sessionId?.let { sessionId ->
            // Phiên phải thuộc đúng lớp này; phiên của lớp khác coi như không tồn tại
            val session = sessions.findById(sessionId).orElse(null)
            if (session == null || session.classId != classId) throw ApiException.notFound("Không tìm thấy phiên điểm danh")
            if (session.openedAt.isBefore(now.minus(limits.maxSessionAgeDays, ChronoUnit.DAYS))) {
                throw ApiException.badRequest("INVALID_DATE", "Phiên điểm danh đã quá ${limits.maxSessionAgeDays} ngày, không thể xin nghỉ nữa")
            }
        }
        req.leaveDate?.let { date ->
            if (date.isBefore(today.minusDays(limits.maxPastDays)) || date.isAfter(today.plusDays(limits.maxFutureDays))) {
                throw ApiException.badRequest("INVALID_DATE", "Ngày nghỉ phải trong khoảng ${limits.maxPastDays} ngày trước đến ${limits.maxFutureDays} ngày tới")
            }
        }

        // Khóa theo sinh viên rồi mới kiểm tra trùng và hạn mức: hai request cùng lúc của một người không chạy song song
        // (request đến sau bị 409 LEAVE_SUBMIT_IN_PROGRESS), nên cả hai không cùng thấy "còn chỗ". Khóa tự nhả khi transaction kết thúc.
        lockStudent(studentId)

        // Mọi kiểm tra rẻ nằm TRƯỚC storage.inspect (đọc cả tệp vào RAM): request bị từ chối không tốn RAM/CPU xử lý tệp
        val alreadyPending = if (req.sessionId != null) {
            leaveRequests.existsByStudentIdAndSessionIdAndStatus(studentId, req.sessionId, LeaveStatus.PENDING)
        } else {
            leaveRequests.existsByStudentIdAndClassIdAndLeaveDateAndStatus(studentId, classId, req.leaveDate!!, LeaveStatus.PENDING)
        }
        if (alreadyPending) throw alreadyPending()
        if (leaveRequests.countByStudentIdAndClassIdAndStatus(studentId, classId, LeaveStatus.PENDING) >= limits.maxPendingPerClass) {
            throw ApiException.conflict("LEAVE_PENDING_LIMIT", "Bạn đã có ${limits.maxPendingPerClass} đơn đang chờ duyệt trong lớp này, hãy đợi giảng viên xử lý")
        }
        // file.size là kích thước container đã đo, chưa phải đọc nội dung
        val incomingBytes = files.sumOf { it.size }
        if (incomingBytes > 0) {
            val used = attachments.sumBytesUploadedSince(studentId, now.minus(storageLimits.quotaWindowDays, ChronoUnit.DAYS))
            if (used + incomingBytes > storageLimits.maxBytesPerStudentInWindow) {
                throw ApiException.conflict(
                    "LEAVE_STORAGE_QUOTA",
                    "Bạn đã tải lên quá ${storageLimits.maxBytesPerStudentInWindow / (1024 * 1024)} MB minh chứng trong ${storageLimits.quotaWindowDays} ngày qua",
                )
            }
        }

        val inspected = files.map(storage::inspect) // kiểm tra hết mọi tệp trước khi ghi bất cứ thứ gì

        val saved = try {
            leaveRequests.saveAndFlush(LeaveRequest(classId, studentId, req.sessionId, req.leaveDate, req.reason.trim(), now))
        } catch (e: DataIntegrityViolationException) {
            // Phân biệt theo tên ràng buộc: chỉ chỉ mục UNIQUE "một đơn chờ" mới là LEAVE_ALREADY_PENDING
            // (chốt chặn cuối nếu khóa ở trên bị bỏ qua). Lỗi ràng buộc khác để GlobalExceptionHandler trả 409 chung.
            val detail = e.mostSpecificCause.message.orEmpty()
            if (PENDING_UNIQUE_INDEXES.any(detail::contains)) throw alreadyPending()
            throw e
        }

        val written = mutableListOf<String>()
        deleteFilesIfNotCommitted(written)
        inspected.forEach { f ->
            val storedName = storage.save(f.bytes).also(written::add)
            attachments.save(LeaveAttachment(saved.id!!, storedName, f.displayName, f.contentType, f.bytes.size.toLong(), now))
        }

        // Cùng transaction: báo cho giảng viên của lớp (dedup leave:<id>)
        notifications.leaveSubmitted(saved)
        audit.log(
            AuditAction.LEAVE_REQUESTED, "LEAVE_REQUEST", saved.id,
            mapOf(
                "classId" to classId, "studentId" to studentId, "sessionId" to req.sessionId,
                "leaveDate" to req.leaveDate?.toString(), "attachmentCount" to inspected.size,
            ),
        )
        return toResponses(listOf(saved)).single()
    }

    @Transactional(readOnly = true)
    fun listMine(status: LeaveStatus?, page: Int, size: Int, user: AuthUser): PageResponse<LeaveRequestResponse> {
        val pageable = pageable(page, size)
        val result = if (status == null) leaveRequests.findActiveByStudentId(user.id, pageable)
        else leaveRequests.findActiveByStudentIdAndStatus(user.id, status, pageable)
        return respond(result)
    }

    // Không readOnly: danh sách của lớp trả lý do nghỉ (dữ liệu sức khỏe) của nhiều sinh viên một lần, nên mỗi lần gọi phải ghi audit (INSERT).
    // guard.classForTeacher ném 404 TRƯỚC khi tới đây: lớp không phải của mình thì không có dòng audit nào.
    @Transactional
    fun listForClass(classId: Long, status: LeaveStatus?, page: Int, size: Int, user: AuthUser): PageResponse<LeaveRequestResponse> {
        guard.classForTeacher(classId, user)
        val pageable = pageable(page, size)
        val result = if (status == null) leaveRequests.findByClassId(classId, pageable)
        else leaveRequests.findByClassIdAndStatus(classId, status, pageable)
        // Chỉ ghi ID các đơn đã trả về (tối đa MAX_PAGE_SIZE), KHÔNG ghi lý do nghỉ hay tên tệp
        audit.log(
            AuditAction.LEAVE_LISTED, "CLASS", classId,
            mapOf("classId" to classId, "page" to result.number, "size" to result.size, "status" to status?.name, "leaveRequestIds" to result.content.map { it.id }),
        )
        return respond(result)
    }

    // Không readOnly: người xem không phải chủ đơn thì phải ghi audit (INSERT)
    @Transactional
    fun get(id: Long, user: AuthUser): LeaveRequestResponse {
        val request = loadVisible(id, user)
        if (request.studentId != user.id) {
            // Giảng viên/admin xem dữ liệu sức khỏe của sinh viên: chỉ ghi ID, không ghi lý do nghỉ
            audit.log(
                AuditAction.LEAVE_VIEWED, "LEAVE_REQUEST", request.id,
                mapOf("classId" to request.classId, "studentId" to request.studentId),
            )
        }
        return toResponses(listOf(request)).single()
    }

    @Transactional
    fun approve(id: Long, note: String?, user: AuthUser): LeaveRequestResponse = review(id, true, note, user)

    @Transactional
    fun reject(id: Long, note: String?, user: AuthUser): LeaveRequestResponse = review(id, false, note, user)

    // KHÔNG @Transactional cho cả hàm: lấy metadata và ghi audit trong một transaction ngắn, trả connection DB,
    // rồi mới đọc + giải mã tệp (có thể tốn cả giây và hàng chục MB RAM). Giữ connection suốt lúc đọc tệp
    // thì vài chục request tải đồng thời là cạn pool kết nối.
    //
    // Chỗ trong Semaphore được lấy TRƯỚC mọi việc khác (hết chỗ thì 429, chưa tốn connection DB và chưa ghi audit "đã tải" cho một
    // lượt thực ra không tải được). Chỗ đó thuộc về AttachmentDownload trả về và CHỈ được nhả khi người gọi close() nó, tức là sau khi
    // đã GHI XONG response (S2): nhả ngay lúc trả về byte[] thì một client đọc chậm (slow-read) giữ mảng 5 MB + một luồng Tomcat hàng
    // giờ mà semaphore không hề giới hạn được gì. Các đường lỗi trước khi bàn giao (không có quyền, tệp mất, giải mã lỗi) nhả ngay ở đây.
    fun download(id: Long, attachmentId: Long, user: AuthUser): AttachmentDownload {
        // Ba tầng chỗ, đều không xếp hàng (hết là 429 ngay): theo người dùng, phần của sinh viên, toàn hệ thống. Chỗ đã lấy được trả lại đúng một lần:
        // hoặc khi người gọi close() phiếu (đường thành công), hoặc ngay ở finally (đường lỗi trước khi bàn giao).
        val userHeld = when (perUserDownloads.tryAcquire(user.id)) {
            PerKeyPermits.Result.REJECTED -> throw ApiException.tooManyRequests(DOWNLOAD_RETRY_AFTER_SECONDS)
            PerKeyPermits.Result.ACQUIRED -> true
            PerKeyPermits.Result.UNTRACKED -> false
        }
        var studentHeld = false
        var globalHeld = false
        val releaseAll = Runnable {
            if (globalHeld) downloadPermits.release()
            if (studentHeld) studentDownloadPermits.release()
            if (userHeld) perUserDownloads.release(user.id)
        }
        var handedOver = false
        try {
            if (user.role == Role.STUDENT) {
                if (!studentDownloadPermits.tryAcquire()) throw ApiException.tooManyRequests(DOWNLOAD_RETRY_AFTER_SECONDS)
                studentHeld = true
            }
            if (!downloadPermits.tryAcquire()) throw ApiException.tooManyRequests(DOWNLOAD_RETRY_AFTER_SECONDS)
            globalHeld = true
            val meta = shortTx.execute {
                val request = loadVisible(id, user)
                val attachment = attachments.findByIdAndLeaveRequestId(attachmentId, request.id!!)
                    ?: throw ApiException.notFound("Không tìm thấy tệp minh chứng")
                // Mọi lần tải đều ghi audit (kể cả chủ đơn). Ghi ID, KHÔNG ghi tên tệp (tên tệp có thể lộ chuyện sức khỏe).
                audit.log(
                    AuditAction.LEAVE_ATTACHMENT_DOWNLOADED, "LEAVE_ATTACHMENT", attachment.id,
                    mapOf("attachmentId" to attachment.id, "leaveRequestId" to request.id, "classId" to request.classId),
                )
                DownloadMeta(attachment.storedName, attachment.originalName, attachment.contentType)
            }
            val lease = AttachmentDownload(meta.fileName, meta.contentType, storage.load(meta.storedName), releaseAll)
            handedOver = true
            return lease
        } finally {
            if (!handedOver) releaseAll.run()
        }
    }

    // Số chỗ tải còn trống (cho test và theo dõi; không dùng để quyết định gì trong code)
    val availableDownloadPermits: Int get() = downloadPermits.availablePermits()

    private fun review(id: Long, approve: Boolean, rawNote: String?, user: AuthUser): LeaveRequestResponse {
        // 0) Phòng thủ nhiều lớp: chỉ giảng viên được duyệt. @PreAuthorize đã chặn, nhưng quyền không nên chỉ dựa
        //    vào một lớp (guard.classForTeacher cho phép admin xem, nên không đủ để chặn admin duyệt)
        if (user.role != Role.TEACHER) throw ApiException.forbidden("FORBIDDEN", "Bạn không có quyền thực hiện thao tác này")

        // 1) Kiểm tra quyền TRƯỚC khi khóa dòng, để giảng viên lớp khác không khóa được đơn không phải của mình
        val classId = leaveRequests.findClassIdById(id) ?: throw notFound()
        try {
            guard.classForTeacher(classId, user)
        } catch (e: ApiException) {
            throw notFound() // không lộ đơn của lớp khác có tồn tại
        }
        val note = rawNote?.trim()?.takeIf { it.isNotEmpty() }
        if (!approve && note == null) throw ApiException.badRequest("NOTE_REQUIRED", "Từ chối đơn phải kèm ghi chú")

        // 2) Khóa dòng rồi đọc trạng thái mới nhất: chỉ đơn đang chờ mới xử lý được
        val request = leaveRequests.findForUpdate(id) ?: throw notFound()
        if (request.status != LeaveStatus.PENDING) {
            throw ApiException.conflict("LEAVE_NOT_PENDING", "Đơn đã được xử lý, không thể duyệt hoặc từ chối nữa")
        }

        val now = clock.instant()
        var attendanceFrom: AttendanceStatus? = null
        var attendanceTo: AttendanceStatus? = null
        var attendanceRecordId: Long? = null
        val sessionId = request.sessionId
        if (approve && sessionId != null) {
            // Cùng transaction với việc đổi trạng thái đơn: hoặc cả hai cùng thành công, hoặc cả hai rollback
            if (!members.existsByClassIdAndStudentId(request.classId, request.studentId)) {
                throw ApiException.conflict("STUDENT_NOT_IN_CLASS", "Sinh viên không còn thuộc lớp này")
            }
            // Khóa dòng PHIÊN (độc quyền) trước (X1): findForUpdate bên dưới trả null khi sinh viên chưa có bản ghi và khi đó không khóa được gì, nên tạo bản ghi EXCUSED
            // mới đua được với đóng phiên (ghi ABSENT trùng UNIQUE(session_id, student_id)) và với check-in. Thứ tự khóa: đơn nghỉ -> phiên -> bản ghi; không đường nào
            // khóa ngược (phiên rồi mới tới đơn nghỉ), nên không deadlock.
            sessions.findForUpdateById(sessionId)
            // Khóa dòng điểm danh: sửa tay hoặc đóng phiên cùng lúc thì lần lượt, "from" trong audit luôn đúng
            val existing = records.findForUpdate(sessionId, request.studentId)
            attendanceFrom = existing?.status
            val record = existing ?: AttendanceRecord(sessionId, request.studentId, AttendanceStatus.EXCUSED, CheckInMethod.MANUAL, now)
            record.status = AttendanceStatus.EXCUSED
            record.updatedAt = now
            records.save(record)
            attendanceTo = record.status
            attendanceRecordId = record.id
        }

        request.status = if (approve) LeaveStatus.APPROVED else LeaveStatus.REJECTED
        request.reviewNote = note
        request.reviewedBy = user.id
        request.reviewedAt = now
        leaveRequests.save(request)
        // Cùng transaction: báo cho sinh viên chủ đơn (dedup leave-decided:<id>); không kèm ghi chú của giảng viên
        notifications.leaveDecided(request, approve)

        // Chỉ ghi ID và trạng thái; không ghi lý do nghỉ hay nội dung ghi chú
        audit.log(
            if (approve) AuditAction.LEAVE_APPROVED else AuditAction.LEAVE_REJECTED, "LEAVE_REQUEST", request.id,
            mapOf(
                "classId" to request.classId, "studentId" to request.studentId, "sessionId" to request.sessionId,
                "leaveDate" to request.leaveDate?.toString(), "hasNote" to (note != null),
                "attendanceFrom" to attendanceFrom?.name, "attendanceTo" to attendanceTo?.name,
            ),
        )
        if (attendanceTo != null && attendanceFrom != attendanceTo) {
            // Như SessionService.adjust: sửa điểm danh luôn có dòng audit riêng với giá trị cũ và mới
            audit.log(
                AuditAction.ATTENDANCE_EDITED, "ATTENDANCE_RECORD", attendanceRecordId,
                mapOf(
                    "sessionId" to request.sessionId, "studentId" to request.studentId,
                    "from" to attendanceFrom?.name, "to" to attendanceTo.name, "reason" to "Duyệt đơn xin nghỉ #${request.id}",
                ),
            )
        }
        return toResponses(listOf(request)).single()
    }

    // Sinh viên: chỉ đơn của mình. Giảng viên/admin: đơn thuộc lớp mình được xem. Còn lại: 404.
    private fun loadVisible(id: Long, user: AuthUser): LeaveRequest {
        val request = leaveRequests.findById(id).orElseThrow { notFound() }
        if (user.role == Role.STUDENT) {
            if (request.studentId != user.id) throw notFound()
            // Đơn của lớp đã xóa mềm coi như không tồn tại (giảng viên/admin đã bị AccessGuard chặn ở nhánh dưới)
            if (classes.findByIdAndArchivedAtIsNull(request.classId) == null) throw notFound()
        } else {
            try {
                guard.classForTeacher(request.classId, user)
            } catch (e: ApiException) {
                throw notFound()
            }
        }
        return request
    }

    // Nếu transaction rollback (hoặc commit lỗi) thì xóa các file đã ghi, tránh để file mồ côi trên đĩa
    private fun deleteFilesIfNotCommitted(written: List<String>) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCompletion(status: Int) {
                if (status != TransactionSynchronization.STATUS_COMMITTED) written.toList().forEach(storage::delete)
            }
        })
    }

    private fun respond(page: Page<LeaveRequest>): PageResponse<LeaveRequestResponse> {
        val responses = toResponses(page.content)
        return PageResponse(responses, page.number, page.size, page.totalElements)
    }

    private fun toResponses(list: List<LeaveRequest>): List<LeaveRequestResponse> {
        if (list.isEmpty()) return emptyList()
        val files = attachments.findAllByLeaveRequestIdInOrderById(list.map { it.id!! }).groupBy { it.leaveRequestId }
        val students = users.findAllById(list.map { it.studentId }.distinct()).associateBy { it.id }
        val classNames = classes.findAllById(list.map { it.classId }.distinct()).associate { it.id to it.name }
        return list.map { r ->
            LeaveRequestResponse(
                id = r.id!!, classId = r.classId, className = classNames[r.classId],
                studentId = r.studentId, studentName = students[r.studentId]?.fullName, studentCode = students[r.studentId]?.studentCode,
                sessionId = r.sessionId, leaveDate = r.leaveDate, reason = r.reason, status = r.status,
                reviewNote = r.reviewNote, reviewedBy = r.reviewedBy, reviewedAt = r.reviewedAt, createdAt = r.createdAt,
                attachments = files[r.id].orEmpty().map { AttachmentResponse(it.id!!, it.originalName, it.contentType, it.sizeBytes) },
            )
        }
    }

    private fun pageable(page: Int, size: Int) =
        Paging.request(page, size, MAX_PAGE_SIZE, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")))

    // Khóa advisory theo sinh viên (hai số nguyên: vùng tên + id), tự nhả khi transaction kết thúc.
    // Vùng tên khác với khóa của AuditService nên không va chạm.
    // DÙNG pg_try_advisory_xact_lock (không chờ): request thứ hai của cùng một sinh viên bị 409 NGAY thay vì xếp hàng chờ khóa
    // trong khi vẫn giữ một connection DB (R7). Chờ khóa thì một người bấm gửi liên tục (hoặc cố tình) chiếm nhiều connection
    // của pool cho tới khi lượt đầu xong việc đọc và mã hóa tệp.
    private fun lockStudent(studentId: Long) {
        val acquired = entityManager.createNativeQuery("SELECT pg_try_advisory_xact_lock(:ns, :id)")
            .setParameter("ns", STUDENT_LOCK_NAMESPACE)
            .setParameter("id", (studentId xor (studentId ushr 32)).toInt())
            .singleResult as Boolean
        if (!acquired) {
            throw ApiException.conflict("LEAVE_SUBMIT_IN_PROGRESS", "Đơn xin nghỉ trước của bạn đang được xử lý, vui lòng thử lại sau vài giây")
        }
    }

    private fun notFound() = ApiException.notFound("Không tìm thấy đơn xin nghỉ")

    private fun alreadyPending() = ApiException.conflict("LEAVE_ALREADY_PENDING", "Bạn đã có một đơn đang chờ duyệt cho phiên/ngày này")

    private class DownloadMeta(val storedName: String, val fileName: String, val contentType: String)

    private companion object {
        val ZONE: ZoneId = ZoneId.of("Asia/Ho_Chi_Minh")
        const val MAX_PAGE_SIZE = 100
        const val DOWNLOAD_RETRY_AFTER_SECONDS = 2L
        const val STUDENT_LOCK_NAMESPACE = 4_173_002
        val PENDING_UNIQUE_INDEXES = listOf("uq_leave_one_pending_per_session", "uq_leave_one_pending_per_date")
    }
}

// Số chỗ tải sinh viên được dùng trong tổng `total`: chừa max(1, total/4) chỗ cho nhân viên khi total >= 2 (total = 1 thì không chia được, dùng chung).
internal fun studentShare(total: Int): Int {
    val t = total.coerceAtLeast(1)
    return if (t < 2) t else t - maxOf(1, t / 4)
}
