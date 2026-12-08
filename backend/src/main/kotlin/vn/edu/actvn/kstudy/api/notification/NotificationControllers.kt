package vn.edu.actvn.kstudy.api.notification

import jakarta.validation.Valid
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.stereotype.Component
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import vn.edu.actvn.kstudy.api.notification.dto.MarkReadRequest
import vn.edu.actvn.kstudy.api.notification.dto.NotificationListResponse
import vn.edu.actvn.kstudy.api.security.AuthUser

// Thông báo của CHÍNH MÌNH: id người dùng lấy từ token, không nhận từ client. Không có endpoint tạo thông báo (chỉ server tạo).
@RestController
@RequestMapping("/api/notifications")
@PreAuthorize("hasAnyRole('STUDENT', 'TEACHER', 'ADMIN')")
class NotificationController(private val notificationService: NotificationService) {
    @GetMapping
    fun list(
        user: AuthUser,
        @RequestParam(required = false) afterId: Long?,
        @RequestParam(required = false) limit: Int?,
    ): NotificationListResponse = notificationService.list(user, afterId, limit)

    @PostMapping("/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun markRead(user: AuthUser, @Valid @RequestBody req: MarkReadRequest) = notificationService.markRead(user, req)

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun deleteAll(user: AuthUser) = notificationService.deleteAll(user)

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(user: AuthUser, @PathVariable id: Long) = notificationService.delete(user, id)
}

// Mỗi ngày 03:30 (giờ Việt Nam) xóa thông báo cũ hơn 90 ngày. Theo mẫu SessionAutoCloser (@EnableScheduling ở KstudyApiApplication).
@Component
class NotificationCleaner(private val notificationService: NotificationService) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "0 30 3 * * *", zone = "Asia/Ho_Chi_Minh")
    fun run() {
        try {
            notificationService.purgeExpired()
        } catch (e: Exception) {
            // Lần sau chạy lại; chỉ ghi kiểu lỗi (không ghi message có thể chứa dữ liệu)
            log.warn("Không xóa được thông báo cũ (sẽ thử lại hôm sau): {}", e.javaClass.simpleName)
        }
    }
}
