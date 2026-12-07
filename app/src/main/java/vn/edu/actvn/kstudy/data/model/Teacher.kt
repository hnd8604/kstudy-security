package vn.edu.actvn.kstudy.data.model

data class Teacher(
    val id: String = "",
    val userId: String = "",
    val name: String = "",
    val subject: String = "",
    val phone: String = "",
    val avatarUrl: String = "",
    val department: String = "",
    val degree: String = "",
    val personal: PersonalInfo = PersonalInfo(),
    // false: tài khoản đã bị admin khóa ("xóa" = khóa, lịch sử điểm danh được giữ lại)
    val enabled: Boolean = true,
    // Thời điểm mật khẩu tạm hết hạn (epoch ms); 0 nếu không có mật khẩu tạm đang chờ đổi
    val tempPasswordExpiresAt: Long = 0L
)
