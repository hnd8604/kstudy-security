package vn.edu.actvn.kstudy.api.security

import org.springframework.stereotype.Component
import vn.edu.actvn.kstudy.api.classroom.ClassMemberRepository
import vn.edu.actvn.kstudy.api.classroom.CourseClass
import vn.edu.actvn.kstudy.api.classroom.CourseClassRepository
import vn.edu.actvn.kstudy.api.common.ApiException
import vn.edu.actvn.kstudy.api.user.Role

// Kiểm tra quyền SỞ HỮU dữ liệu (chống IDOR). @PreAuthorize chỉ biết vai trò ("là giảng viên"),
// còn ở đây kiểm tra "có phải giảng viên CỦA LỚP NÀY không". Service nào nhận classId/sessionId
// từ client đều phải gọi qua đây.
//
// Không có quyền thì trả 404 thay vì 403, để người dò không biết lớp đó có tồn tại hay không.
// Lớp đã xóa mềm (archived_at) coi như không tồn tại: mọi hàm dưới đây chỉ thấy lớp CHƯA xóa mềm (bước 15), kể cả với admin.
@Component
class AccessGuard(
    private val classes: CourseClassRepository,
    private val members: ClassMemberRepository,
) {
    fun classForTeacher(classId: Long, user: AuthUser): CourseClass {
        val courseClass = classes.findByIdAndArchivedAtIsNull(classId) ?: throw classNotFound()
        val allowed = user.isAdmin || (user.role == Role.TEACHER && courseClass.teacherId == user.id)
        if (!allowed) throw classNotFound()
        return courseClass
    }

    fun classForViewer(classId: Long, user: AuthUser): CourseClass {
        val courseClass = classes.findByIdAndArchivedAtIsNull(classId) ?: throw classNotFound()
        val allowed = when (user.role) {
            Role.ADMIN -> true
            Role.TEACHER -> courseClass.teacherId == user.id
            Role.STUDENT -> members.existsByClassIdAndStudentId(classId, user.id)
        }
        if (!allowed) throw classNotFound()
        return courseClass
    }

    fun requireMember(classId: Long, studentId: Long) {
        // Lớp đã xóa mềm: sinh viên không còn "thuộc" lớp (điểm danh/sửa điểm danh vào phiên của lớp đó trả 404)
        if (classes.findByIdAndArchivedAtIsNull(classId) == null || !members.existsByClassIdAndStudentId(classId, studentId)) {
            throw ApiException.notFound("Sinh viên không thuộc lớp này")
        }
    }

    private fun classNotFound() = ApiException.notFound("Không tìm thấy lớp học")
}
