package vn.edu.actvn.kstudy.api.classroom

import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import vn.edu.actvn.kstudy.api.classroom.dto.ClassAttendanceResponse
import vn.edu.actvn.kstudy.api.common.PageResponse
import vn.edu.actvn.kstudy.api.security.AuthUser

// Tổng hợp điểm danh nhiều lớp trong một lần gọi (thay cho việc app gọi từng lớp). Mỗi người chỉ thấy các lớp của mình (xem ClassAttendanceService).
@RestController
@RequestMapping("/api/attendance")
class AttendanceOverviewController(private val classAttendance: ClassAttendanceService) {
    @GetMapping("/overview")
    @PreAuthorize("hasAnyRole('STUDENT', 'TEACHER', 'ADMIN')")
    fun overview(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
        user: AuthUser,
    ): PageResponse<ClassAttendanceResponse> = classAttendance.overview(page, size, user)
}
