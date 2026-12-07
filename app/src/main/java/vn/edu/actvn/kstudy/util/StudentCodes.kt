package vn.edu.actvn.kstudy.util

import java.util.Locale

// Mã sinh viên không phân biệt hoa/thường: server chuẩn hóa về CHỮ HOA khi tạo, sửa, import và coi
// "sv001" với "SV001" là trùng. App chuẩn hóa giống vậy ngay từ lúc nhập để người dùng thấy đúng mã sẽ lưu.
object StudentCodes {

    // Locale.ROOT để không bị lệch theo ngôn ngữ máy (ví dụ "i" trong tiếng Thổ Nhĩ Kỳ)
    fun normalize(code: String): String = code.trim().uppercase(Locale.ROOT)

    fun sameCode(a: String, b: String): Boolean = normalize(a) == normalize(b)
}
