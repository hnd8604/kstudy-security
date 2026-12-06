package vn.edu.actvn.kstudy.api.classroom

import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import vn.edu.actvn.kstudy.api.classroom.dto.AddMembersRequest
import vn.edu.actvn.kstudy.api.classroom.dto.ClassResponse
import vn.edu.actvn.kstudy.api.classroom.dto.CreateClassRequest
import vn.edu.actvn.kstudy.api.classroom.dto.StudentSummary
import vn.edu.actvn.kstudy.api.security.AuthUser

@RestController
@RequestMapping("/api/classes")
class ClassController(private val classService: ClassService) {
    // Mọi vai trò đều xem được lớp của mình; ClassService.listFor/get tự lọc theo vai trò (sinh viên: lớp mình học, giảng viên: lớp mình dạy)
    @GetMapping
    @PreAuthorize("hasAnyRole('STUDENT', 'TEACHER', 'ADMIN')")
    fun list(user: AuthUser): List<ClassResponse> = classService.listFor(user)

    @GetMapping("/{classId}")
    @PreAuthorize("hasAnyRole('STUDENT', 'TEACHER', 'ADMIN')")
    fun get(@PathVariable classId: Long, user: AuthUser): ClassResponse = classService.get(classId, user)

    // @PreAuthorize chặn sai vai trò; ClassService còn kiểm tra đúng giảng viên của lớp này (AccessGuard)
    @GetMapping("/{classId}/students")
    @PreAuthorize("hasAnyRole('TEACHER', 'ADMIN')")
    fun students(@PathVariable classId: Long, user: AuthUser): List<StudentSummary> = classService.students(classId, user)
}

@RestController
@RequestMapping("/api/admin/classes")
@PreAuthorize("hasRole('ADMIN')")
class AdminClassController(private val classService: ClassService) {
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun create(@Valid @RequestBody req: CreateClassRequest): ClassResponse = classService.create(req)

    @PostMapping("/{classId}/members")
    fun addMembers(@PathVariable classId: Long, @Valid @RequestBody req: AddMembersRequest): List<StudentSummary> =
        classService.addMembers(classId, req)

    @DeleteMapping("/{classId}/members/{studentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun removeMember(@PathVariable classId: Long, @PathVariable studentId: Long) = classService.removeMember(classId, studentId)
}
