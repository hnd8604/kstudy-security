package vn.edu.actvn.kstudy.api.attendance

import jakarta.persistence.Column
import jakarta.persistence.Convert
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import vn.edu.actvn.kstudy.api.crypto.EncryptedGeoPointConverter
import vn.edu.actvn.kstudy.api.crypto.GeoPoint
import java.time.Instant

enum class AttendanceStatus { PRESENT, LATE, ABSENT, EXCUSED }

enum class CheckInMethod { QR, PIN, MANUAL, AUTO }

@Entity
@Table(name = "attendance_sessions")
class AttendanceSession(
    @Column(name = "class_id", nullable = false) val classId: Long,
    @Column(name = "opened_by", nullable = false) val openedBy: Long,
    @Column(name = "opened_at", nullable = false) val openedAt: Instant,
    @Column(name = "expires_at", nullable = false) val expiresAt: Instant,
    @Column(name = "late_after_minutes", nullable = false) val lateAfterMinutes: Int,
    @Column(name = "require_location", nullable = false) val requireLocation: Boolean,
    // Vị trí lớp học (lấy từ điện thoại giảng viên lúc mở phiên), mã hóa AES-256-GCM
    @Convert(converter = EncryptedGeoPointConverter::class)
    @Column(name = "location_enc") val location: GeoPoint?,
    @Column(name = "radius_meters", nullable = false) val radiusMeters: Int,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null

    @Column(name = "closed_at")
    var closedAt: Instant? = null

    fun isActive(now: Instant) = closedAt == null && now.isBefore(expiresAt)
}

@Entity
@Table(name = "attendance_records")
class AttendanceRecord(
    @Column(name = "session_id", nullable = false) val sessionId: Long,
    @Column(name = "student_id", nullable = false) val studentId: Long,
    @Enumerated(EnumType.STRING) @Column(nullable = false) var status: AttendanceStatus,
    @Enumerated(EnumType.STRING) @Column(nullable = false) var method: CheckInMethod,
    @Column(name = "updated_at", nullable = false) var updatedAt: Instant,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null

    @Column(name = "checked_in_at")
    var checkedInAt: Instant? = null

    // Vị trí sinh viên lúc điểm danh: chỉ lưu khi phiên yêu cầu kiểm tra vị trí, và luôn mã hóa
    @Convert(converter = EncryptedGeoPointConverter::class)
    @Column(name = "location_enc")
    var location: GeoPoint? = null

    @Column(name = "distance_meters")
    var distanceMeters: Int? = null

    @Column(name = "device_id")
    var deviceId: Long? = null
}
