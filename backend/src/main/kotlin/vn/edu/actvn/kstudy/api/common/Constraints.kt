package vn.edu.actvn.kstudy.api.common

import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException

// Tên ràng buộc của lỗi toàn vẹn dữ liệu (để đổi lỗi đua nhau về đúng mã nghiệp vụ thay vì CONFLICT chung). Chỉ đọc tên, không đọc message của Postgres (chứa giá trị khóa).
object Constraints {
    // Chỉ mục duy nhất không phân biệt hoa/thường (V9) và UNIQUE gốc của V1: cả hai nghĩa là "mã sinh viên đã tồn tại"
    val STUDENT_CODE = setOf("uq_users_student_code_upper", "users_student_code_key")

    fun nameOf(e: DataIntegrityViolationException): String? =
        generateSequence<Throwable>(e) { it.cause }.filterIsInstance<ConstraintViolationException>().firstOrNull()?.constraintName

    fun isStudentCode(e: DataIntegrityViolationException): Boolean = nameOf(e) in STUDENT_CODE
}
