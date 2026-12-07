package vn.edu.actvn.kstudy.api.audit

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant

enum class AuditAction {
    LOGIN_SUCCESS, LOGIN_FAILED, ACCOUNT_LOCKED, REFRESH_TOKEN_REUSED, REFRESH_DENIED,
    PASSWORD_CHANGED, PASSWORD_RESET, PASSWORD_CHANGE_FAILED,
    USER_CREATED, USER_STATUS_CHANGED, PROFILE_UPDATED,
    DEVICE_REGISTERED, DEVICE_APPROVED, DEVICE_REVOKED, DEVICE_KEY_REJECTED,
    CLASS_CREATED, CLASS_MEMBER_ADDED, CLASS_MEMBER_REMOVED, CLASS_UPDATED, CLASS_ARCHIVED, CLASS_PENALTY_CHANGED,
    USER_UPDATED, USERS_IMPORTED,
    SESSION_OPENED, SESSION_CLOSED, ATTENDANCE_EDITED, CHECKIN_REJECTED,
    LEAVE_REQUESTED, LEAVE_APPROVED, LEAVE_REJECTED,
    // Dữ liệu sức khỏe: tải tệp minh chứng (mọi lần), xem đơn của người khác, và xem DANH SÁCH đơn của lớp (trả lý do nghỉ của nhiều sinh viên)
    LEAVE_ATTACHMENT_DOWNLOADED, LEAVE_VIEWED, LEAVE_LISTED,
}

// Bảng chỉ cho thêm (trigger trong V1__init.sql chặn UPDATE/DELETE), nên mọi trường đều không đổi sau khi tạo
@Entity
@Table(name = "audit_logs")
class AuditLog(
    @Column(name = "actor_id") val actorId: Long?,
    @Column(name = "actor_username") val actorUsername: String?,
    @Column(nullable = false) val action: String,
    @Column(name = "target_type") val targetType: String?,
    @Column(name = "target_id") val targetId: Long?,
    @Column(nullable = false) val details: String,
    val ip: String?,
    @Column(name = "created_at", nullable = false) val createdAt: Instant,
    @Column(name = "prev_hash", nullable = false) val prevHash: String,
    @Column(nullable = false) val hash: String,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null
}

interface AuditLogRepository : JpaRepository<AuditLog, Long> {
    fun findTopByOrderByIdDesc(): AuditLog?
    fun findAllByOrderByIdDesc(pageable: Pageable): Page<AuditLog>
    fun findAllByOrderByIdAsc(pageable: Pageable): Page<AuditLog>
}
