package vn.edu.actvn.kstudy.api.notification

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

enum class NotificationType { SESSION_OPENED, ABSENCE, LEAVE_SUBMITTED, LEAVE_DECIDED }

// Chỉ server tạo (NotificationService, trong transaction của sự kiện). Nội dung chỉ gồm tên lớp, ngày, trạng thái: KHÔNG có lý do nghỉ hay ghi chú duyệt (dữ liệu đã mã hóa).
@Entity
@Table(name = "notifications")
class Notification(
    @Column(name = "user_id", nullable = false) val userId: Long,
    @Enumerated(EnumType.STRING) @Column(nullable = false) val type: NotificationType,
    @Column(nullable = false) val title: String,
    @Column(nullable = false) val body: String,
    @Column(name = "dedup_key", nullable = false) val dedupKey: String,
    @Column(name = "created_at", nullable = false) val createdAt: Instant,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null

    @Column(name = "read_at")
    var readAt: Instant? = null
}

// MỌI truy vấn theo người dùng đều có điều kiện user_id = :userId (id lấy từ AuthUser): không có đường nào đọc/sửa/xóa thông báo của người khác.
// Chỉ dùng tham số, không nối chuỗi SQL.
interface NotificationRepository : JpaRepository<Notification, Long> {
    @Query("select n from Notification n where n.userId = :userId order by n.id desc")
    fun findLatest(@Param("userId") userId: Long, pageable: Pageable): List<Notification>

    @Query("select n from Notification n where n.userId = :userId and n.id > :afterId order by n.id asc")
    fun findAfter(@Param("userId") userId: Long, @Param("afterId") afterId: Long, pageable: Pageable): List<Notification>

    fun countByUserIdAndReadAtIsNull(userId: Long): Long

    @Modifying(flushAutomatically = true)
    @Query("update Notification n set n.readAt = :now where n.userId = :userId and n.readAt is null and n.id in :ids")
    fun markRead(@Param("userId") userId: Long, @Param("ids") ids: Collection<Long>, @Param("now") now: Instant): Int

    @Modifying(flushAutomatically = true)
    @Query("update Notification n set n.readAt = :now where n.userId = :userId and n.readAt is null")
    fun markAllRead(@Param("userId") userId: Long, @Param("now") now: Instant): Int

    @Modifying(flushAutomatically = true)
    @Query("delete from Notification n where n.userId = :userId and n.id = :id")
    fun deleteOwned(@Param("userId") userId: Long, @Param("id") id: Long): Int

    @Modifying(flushAutomatically = true)
    @Query("delete from Notification n where n.userId = :userId")
    fun deleteAllOwned(@Param("userId") userId: Long): Int

    @Modifying(flushAutomatically = true)
    @Query("delete from Notification n where n.createdAt < :cutoff")
    fun deleteOlderThan(@Param("cutoff") cutoff: Instant): Int

    // ---- Tạo thông báo: INSERT ... ON CONFLICT DO NOTHING (tham số hóa). Trùng (user_id, dedup_key) thì bỏ qua lặng lẽ và KHÔNG làm hỏng transaction của sự kiện
    // (Postgres không hủy transaction khi ON CONFLICT DO NOTHING, khác với bắt lỗi UNIQUE). flushAutomatically: các thay đổi đang chờ của sự kiện được ghi xuống trước. ----

    // Mọi sinh viên của lớp
    @Modifying(flushAutomatically = true)
    @Query(
        """
        INSERT INTO notifications (user_id, type, title, body, dedup_key, created_at)
        SELECT m.student_id, :type, :title, :body, :dedupKey, :now FROM class_members m WHERE m.class_id = :classId
        ON CONFLICT (user_id, dedup_key) DO NOTHING
        """,
        nativeQuery = true,
    )
    fun insertForClassStudents(
        @Param("classId") classId: Long, @Param("type") type: String, @Param("title") title: String,
        @Param("body") body: String, @Param("dedupKey") dedupKey: String, @Param("now") now: Instant,
    ): Int

    // Sinh viên có bản ghi ABSENT của phiên
    @Modifying(flushAutomatically = true)
    @Query(
        """
        INSERT INTO notifications (user_id, type, title, body, dedup_key, created_at)
        SELECT r.student_id, :type, :title, :body, :dedupKey, :now FROM attendance_records r
        WHERE r.session_id = :sessionId AND r.status = 'ABSENT'
        ON CONFLICT (user_id, dedup_key) DO NOTHING
        """,
        nativeQuery = true,
    )
    fun insertForAbsentOfSession(
        @Param("sessionId") sessionId: Long, @Param("type") type: String, @Param("title") title: String,
        @Param("body") body: String, @Param("dedupKey") dedupKey: String, @Param("now") now: Instant,
    ): Int

    @Modifying(flushAutomatically = true)
    @Query(
        """
        INSERT INTO notifications (user_id, type, title, body, dedup_key, created_at)
        VALUES (:userId, :type, :title, :body, :dedupKey, :now)
        ON CONFLICT (user_id, dedup_key) DO NOTHING
        """,
        nativeQuery = true,
    )
    fun insertOne(
        @Param("userId") userId: Long, @Param("type") type: String, @Param("title") title: String,
        @Param("body") body: String, @Param("dedupKey") dedupKey: String, @Param("now") now: Instant,
    ): Int
}
