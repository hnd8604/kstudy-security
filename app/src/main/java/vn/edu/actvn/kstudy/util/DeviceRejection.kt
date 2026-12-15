package vn.edu.actvn.kstudy.util

// Thông báo cho sinh viên khi server từ chối điểm danh vì thiết bị (DEVICE_NOT_REGISTERED, hoặc BAD_SIGNATURE khi
// tài khoản còn một máy khác đang được duyệt: server kiểm chữ ký bằng khóa của máy kia nên không khớp).
// Giữ không phụ thuộc Android để test được.
object DeviceRejection {

    const val PENDING_MESSAGE = "Thiết bị đang chờ quản trị viên duyệt nên chưa điểm danh được."
    const val REVOKED_MESSAGE =
        "Thiết bị này đã bị thu hồi. Đã gửi yêu cầu đăng ký lại, vui lòng chờ quản trị viên duyệt."
    const val NOT_APPROVED_MESSAGE =
        "Thiết bị này đã bị thu hồi hoặc bị từ chối nên không điểm danh được. Hãy liên hệ quản trị viên."

    // Lý do khi server trả BAD_SIGNATURE. myStatus: trạng thái máy này trong GET /api/devices/me (danh sách chỉ gồm máy
    // chưa bị thu hồi), null khi máy không còn trong danh sách. Trả null khi máy vẫn đang được duyệt: lỗi không do duyệt
    // thiết bị, giữ nguyên thông báo của server.
    fun forBadSignature(myStatus: String?): String? = when (myStatus) {
        "ACTIVE" -> null
        "PENDING" -> PENDING_MESSAGE
        else -> NOT_APPROVED_MESSAGE
    }
}
