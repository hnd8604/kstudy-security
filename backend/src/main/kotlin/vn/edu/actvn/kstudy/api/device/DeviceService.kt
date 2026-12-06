package vn.edu.actvn.kstudy.api.device

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import vn.edu.actvn.kstudy.api.audit.AuditAction
import vn.edu.actvn.kstudy.api.audit.AuditService
import vn.edu.actvn.kstudy.api.common.ApiException
import vn.edu.actvn.kstudy.api.device.dto.DeviceResponse
import vn.edu.actvn.kstudy.api.device.dto.RegisterDeviceRequest
import vn.edu.actvn.kstudy.api.security.AuthUser
import java.time.Clock

// Mỗi tài khoản chỉ có 1 thiết bị ACTIVE. Đổi máy thì thiết bị mới ở trạng thái PENDING cho đến khi
// admin duyệt, để không ai tự ý chuyển tài khoản của bạn sang máy mình. Chỉ máy ĐẦU TIÊN của tài khoản (chưa từng có thiết bị nào, kể cả đã
// thu hồi) được tự kích hoạt: sau khi một máy bị thu hồi mà máy kế tiếp lại tự ACTIVE thì người biết mật khẩu điểm danh hộ được ngay (W1).
@Service
class DeviceService(
    private val devices: DeviceRepository,
    private val audit: AuditService,
    private val clock: Clock,
) {
    @Transactional
    fun register(user: AuthUser, req: RegisterDeviceRequest): DeviceResponse {
        if (DeviceKeys.parsePublicKey(req.publicKey) == null) {
            throw ApiException.badRequest("INVALID_PUBLIC_KEY", "Khóa công khai phải là EC P-256, định dạng X.509 base64")
        }
        val active = devices.findByUserIdAndStatus(user.id, DeviceStatus.ACTIVE)
        if (active?.publicKey == req.publicKey) return DeviceResponse.from(active) // đăng ký lại cùng khóa

        // Tính TRƯỚC khi xóa/lưu bất cứ gì: "chưa từng có thiết bị nào" (kể cả REVOKED) mới được tự ACTIVE
        val firstDevice = active == null && !devices.existsByUserId(user.id)

        // Chỉ giữ yêu cầu đổi máy mới nhất
        devices.deleteAll(devices.findAllByUserIdAndStatus(user.id, DeviceStatus.PENDING))

        val now = clock.instant()
        val device = Device(user.id, req.publicKey, req.name.trim(), if (firstDevice) DeviceStatus.ACTIVE else DeviceStatus.PENDING, now)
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
    fun pending(): List<DeviceResponse> = devices.findAllByStatusOrderByCreatedAt(DeviceStatus.PENDING).map(DeviceResponse::from)

    @Transactional
    fun approve(deviceId: Long): DeviceResponse {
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
        return DeviceResponse.from(device)
    }

    @Transactional
    fun revoke(deviceId: Long): DeviceResponse {
        // Khóa dòng (FOR UPDATE): hai lượt thu hồi đồng thời không cùng thấy ACTIVE, lượt sau chờ rồi thấy REVOKED (I1)
        val device = devices.findForUpdateById(deviceId) ?: throw ApiException.notFound("Không tìm thấy thiết bị")
        // Đã thu hồi rồi thì không ghi audit DEVICE_REVOKED lần nữa (X6)
        if (device.status == DeviceStatus.REVOKED) {
            throw ApiException.conflict("DEVICE_ALREADY_REVOKED", "Thiết bị đã bị thu hồi trước đó")
        }
        device.status = DeviceStatus.REVOKED
        audit.log(AuditAction.DEVICE_REVOKED, "DEVICE", device.id, mapOf("userId" to device.userId))
        return DeviceResponse.from(device)
    }
}
