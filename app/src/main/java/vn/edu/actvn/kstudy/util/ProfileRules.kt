package vn.edu.actvn.kstudy.util

// Luật cho thông tin cá nhân của tài khoản, không phụ thuộc Android để test được
object ProfileRules {

    const val DATE_PATTERN = "dd/MM/yyyy"
    const val INVALID_EMAIL = "Email không đúng định dạng"
    const val INVALID_PHONE = "Số điện thoại không hợp lệ (9-15 chữ số, có thể bắt đầu bằng +)"

    val GENDERS = listOf("Nam", "Nữ", "Khác")
    val DEGREES = listOf("Cử nhân", "Kỹ sư", "Thạc sĩ", "Tiến sĩ")

    private val EMAIL = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+")

    const val INVALID_USERNAME = "Tên đăng nhập phải dài 3-50 ký tự, chỉ gồm chữ thường, số, dấu chấm, gạch dưới"
    private val USERNAME = Regex("^[a-z0-9._]{3,50}$")
    private val PHONE = Regex("^\\+?[0-9]{9,15}$")

    fun isValidUsername(username: String): Boolean = USERNAME.matches(username.trim())

    // Số điện thoại là tùy chọn; nếu có phải đúng luật của server (9-15 chữ số, có thể bắt đầu bằng +)
    fun isValidPhone(phone: String): Boolean = phone.isEmpty() || PHONE.matches(phone)

    // Email là tùy chọn: có thể để trống, còn lại phải đúng dạng địa chỉ
    fun isValidEmail(email: String): Boolean = email.isEmpty() || EMAIL.matches(email)
}
