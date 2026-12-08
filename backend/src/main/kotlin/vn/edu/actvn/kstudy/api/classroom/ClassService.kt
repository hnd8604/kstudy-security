package vn.edu.actvn.kstudy.api.classroom

import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import vn.edu.actvn.kstudy.api.attendance.AttendanceSessionRepository
import vn.edu.actvn.kstudy.api.audit.AuditAction
import vn.edu.actvn.kstudy.api.audit.AuditService
import vn.edu.actvn.kstudy.api.classroom.dto.AddMembersRequest
import vn.edu.actvn.kstudy.api.classroom.dto.ClassResponse
import vn.edu.actvn.kstudy.api.classroom.dto.CreateClassRequest
import vn.edu.actvn.kstudy.api.classroom.dto.StudentSummary
import vn.edu.actvn.kstudy.api.classroom.dto.UpdateAbsencePenaltyRequest
import vn.edu.actvn.kstudy.api.common.ApiException
import vn.edu.actvn.kstudy.api.security.AccessGuard
import vn.edu.actvn.kstudy.api.security.AuthUser
import vn.edu.actvn.kstudy.api.user.Role
import vn.edu.actvn.kstudy.api.user.UserRepository
import java.time.Clock

@Service
class ClassService(
    private val classes: CourseClassRepository,
    private val members: ClassMemberRepository,
    private val sessions: AttendanceSessionRepository,
    private val users: UserRepository,
    private val guard: AccessGuard,
    private val audit: AuditService,
    private val clock: Clock,
    private val entityManager: EntityManager,
) {
    // Mỗi vai trò chỉ thấy đúng các lớp của mình
    @Transactional(readOnly = true)
    fun listFor(user: AuthUser): List<ClassResponse> {
        val list = when (user.role) {
            Role.ADMIN -> classes.findAllByArchivedAtIsNullOrderByName()
            Role.TEACHER -> classes.findAllByTeacherIdAndArchivedAtIsNullOrderByName(user.id)
            Role.STUDENT -> classes.findAllForStudent(user.id)
        }
        return toResponses(list)
    }

    @Transactional(readOnly = true)
    fun get(classId: Long, user: AuthUser): ClassResponse = toResponses(listOf(guard.classForViewer(classId, user))).single()

    @Transactional(readOnly = true)
    fun students(classId: Long, user: AuthUser): List<StudentSummary> {
        guard.classForTeacher(classId, user)
        return members.findStudents(classId).map(StudentSummary::from)
    }

    // ---- Dành cho admin ----

    @Transactional
    fun create(req: CreateClassRequest): ClassResponse {
        validateDates(req)
        val teacher = requireActiveTeacher(req.teacherId)
        val created = classes.save(
            CourseClass(
                req.name.trim(), req.academicYear.trim(), req.room?.trim()?.ifBlank { null }, teacher.id!!, clock.instant(),
                schedule = req.schedule.trim(), startDate = req.startDate, endDate = req.endDate,
            )
        )
        audit.log(AuditAction.CLASS_CREATED, "CLASS", created.id, mapOf("name" to created.name, "teacherId" to teacher.id))
        return toResponses(listOf(created)).single()
    }

    // Sửa lớp (admin). Khóa dòng lớp (FOR UPDATE) nên hai lượt sửa/xóa đồng thời chạy lần lượt và audit ghi đúng giá trị cũ.
    // Lớp đã xóa mềm hoặc không tồn tại: 404. Hệ số vắng (absencePenalty) KHÔNG đổi ở đây (có endpoint riêng, có audit riêng).
    @Transactional
    fun update(classId: Long, req: CreateClassRequest): ClassResponse {
        val course = classes.findActiveForUpdate(classId) ?: throw classNotFound()
        validateDates(req)
        val oldTeacherId = course.teacherId
        if (req.teacherId != oldTeacherId) requireActiveTeacher(req.teacherId)

        val changed = mutableListOf<String>()
        fun <T> set(field: String, old: T, new: T, apply: (T) -> Unit) {
            if (old != new) {
                apply(new)
                changed += field
            }
        }
        set("name", course.name, req.name.trim()) { course.name = it }
        set("academicYear", course.academicYear, req.academicYear.trim()) { course.academicYear = it }
        set("room", course.room, req.room?.trim()?.ifBlank { null }) { course.room = it }
        set("teacherId", course.teacherId, req.teacherId) { course.teacherId = it }
        set("schedule", course.schedule, req.schedule.trim()) { course.schedule = it }
        set("startDate", course.startDate, req.startDate) { course.startDate = it }
        set("endDate", course.endDate, req.endDate) { course.endDate = it }

        // Không đổi gì thì không ghi audit (tránh nhiễu nhật ký). Chỉ ghi TÊN các trường đã đổi (và id giảng viên cũ/mới), không ghi giá trị khác
        if (changed.isNotEmpty()) {
            val details = mutableMapOf<String, Any?>("fields" to changed)
            if (req.teacherId != oldTeacherId) {
                details["oldTeacherId"] = oldTeacherId
                details["newTeacherId"] = req.teacherId
            }
            audit.log(AuditAction.CLASS_UPDATED, "CLASS", classId, details)
        }
        return toResponses(listOf(course)).single()
    }

    // Xóa mềm: đặt archived_at. Lớp đang có phiên điểm danh chưa đóng thì 409 SESSION_OPEN (đóng phiên trước). Dữ liệu điểm danh cũ giữ lại cho audit.
    @Transactional
    fun archive(classId: Long) {
        val course = classes.findActiveForUpdate(classId) ?: throw classNotFound()
        if (sessions.findFirstByClassIdAndClosedAtIsNull(classId) != null) {
            throw ApiException.conflict("SESSION_OPEN", "Lớp đang có phiên điểm danh chưa đóng, hãy đóng phiên trước khi xóa lớp")
        }
        course.archivedAt = clock.instant()
        audit.log(AuditAction.CLASS_ARCHIVED, "CLASS", classId, mapOf("name" to course.name))
    }

    // Giảng viên của lớp hoặc admin chỉnh hệ số trừ điểm mỗi buổi vắng. AccessGuard trả 404 cho lớp của người khác/không tồn tại/đã xóa mềm.
    @Transactional
    fun updateAbsencePenalty(classId: Long, req: UpdateAbsencePenaltyRequest, user: AuthUser): ClassResponse {
        val course = guard.classForTeacher(classId, user)
        // Khóa dòng rồi nạp lại trạng thái mới nhất: "cũ" trong audit luôn đúng; lớp vừa bị xóa mềm trong lúc chờ thì 404
        entityManager.refresh(course, LockModeType.PESSIMISTIC_WRITE)
        if (course.archivedAt != null) throw classNotFound()
        val old = course.absencePenalty
        val new = req.absencePenalty!!.setScale(2)
        course.absencePenalty = new
        audit.log(AuditAction.CLASS_PENALTY_CHANGED, "CLASS", classId, mapOf("from" to old.toPlainString(), "to" to new.toPlainString()))
        return toResponses(listOf(course)).single()
    }

    @Transactional
    fun addMembers(classId: Long, req: AddMembersRequest): List<StudentSummary> {
        classes.findByIdAndArchivedAtIsNull(classId) ?: throw classNotFound()
        val ids = req.studentIds.distinct()
        val students = users.findAllById(ids)
        if (students.size != ids.size || students.any { it.role != Role.STUDENT }) {
            throw ApiException.badRequest("INVALID_STUDENTS", "Danh sách có tài khoản không tồn tại hoặc không phải sinh viên")
        }
        val added = students.filterNot { members.existsByClassIdAndStudentId(classId, it.id!!) }
        members.saveAll(added.map { ClassMember(classId, it.id!!) })
        audit.log(AuditAction.CLASS_MEMBER_ADDED, "CLASS", classId, mapOf("studentIds" to added.map { it.id }))
        return added.map(StudentSummary::from)
    }

    @Transactional
    fun removeMember(classId: Long, studentId: Long) {
        classes.findByIdAndArchivedAtIsNull(classId) ?: throw classNotFound()
        val member = members.findByClassIdAndStudentId(classId, studentId)
            ?: throw ApiException.notFound("Sinh viên không thuộc lớp này")
        members.delete(member)
        audit.log(AuditAction.CLASS_MEMBER_REMOVED, "CLASS", classId, mapOf("studentId" to studentId))
    }

    // Giảng viên phải là tài khoản TEACHER đang bật
    private fun requireActiveTeacher(teacherId: Long) =
        users.findById(teacherId).orElse(null)?.takeIf { it.role == Role.TEACHER && it.enabled }
            ?: throw ApiException.badRequest("INVALID_TEACHER", "Người phụ trách phải là tài khoản giảng viên đang hoạt động")

    // startDate/endDate cùng có hoặc cùng không, và startDate <= endDate (DB cũng có CHECK ck_classes_dates làm lưới đỡ)
    private fun validateDates(req: CreateClassRequest) {
        if ((req.startDate == null) != (req.endDate == null)) {
            throw ApiException.validation(mapOf("endDate" to "Ngày bắt đầu và ngày kết thúc phải cùng có hoặc cùng để trống"))
        }
        if (req.startDate != null && req.endDate != null && req.startDate.isAfter(req.endDate)) {
            throw ApiException.validation(mapOf("endDate" to "Ngày kết thúc phải sau hoặc bằng ngày bắt đầu"))
        }
    }

    private fun classNotFound() = ApiException.notFound("Không tìm thấy lớp học")

    // Dùng chung với ClassAttendanceService
    fun toResponse(course: CourseClass): ClassResponse = toResponses(listOf(course)).single()

    // Tên giảng viên và sĩ số lấy bằng MỘT truy vấn gộp cho cả danh sách (không N+1)
    fun toResponses(list: List<CourseClass>): List<ClassResponse> {
        if (list.isEmpty()) return emptyList()
        val teacherNames = users.findSummariesByIds(list.map { it.teacherId }.distinct()).associate { it.id to it.fullName }
        val counts = members.countByClassIds(list.map { it.id!! }).associate { it.classId to it.total }
        return list.map {
            ClassResponse(
                it.id!!, it.name, it.academicYear, it.room, it.teacherId, teacherNames[it.teacherId], counts[it.id!!] ?: 0L,
                it.schedule, it.startDate, it.endDate, it.absencePenalty,
            )
        }
    }
}
