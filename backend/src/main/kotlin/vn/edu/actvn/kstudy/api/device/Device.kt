package vn.edu.actvn.kstudy.api.device

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

enum class DeviceStatus { ACTIVE, PENDING, REVOKED }

@Entity
@Table(name = "devices")
class Device(
    @Column(name = "user_id", nullable = false) val userId: Long,
    @Column(name = "public_key", nullable = false) val publicKey: String,
    @Column(nullable = false) val name: String,
    @Enumerated(EnumType.STRING) @Column(nullable = false) var status: DeviceStatus,
    @Column(name = "created_at", nullable = false) val createdAt: Instant,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null

    @Column(name = "approved_at")
    var approvedAt: Instant? = null
}

interface DeviceRepository : JpaRepository<Device, Long> {
    fun findByUserIdAndStatus(userId: Long, status: DeviceStatus): Device?
    fun findAllByUserIdAndStatus(userId: Long, status: DeviceStatus): List<Device>
    fun findAllByUserIdAndStatusNotOrderByCreatedAtDesc(userId: Long, status: DeviceStatus): List<Device>
    fun findAllByStatusOrderByCreatedAt(status: DeviceStatus): List<Device>
    fun findAllByUserIdOrderByCreatedAtDescIdDesc(userId: Long): List<Device>
    fun existsByUserId(userId: Long): Boolean
    fun findFirstByPublicKeyAndStatusNotAndUserIdNot(publicKey: String, status: DeviceStatus, userId: Long): Device?
    fun findFirstByPublicKeyAndStatusNot(publicKey: String, status: DeviceStatus): Device?

    // Đọc kèm khóa dòng cho thao tác đổi trạng thái của admin (I1)
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from Device d where d.id = :id")
    fun findForUpdateById(@Param("id") id: Long): Device?
}
