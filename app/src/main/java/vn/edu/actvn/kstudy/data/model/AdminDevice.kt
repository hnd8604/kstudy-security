package vn.edu.actvn.kstudy.data.model

// Một thiết bị của sinh viên như admin thấy (không có khóa công khai)
data class AdminDevice(
    val id: String,
    val userId: String,
    val username: String,
    val fullName: String,
    val studentCode: String,
    val name: String,
    val status: String, // PENDING / ACTIVE / REVOKED
    val createdAt: Long,
    val approvedAt: Long, // 0 nếu chưa được duyệt
)

object DeviceStatus {
    const val PENDING = "PENDING"
    const val ACTIVE = "ACTIVE"
    const val REVOKED = "REVOKED"

    fun label(status: String) = when (status) {
        PENDING -> "Chờ duyệt"
        ACTIVE -> "Đang dùng"
        REVOKED -> "Đã thu hồi"
        else -> status
    }
}
