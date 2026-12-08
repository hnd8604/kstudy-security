package vn.edu.actvn.kstudy.api.attendance

import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import vn.edu.actvn.kstudy.api.attendance.dto.AdjustRecordRequest
import vn.edu.actvn.kstudy.api.attendance.dto.CheckInRequest
import vn.edu.actvn.kstudy.api.attendance.dto.CheckInResponse
import vn.edu.actvn.kstudy.api.attendance.dto.HistoryItem
import vn.edu.actvn.kstudy.api.attendance.dto.OpenSessionRequest
import vn.edu.actvn.kstudy.api.attendance.dto.SessionCodeResponse
import vn.edu.actvn.kstudy.api.attendance.dto.SessionResponse
import vn.edu.actvn.kstudy.api.attendance.dto.StudentAttendance
import vn.edu.actvn.kstudy.api.security.AuthUser

@RestController
@RequestMapping("/api")
@PreAuthorize("hasAnyRole('TEACHER', 'ADMIN')")
class SessionController(private val sessionService: SessionService) {

    @PostMapping("/classes/{classId}/sessions")
    @ResponseStatus(HttpStatus.CREATED)
    fun open(@PathVariable classId: Long, @Valid @RequestBody req: OpenSessionRequest, user: AuthUser): SessionResponse =
        sessionService.open(classId, req, user)

    @GetMapping("/classes/{classId}/sessions")
    fun list(@PathVariable classId: Long, user: AuthUser): List<SessionResponse> = sessionService.listForClass(classId, user)

    // App giảng viên gọi lại mỗi khi mã hết hạn (khoảng 15 giây) để hiện QR/PIN mới
    @GetMapping("/sessions/{sessionId}/code")
    fun code(@PathVariable sessionId: Long, user: AuthUser): SessionCodeResponse = sessionService.currentCode(sessionId, user)

    @GetMapping("/sessions/{sessionId}/records")
    fun records(@PathVariable sessionId: Long, user: AuthUser): List<StudentAttendance> = sessionService.records(sessionId, user)

    @PutMapping("/sessions/{sessionId}/records/{studentId}")
    fun adjust(
        @PathVariable sessionId: Long,
        @PathVariable studentId: Long,
        @Valid @RequestBody req: AdjustRecordRequest,
        user: AuthUser,
    ): StudentAttendance = sessionService.adjust(sessionId, studentId, req, user)

    @PostMapping("/sessions/{sessionId}/close")
    fun close(@PathVariable sessionId: Long, user: AuthUser): SessionResponse = sessionService.close(sessionId, user)
}

@RestController
@RequestMapping("/api/attendance")
@PreAuthorize("hasRole('STUDENT')")
class CheckInController(private val checkInService: CheckInService) {

    @PostMapping("/check-in")
    fun checkIn(@Valid @RequestBody req: CheckInRequest, user: AuthUser): CheckInResponse = checkInService.checkIn(req, user)

    @GetMapping("/me")
    fun history(user: AuthUser): List<HistoryItem> = checkInService.history(user)
}
