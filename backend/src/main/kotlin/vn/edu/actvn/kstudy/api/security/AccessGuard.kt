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
@Component
class AccessGuard(
    private val classes: CourseClassRepository,
    private val members: ClassMemberRepository,
) {
    fun classForTeacher(classId: Long, user: AuthUser): CourseClass {
        val courseClass = classes.findById(classId).orElseThrow { classNotFound() }
        val allowed = user.isAdmin || (user.role == Role.TEACHER && courseClass.teacherId == user.id)
        if (!allowed) throw classNotFound()
        return courseClass
    }

    fun classForViewer(classId: Long, user: AuthUser): CourseClass {
        val courseClass = classes.findById(classId).orElseThrow { classNotFound() }
        val allowed = when (user.role) {
            Role.ADMIN -> true
            Role.TEACHER -> courseClass.teacherId == user.id
            Role.STUDENT -> members.existsByClassIdAndStudentId(classId, user.id)
        }
        if (!allowed) throw classNotFound()
        return courseClass
    }

    fun requireMember(classId: Long, studentId: Long) {
        if (!members.existsByClassIdAndStudentId(classId, studentId)) {
            throw ApiException.notFound("Sinh viên không thuộc lớp này")
        }
    }

    private fun classNotFound() = ApiException.notFound("Không tìm thấy lớp học")
}
