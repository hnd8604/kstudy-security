package vn.edu.actvn.kstudy.api.classroom

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import vn.edu.actvn.kstudy.api.attendance.AttendanceRecordRepository
import vn.edu.actvn.kstudy.api.attendance.AttendanceSessionRepository
import vn.edu.actvn.kstudy.api.attendance.dto.SessionResponse
import vn.edu.actvn.kstudy.api.classroom.dto.AttendanceRecordItem
import vn.edu.actvn.kstudy.api.classroom.dto.ClassAttendanceResponse
import vn.edu.actvn.kstudy.api.classroom.dto.StudentSummary
import vn.edu.actvn.kstudy.api.security.AccessGuard
import vn.edu.actvn.kstudy.api.security.AuthUser
import vn.edu.actvn.kstudy.api.user.Role
import java.time.Clock

// Dữ liệu điểm danh cả lớp để app tự tính thống kê/xuất Excel (GET /api/classes/{classId}/attendance).
// Quyền: giảng viên của lớp, admin, sinh viên thuộc lớp (AccessGuard.classForViewer: lớp khác/không tồn tại/đã xóa mềm đều 404).
// Sinh viên CHỈ nhận chính mình: `students` chỉ có họ và `records` chỉ có bản ghi của họ (lọc ở câu truy vấn theo id lấy từ token, không lọc sau).
// Không trả tọa độ, khoảng cách, thiết bị: DTO không có các trường đó.
@Service
class ClassAttendanceService(
    private val guard: AccessGuard,
    private val classService: ClassService,
    private val members: ClassMemberRepository,
    private val sessions: AttendanceSessionRepository,
    private val records: AttendanceRecordRepository,
    private val clock: Clock,
) {
    @Transactional(readOnly = true)
    fun get(classId: Long, user: AuthUser): ClassAttendanceResponse {
        val course = guard.classForViewer(classId, user)
        val now = clock.instant()
        val isStudent = user.role == Role.STUDENT
        val students = if (isStudent) {
            members.findStudents(classId).filter { it.id == user.id }
        } else {
            members.findStudents(classId)
        }
        val recordList = if (isStudent) records.findAllByClassIdAndStudentId(classId, user.id) else records.findAllByClassId(classId)
        return ClassAttendanceResponse(
            classInfo = classService.toResponse(course),
            students = students.map(StudentSummary::from),
            sessions = sessions.findAllByClassIdOrderByOpenedAtDesc(classId).map { SessionResponse.from(it, now) },
            records = recordList.map { AttendanceRecordItem(it.sessionId, it.studentId, it.status, it.method, it.checkedInAt) },
        )
    }
}
