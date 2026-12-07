package vn.edu.actvn.kstudy.data.model

data class Student(
    val id: String = "",
    val userId: String = "",
    val name: String = "",
    val studentCode: String = "",
    val className: String = "",
    val phone: String = "",
    val avatarUrl: String = "",
    val major: String = "",
    val personal: PersonalInfo = PersonalInfo(),
    // false: tài khoản đã bị admin khóa ("xóa" = khóa, lịch sử điểm danh được giữ lại)
    val enabled: Boolean = true
)
