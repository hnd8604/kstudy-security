package vn.edu.actvn.kstudy.api.leave

import jakarta.persistence.Column
import jakarta.persistence.Convert
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.LockModeType
import jakarta.persistence.Table
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import vn.edu.actvn.kstudy.api.crypto.EncryptedStringConverter
import java.time.Instant
import java.time.LocalDate

enum class LeaveStatus { PENDING, APPROVED, REJECTED }

@Entity
@Table(name = "leave_requests")
class LeaveRequest(
    @Column(name = "class_id", nullable = false) val classId: Long,
    @Column(name = "student_id", nullable = false) val studentId: Long,
    @Column(name = "session_id") val sessionId: Long?,
    @Column(name = "leave_date") val leaveDate: LocalDate?,
    // Lý do nghỉ là dữ liệu cá nhân: mã hóa AES-256-GCM khi ghi, giải mã khi đọc
    @Convert(converter = EncryptedStringConverter::class)
    @Column(name = "reason_enc", nullable = false) val reason: String,
    @Column(name = "created_at", nullable = false) val createdAt: Instant,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: LeaveStatus = LeaveStatus.PENDING

    @Convert(converter = EncryptedStringConverter::class)
    @Column(name = "review_note_enc")
    var reviewNote: String? = null

    @Column(name = "reviewed_by")
    var reviewedBy: Long? = null

    @Column(name = "reviewed_at")
    var reviewedAt: Instant? = null
}

@Entity
@Table(name = "leave_request_attachments")
class LeaveAttachment(
    @Column(name = "leave_request_id", nullable = false) val leaveRequestId: Long,
    // Tên file trên đĩa: UUID do server sinh
    @Column(name = "stored_name", nullable = false) val storedName: String,
    @Convert(converter = EncryptedStringConverter::class)
    @Column(name = "original_name_enc", nullable = false) val originalName: String,
    // Giá trị do server xác định từ magic bytes, không phải Content-Type client gửi
    @Column(name = "content_type", nullable = false) val contentType: String,
    @Column(name = "size_bytes", nullable = false) val sizeBytes: Long,
    @Column(name = "created_at", nullable = false) val createdAt: Instant,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null
}

interface LeaveRequestRepository : JpaRepository<LeaveRequest, Long> {
    // Đơn của chính sinh viên, KHÔNG gồm đơn của lớp đã xóa mềm (bước 15: lớp đó biến mất khỏi mọi danh sách)
    @Query(
        "select r from LeaveRequest r where r.studentId = :studentId " +
            "and exists (select 1 from CourseClass c where c.id = r.classId and c.archivedAt is null)"
    )
    fun findActiveByStudentId(@Param("studentId") studentId: Long, pageable: Pageable): Page<LeaveRequest>

    @Query(
        "select r from LeaveRequest r where r.studentId = :studentId and r.status = :status " +
            "and exists (select 1 from CourseClass c where c.id = r.classId and c.archivedAt is null)"
    )
    fun findActiveByStudentIdAndStatus(@Param("studentId") studentId: Long, @Param("status") status: LeaveStatus, pageable: Pageable): Page<LeaveRequest>
    fun findByClassId(classId: Long, pageable: Pageable): Page<LeaveRequest>
    fun findByClassIdAndStatus(classId: Long, status: LeaveStatus, pageable: Pageable): Page<LeaveRequest>

    fun existsByStudentIdAndSessionIdAndStatus(studentId: Long, sessionId: Long, status: LeaveStatus): Boolean
    fun existsByStudentIdAndClassIdAndLeaveDateAndStatus(studentId: Long, classId: Long, leaveDate: LocalDate, status: LeaveStatus): Boolean
    fun countByStudentIdAndClassIdAndStatus(studentId: Long, classId: Long, status: LeaveStatus): Long

    // Chỉ lấy classId (không nạp entity) để kiểm tra quyền TRƯỚC khi khóa dòng
    @Query("select r.classId from LeaveRequest r where r.id = :id")
    fun findClassIdById(@Param("id") id: Long): Long?

    // Khóa dòng: hai giảng viên (hoặc hai lần bấm) duyệt/từ chối cùng một đơn thì chỉ một bên thắng
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from LeaveRequest r where r.id = :id")
    fun findForUpdate(@Param("id") id: Long): LeaveRequest?
}

interface LeaveAttachmentRepository : JpaRepository<LeaveAttachment, Long> {
    fun findAllByLeaveRequestIdInOrderById(ids: Collection<Long>): List<LeaveAttachment>
    fun findByIdAndLeaveRequestId(id: Long, leaveRequestId: Long): LeaveAttachment?

    // Tổng byte tệp một sinh viên đã tải lên từ mốc `since` (mọi lớp, mọi trạng thái đơn): dùng cho hạn mức dung lượng
    @Query(
        "select coalesce(sum(a.sizeBytes), 0) from LeaveAttachment a, LeaveRequest r " +
            "where a.leaveRequestId = r.id and r.studentId = :studentId and a.createdAt >= :since"
    )
    fun sumBytesUploadedSince(@Param("studentId") studentId: Long, @Param("since") since: Instant): Long
}
