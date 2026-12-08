package vn.edu.actvn.kstudy.api.device

import org.hibernate.exception.ConstraintViolationException
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import vn.edu.actvn.kstudy.api.audit.AuditAction
import vn.edu.actvn.kstudy.api.audit.AuditService
import vn.edu.actvn.kstudy.api.common.ApiException
import vn.edu.actvn.kstudy.api.device.dto.AdminDeviceResponse
import vn.edu.actvn.kstudy.api.device.dto.DeviceResponse
import vn.edu.actvn.kstudy.api.device.dto.RegisterDeviceRequest
import vn.edu.actvn.kstudy.api.security.AuthUser
import vn.edu.actvn.kstudy.api.user.User
import vn.edu.actvn.kstudy.api.user.UserRepository
import java.time.Clock

// Mỗi tài khoản chỉ có 1 thiết bị ACTIVE. Đổi máy thì thiết bị mới ở trạng thái PENDING cho đến khi
// admin duyệt, để không ai tự ý chuyển tài khoản của bạn sang máy mình. Chỉ máy ĐẦU TIÊN của tài khoản (chưa từng có thiết bị nào, kể cả đã
// thu hồi) được tự kích hoạt: sau khi một máy bị thu hồi mà máy kế tiếp lại tự ACTIVE thì người biết mật khẩu điểm danh hộ được ngay (W1).
@Service
class DeviceService(
    private val devices: DeviceRepository,
    private val users: UserRepository,
    private val audit: AuditService,
    private val clock: Clock,
    txManager: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val registerTx = TransactionTemplate(txManager)

    // Khóa đang thuộc tài khoản khác (holderDeviceId = thiết bị đang giữ khóa, null khi chỉ biết qua chỉ mục duy nhất)
    private class KeyInUse(val holderDeviceId: Long?) : RuntimeException()

    // KHÔNG @Transactional: khóa bị từ chối vì thuộc tài khoản khác thì ghi audit SAU khi transaction đăng ký đã rollback
    // (như CheckInService: không lồng transaction, không giữ hai connection).
    fun register(user: AuthUser, req: RegisterDeviceRequest): DeviceResponse {
        val rejected = try {
            return registerTx.execute { registerInTx(user, req) }!!
        } catch (e: KeyInUse) {
            e.holderDeviceId
        } catch (e: DataIntegrityViolationException) {
            // Hai lượt đăng ký cùng khóa đồng thời: cả hai qua bước kiểm, lượt sau vấp chỉ mục uq_devices_key_in_use (V7).
            if (constraintName(e) != KEY_IN_USE_CONSTRAINT) throw e
            // Đọc lại (transaction mới, lượt kia đã commit) ai đang giữ khóa: chính người này (app gửi đăng ký hai lần,
            // vd. lúc đăng nhập và lúc điểm danh) thì trả thiết bị đó, không báo nhầm "của tài khoản khác".
            val holder = registerTx.execute {
                DeviceKeys.canonical(req.publicKey)?.let { key -> devices.findFirstByPublicKeyAndStatusNot(key, DeviceStatus.REVOKED) }
                    ?.let { it.id!! to it.userId }
            }
            if (holder != null && holder.second == user.id) {
                return registerTx.execute { DeviceResponse.from(devices.findById(holder.first).orElseThrow()) }!!
            }
            holder?.first
        }
        try {
            audit.log(AuditAction.DEVICE_KEY_REJECTED, "USER", user.id, mapOf("holderDeviceId" to rejected))
        } catch (auditError: Exception) {
            log.error("Không ghi được audit DEVICE_KEY_REJECTED cho người dùng {}", user.id, auditError)
        }
        throw ApiException.conflict("DEVICE_KEY_IN_USE", "Thiết bị này đã gắn với tài khoản khác. Liên hệ quản trị viên nếu cần đổi.")
    }

    private fun constraintName(e: DataIntegrityViolationException): String? =
        generateSequence<Throwable>(e) { it.cause }.filterIsInstance<ConstraintViolationException>().firstOrNull()?.constraintName

    private fun registerInTx(user: AuthUser, req: RegisterDeviceRequest): DeviceResponse {
        // Dạng chuẩn của khóa (base64 có đệm của SubjectPublicKeyInfo): cùng một khóa gửi dưới nhiều chuỗi (thiếu "=") vẫn chỉ là một
        val publicKey = DeviceKeys.canonical(req.publicKey)
            ?: throw ApiException.badRequest("INVALID_PUBLIC_KEY", "Khóa công khai phải là EC P-256, định dạng X.509 base64")
        val active = devices.findByUserIdAndStatus(user.id, DeviceStatus.ACTIVE)
        if (active?.publicKey == publicKey) return DeviceResponse.from(active) // đăng ký lại cùng khóa

        // Một khóa (một máy) chỉ gắn với một tài khoản: chặn đăng nhập tài khoản bạn trên máy mình để điểm danh hộ
        devices.findFirstByPublicKeyAndStatusNotAndUserIdNot(publicKey, DeviceStatus.REVOKED, user.id)?.let { throw KeyInUse(it.id) }

        // Gửi lại đúng khóa đang chờ duyệt: trả lại yêu cầu cũ, không tạo yêu cầu mới (và không vấp chỉ mục duy nhất)
        devices.findAllByUserIdAndStatus(user.id, DeviceStatus.PENDING).firstOrNull { it.publicKey == publicKey }
            ?.let { return DeviceResponse.from(it) }

        // Tính TRƯỚC khi xóa/lưu bất cứ gì: "chưa từng có thiết bị nào" (kể cả REVOKED) mới được tự ACTIVE
        val firstDevice = active == null && !devices.existsByUserId(user.id)

        // Chỉ giữ yêu cầu đổi máy mới nhất
        devices.deleteAll(devices.findAllByUserIdAndStatus(user.id, DeviceStatus.PENDING))

        val now = clock.instant()
        val device = Device(user.id, publicKey, req.name.trim(), if (firstDevice) DeviceStatus.ACTIVE else DeviceStatus.PENDING, now)
        if (firstDevice) device.approvedAt = now
        devices.save(device)
        audit.log(AuditAction.DEVICE_REGISTERED, "DEVICE", device.id, mapOf("status" to device.status.name))
        return DeviceResponse.from(device)
    }

    @Transactional(readOnly = true)
    fun mine(user: AuthUser): List<DeviceResponse> =
        devices.findAllByUserIdAndStatusNotOrderByCreatedAtDesc(user.id, DeviceStatus.REVOKED).map(DeviceResponse::from)

    fun requireActive(userId: Long): Device =
        devices.findByUserIdAndStatus(userId, DeviceStatus.ACTIVE)
            ?: throw ApiException.forbidden("DEVICE_NOT_REGISTERED", "Thiết bị chưa được đăng ký hoặc đang chờ duyệt")

    // ---- Dành cho admin ----

    @Transactional(readOnly = true)
    fun pending(): List<AdminDeviceResponse> = toAdmin(devices.findAllByStatusOrderByCreatedAt(DeviceStatus.PENDING))

    // Mọi thiết bị của một tài khoản (mới nhất trước, gồm cả REVOKED) cho màn duyệt: admin thấy máy ACTIVE hiện tại trước khi duyệt máy mới. Tài khoản không có: 404.
    @Transactional(readOnly = true)
    fun forUser(userId: Long): List<AdminDeviceResponse> {
        val owner = users.findById(userId).orElseThrow { ApiException.notFound("Không tìm thấy người dùng") }
        return devices.findAllByUserIdOrderByCreatedAtDescIdDesc(userId).map { AdminDeviceResponse.from(it, owner) }
    }

    // Một truy vấn lấy chủ máy cho cả danh sách (không N+1)
    private fun toAdmin(list: List<Device>): List<AdminDeviceResponse> {
        val owners: Map<Long?, User> = users.findAllById(list.map { it.userId }.distinct()).associateBy { it.id }
        return list.map { AdminDeviceResponse.from(it, owners[it.userId]) }
    }

    @Transactional
    fun approve(deviceId: Long): AdminDeviceResponse {
        // Khóa dòng như revoke (L3): duyệt và thu hồi cùng lúc thì lần lượt, máy vừa bị thu hồi không bị duyệt đè thành ACTIVE
        val device = devices.findForUpdateById(deviceId) ?: throw ApiException.notFound("Không tìm thấy thiết bị")
        if (device.status != DeviceStatus.PENDING) throw ApiException.conflict("NOT_PENDING", "Thiết bị không ở trạng thái chờ duyệt")

        val old = devices.findByUserIdAndStatus(device.userId, DeviceStatus.ACTIVE)
        if (old != null) {
            old.status = DeviceStatus.REVOKED
            // Ghi ngay xuống DB trước khi kích hoạt máy mới, vì chỉ mục UNIQUE chỉ cho 1 máy ACTIVE mỗi tài khoản
            devices.saveAndFlush(old)
        }
        device.status = DeviceStatus.ACTIVE
        device.approvedAt = clock.instant()
        audit.log(AuditAction.DEVICE_APPROVED, "DEVICE", device.id, mapOf("userId" to device.userId, "revokedDeviceId" to old?.id))
        return toAdmin(listOf(device)).single()
    }

    @Transactional
    fun revoke(deviceId: Long): AdminDeviceResponse {
        // Khóa dòng (FOR UPDATE): hai lượt thu hồi đồng thời không cùng thấy ACTIVE, lượt sau chờ rồi thấy REVOKED (I1)
        val device = devices.findForUpdateById(deviceId) ?: throw ApiException.notFound("Không tìm thấy thiết bị")
        // Đã thu hồi rồi thì không ghi audit DEVICE_REVOKED lần nữa (X6)
        if (device.status == DeviceStatus.REVOKED) {
            throw ApiException.conflict("DEVICE_ALREADY_REVOKED", "Thiết bị đã bị thu hồi trước đó")
        }
        device.status = DeviceStatus.REVOKED
        audit.log(AuditAction.DEVICE_REVOKED, "DEVICE", device.id, mapOf("userId" to device.userId))
        return toAdmin(listOf(device)).single()
    }

    companion object {
        private const val KEY_IN_USE_CONSTRAINT = "uq_devices_key_in_use"
    }
}
