package vn.edu.actvn.kstudy.api.classroom

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import vn.edu.actvn.kstudy.api.audit.AuditAction
import vn.edu.actvn.kstudy.api.audit.AuditService
import vn.edu.actvn.kstudy.api.classroom.dto.AddMembersRequest
import vn.edu.actvn.kstudy.api.classroom.dto.ClassResponse
import vn.edu.actvn.kstudy.api.classroom.dto.CreateClassRequest
import vn.edu.actvn.kstudy.api.classroom.dto.StudentSummary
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
    private val users: UserRepository,
    private val guard: AccessGuard,
    private val audit: AuditService,
    private val clock: Clock,
) {
    // Mỗi vai trò chỉ thấy đúng các lớp của mình
    @Transactional(readOnly = true)
    fun listFor(user: AuthUser): List<ClassResponse> {
        val list = when (user.role) {
            Role.ADMIN -> classes.findAllByOrderByName()
            Role.TEACHER -> classes.findAllByTeacherIdOrderByName(user.id)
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
        val teacher = users.findById(req.teacherId).orElse(null)
        if (teacher == null || teacher.role != Role.TEACHER) {
            throw ApiException.badRequest("INVALID_TEACHER", "Người phụ trách phải là tài khoản giảng viên")
        }
        val created = classes.save(CourseClass(req.name.trim(), req.academicYear.trim(), req.room?.trim(), teacher.id!!, clock.instant()))
        audit.log(AuditAction.CLASS_CREATED, "CLASS", created.id, mapOf("name" to created.name, "teacherId" to teacher.id))
        return toResponses(listOf(created)).single()
    }

    @Transactional
    fun addMembers(classId: Long, req: AddMembersRequest): List<StudentSummary> {
        classes.findById(classId).orElseThrow { ApiException.notFound("Không tìm thấy lớp học") }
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
        val member = members.findByClassIdAndStudentId(classId, studentId)
            ?: throw ApiException.notFound("Sinh viên không thuộc lớp này")
        members.delete(member)
        audit.log(AuditAction.CLASS_MEMBER_REMOVED, "CLASS", classId, mapOf("studentId" to studentId))
    }

    private fun toResponses(list: List<CourseClass>): List<ClassResponse> {
        val teacherNames = users.findAllById(list.map { it.teacherId }.distinct()).associate { it.id to it.fullName }
        return list.map {
            ClassResponse(it.id!!, it.name, it.academicYear, it.room, it.teacherId, teacherNames[it.teacherId], members.countByClassId(it.id!!))
        }
    }
}
