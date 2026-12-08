package vn.edu.actvn.kstudy.api.audit

import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import vn.edu.actvn.kstudy.api.common.PageResponse
import vn.edu.actvn.kstudy.api.common.Paging
import java.time.Instant

data class AuditLogResponse(
    val id: Long,
    val actorId: Long?,
    val actorUsername: String?,
    val action: String,
    val targetType: String?,
    val targetId: Long?,
    val details: String,
    val ip: String?,
    val createdAt: Instant,
)

@RestController
@RequestMapping("/api/admin/audit-logs")
@PreAuthorize("hasRole('ADMIN')")
class AuditController(
    private val repository: AuditLogRepository,
    private val auditService: AuditService,
) {
    @GetMapping
    fun list(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): PageResponse<AuditLogResponse> {
        val pageable = Paging.request(page, size, maxSize = 200)
        return PageResponse.of(repository.findAllByOrderByIdDesc(pageable)) {
            AuditLogResponse(it.id!!, it.actorId, it.actorUsername, it.action, it.targetType, it.targetId, it.details, it.ip, it.createdAt)
        }
    }

    // Kiểm tra toàn bộ chuỗi hash: phát hiện dòng log nào đã bị sửa/xóa trực tiếp trong database
    @GetMapping("/verify")
    fun verify(): ChainVerification = auditService.verifyChain()
}
