package vn.edu.actvn.kstudy.api.classroom

import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import vn.edu.actvn.kstudy.api.attendance.AttendanceRecordRepository
import vn.edu.actvn.kstudy.api.attendance.AttendanceSessionRepository
import vn.edu.actvn.kstudy.api.attendance.dto.SessionResponse
import vn.edu.actvn.kstudy.api.classroom.dto.AttendanceRecordItem
import vn.edu.actvn.kstudy.api.classroom.dto.ClassAttendanceResponse
import vn.edu.actvn.kstudy.api.common.PageResponse
import vn.edu.actvn.kstudy.api.common.Paging
import vn.edu.actvn.kstudy.api.security.AccessGuard
import vn.edu.actvn.kstudy.api.security.AuthUser
import vn.edu.actvn.kstudy.api.user.Role
import vn.edu.actvn.kstudy.api.user.UserRepository
import java.time.Clock

// Dữ liệu điểm danh để app tự tính thống kê/xuất Excel: một lớp (GET /api/classes/{classId}/attendance) hoặc nhiều lớp phân trang (GET /api/attendance/overview).
// Quyền: giảng viên của lớp, admin, sinh viên thuộc lớp (AccessGuard.classForViewer: lớp khác/không tồn tại/đã xóa mềm đều 404). Overview chỉ liệt kê đúng các lớp người gọi được xem
// (truy vấn theo vai trò và id lấy từ token), lớp đã xóa mềm không bao giờ có mặt.
// Sinh viên CHỈ nhận chính mình: `students` chỉ có họ và `records` chỉ có bản ghi của họ (lọc ở câu truy vấn theo id lấy từ token, không lọc sau).
// Không trả tọa độ, khoảng cách, thiết bị: DTO không có các trường đó.
// Mỗi trang dùng một số truy vấn CỐ ĐỊNH (lớp, tên giảng viên, sĩ số, thành viên, sinh viên, phiên, bản ghi) theo danh sách classId, không phụ thuộc số lớp (không N+1).
@Service
class ClassAttendanceService(
    private val guard: AccessGuard,
    private val classService: ClassService,
    private val classes: CourseClassRepository,
    private val members: ClassMemberRepository,
    private val users: UserRepository,
    private val sessions: AttendanceSessionRepository,
    private val records: AttendanceRecordRepository,
    private val clock: Clock,
) {
    @Transactional(readOnly = true)
    fun get(classId: Long, user: AuthUser): ClassAttendanceResponse = build(listOf(guard.classForViewer(classId, user)), user).single()

    @Transactional(readOnly = true)
    fun overview(page: Int, size: Int, user: AuthUser): PageResponse<ClassAttendanceResponse> {
        // Trần size THEO VAI TRÒ: mỗi lớp kèm toàn bộ phiên và bản ghi; giảng viên/admin thấy cả lớp nên mỗi trang chỉ 10 lớp, sinh viên chỉ có dữ liệu của mình nên 50
        val maxSize = if (user.role == Role.STUDENT) MAX_OVERVIEW_SIZE_STUDENT else MAX_OVERVIEW_SIZE_STAFF
        val pageable = Paging.request(page, size, maxSize, Sort.by("name").and(Sort.by("id")))
        val found = when (user.role) {
            Role.ADMIN -> classes.findAllByArchivedAtIsNull(pageable)
            Role.TEACHER -> classes.findAllByTeacherIdAndArchivedAtIsNull(user.id, pageable)
            Role.STUDENT -> classes.findPageForStudent(user.id, pageable)
        }
        val items = build(found.content, user)
        return PageResponse(items, found.number, found.size, found.totalElements)
    }

    private fun build(courses: List<CourseClass>, user: AuthUser): List<ClassAttendanceResponse> {
        if (courses.isEmpty()) return emptyList()
        val now = clock.instant()
        val ids = courses.map { it.id!! }
        val isStudent = user.role == Role.STUDENT

        val infos = classService.toResponses(courses).associateBy { it.id }
        val memberRows = if (isStudent) members.findAllByClassIdInAndStudentId(ids, user.id) else members.findAllByClassIdIn(ids)
        // Projection nhẹ (id, username, họ tên, mã SV): không nạp/giải mã cột nhạy cảm của cả nghìn sinh viên
        val studentsById = users.findSummariesByIds(memberRows.map { it.studentId }.distinct()).associateBy { it.id }
        val studentsByClass = memberRows.groupBy { it.classId }
            .mapValues { (_, rows) -> rows.mapNotNull { studentsById[it.studentId] }.sortedBy { it.username } }

        val sessionList = sessions.findAllByClassIdInOrderByOpenedAtDesc(ids)
        val sessionsByClass = sessionList.groupBy { it.classId }
        val classOfSession = sessionList.associate { it.id!! to it.classId }
        val recordList = if (isStudent) records.findAllByClassIdsForStudent(ids, user.id) else records.findAllByClassIds(ids)
        val recordsByClass = recordList.groupBy { classOfSession[it.sessionId] }

        return courses.map { c ->
            val id = c.id!!
            ClassAttendanceResponse(
                classInfo = infos.getValue(id),
                students = studentsByClass[id].orEmpty(),
                sessions = sessionsByClass[id].orEmpty().map { SessionResponse.from(it, now) },
                records = recordsByClass[id].orEmpty().map { AttendanceRecordItem(it.sessionId, it.studentId, it.status, it.method, it.checkedInAt) },
            )
        }
    }

    companion object {
        const val MAX_OVERVIEW_SIZE_STUDENT = 50
        const val MAX_OVERVIEW_SIZE_STAFF = 10
    }
}
