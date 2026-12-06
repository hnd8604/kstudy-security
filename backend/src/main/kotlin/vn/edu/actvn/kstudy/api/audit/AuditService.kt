package vn.edu.actvn.kstudy.api.audit

import jakarta.persistence.EntityManager
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import tools.jackson.databind.ObjectMapper
import vn.edu.actvn.kstudy.api.common.IpAddresses
import vn.edu.actvn.kstudy.api.crypto.Hashing
import vn.edu.actvn.kstudy.api.security.AuthUser
import java.time.Clock
import java.time.temporal.ChronoUnit

data class ChainVerification(val valid: Boolean, val checkedEntries: Long, val firstBrokenId: Long?)

// Ghi nhật ký các hành động nhạy cảm theo dạng hash chain:
//   hash(n) = SHA-256(hash(n-1) | nội dung dòng n)
// Ai đó có quyền vào database và sửa/xóa một dòng cũ thì mọi hash phía sau đều sai,
// và verifyChain() chỉ ra chính xác dòng đầu tiên bị can thiệp.
@Service
class AuditService(
    private val repository: AuditLogRepository,
    private val entityManager: EntityManager,
    private val mapper: ObjectMapper,
    private val clock: Clock,
) {
    // Ghi chung transaction với hành động: hành động bị rollback thì log cũng không còn.
    // Cần giữ lại dấu vết của một hành động bị từ chối (rollback)? Gọi hàm này SAU KHI transaction của hành động đã kết thúc
    // (khi đó nó tự mở transaction mới). TUYỆT ĐỐI không dùng REQUIRES_NEW lồng trong transaction đang mở: một request sẽ giữ
    // hai connection DB cùng lúc và cạn pool (xem CheckInService.checkIn).
    @Transactional
    fun log(
        action: AuditAction,
        targetType: String? = null,
        targetId: Long? = null,
        details: Map<String, Any?> = emptyMap(),
        actorId: Long? = AuthUser.current()?.id,
        actorUsername: String? = AuthUser.current()?.username,
    ) = append(action, targetType, targetId, details, actorId, actorUsername)

    private fun append(
        action: AuditAction,
        targetType: String?,
        targetId: Long?,
        details: Map<String, Any?>,
        actorId: Long?,
        actorUsername: String?,
    ) {
        // Khóa toàn cục trong transaction để hai request ghi cùng lúc không cùng nối vào một "dòng trước"
        entityManager.createNativeQuery("SELECT 1 FROM (SELECT pg_advisory_xact_lock(:key)) AS l")
            .setParameter("key", ADVISORY_LOCK_KEY)
            .singleResult

        val prevHash = repository.findTopByOrderByIdDesc()?.hash ?: GENESIS_HASH
        val createdAt = clock.instant().truncatedTo(ChronoUnit.MILLIS)
        val ip = currentIp()
        val entry = AuditLog(
            actorId = actorId,
            actorUsername = actorUsername?.take(50),
            action = action.name,
            targetType = targetType,
            targetId = targetId,
            details = mapper.writeValueAsString(details),
            ip = ip,
            createdAt = createdAt,
            prevHash = prevHash,
            hash = "",
        )
        repository.save(entry.withHash(computeHash(entry)))
    }

    // IP ghi vào audit là request.remoteAddr = IP của kết nối TCP. KHÔNG đọc X-Forwarded-For/Forwarded/X-Real-IP và Tomcat cũng không thay
    // remoteAddr bằng chúng (không còn proxy tin cậy, server.forward-headers-strategy = none): client không chọn được IP trong audit.
    // Vẫn chỉ ghi nếu đúng là địa chỉ IP; giá trị lạ (quá dài, có ký tự lạ như vùng "%eth0" của IPv6 link-local, tên miền) thì ghi null:
    // ghi audit không bao giờ được thất bại vì metadata, và cũng không tra DNS.
    private fun currentIp(): String? {
        val addr = (RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes)?.request?.remoteAddr
        return addr?.takeIf(IpAddresses::isLiteral)
    }

    @Transactional(readOnly = true)
    fun verifyChain(): ChainVerification {
        var expectedPrev = GENESIS_HASH
        var checked = 0L
        var page = 0
        while (true) {
            val batch = repository.findAllByOrderByIdAsc(PageRequest.of(page++, 500))
            for (entry in batch.content) {
                if (entry.prevHash != expectedPrev || entry.hash != computeHash(entry)) {
                    return ChainVerification(false, checked, entry.id)
                }
                expectedPrev = entry.hash
                checked++
            }
            if (!batch.hasNext()) return ChainVerification(true, checked, null)
        }
    }

    private fun computeHash(e: AuditLog): String = Hashing.sha256Hex(
        listOf(
            e.prevHash, e.actorId?.toString().orEmpty(), e.actorUsername.orEmpty(), e.action,
            e.targetType.orEmpty(), e.targetId?.toString().orEmpty(), e.details, e.ip.orEmpty(),
            e.createdAt.toEpochMilli().toString(),
        ).joinToString(SEPARATOR)
    )

    private fun AuditLog.withHash(hash: String) = AuditLog(
        actorId, actorUsername, action, targetType, targetId, details, ip, createdAt, prevHash, hash,
    )

    private companion object {
        const val ADVISORY_LOCK_KEY = 4_173_001L
        const val SEPARATOR = "\u001F"
        val GENESIS_HASH = "0".repeat(64)
    }
}
