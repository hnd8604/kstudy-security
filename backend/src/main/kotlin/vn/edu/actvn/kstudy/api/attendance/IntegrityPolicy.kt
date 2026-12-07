package vn.edu.actvn.kstudy.api.attendance

import org.springframework.stereotype.Component
import vn.edu.actvn.kstudy.api.attendance.dto.CheckInRequest
import vn.edu.actvn.kstudy.api.common.ApiException
import vn.edu.actvn.kstudy.api.config.AppProperties

// Chính sách với thiết bị đáng ngờ (root, emulator, Developer Options).
//
// Lưu ý khi viết báo cáo: các cờ rooted/emulator do APP tự báo. Người dùng có Frida/Magisk có thể sửa app
// để luôn báo "false", nên đây chỉ là lớp phòng thủ phụ, chặn được người dùng phổ thông.
//
// Lớp phòng thủ chính là Google Play Integrity API: app xin một integrityToken từ Google Play, gửi lên server,
// server gọi API decodeIntegrityToken của Google để đọc kết quả (thiết bị có đạt chuẩn không, app có đúng
// bản phát hành không). Kết quả do Google ký nên app không giả được. Cần tài khoản Google Cloud và app
// phát hành qua Google Play; khi có, triển khai ở hàm verifyPlayIntegrity() bên dưới.
@Component
class IntegrityPolicy(private val props: AppProperties) {

    fun check(req: CheckInRequest) {
        if (props.security.rejectDeveloperOptions && req.developerOptions) {
            throw ApiException.forbidden("DEVELOPER_OPTIONS", "Hãy tắt Tùy chọn nhà phát triển và gỡ lỗi USB rồi điểm danh lại")
        }
        if (!props.security.rejectCompromisedDevice) return
        if (req.rooted || req.emulator) {
            throw ApiException.forbidden("COMPROMISED_DEVICE", "Không thể điểm danh trên thiết bị đã root hoặc máy ảo")
        }
        verifyPlayIntegrity(req.integrityToken)
    }

    @Suppress("UNUSED_PARAMETER")
    private fun verifyPlayIntegrity(integrityToken: String?) {
        // TODO: gọi https://playintegrity.googleapis.com/v1/<package>:decodeIntegrityToken
        //  rồi kiểm tra deviceIntegrity.deviceRecognitionVerdict có MEETS_DEVICE_INTEGRITY,
        //  appIntegrity.appRecognitionVerdict == PLAY_RECOGNIZED, và requestDetails.nonce khớp yêu cầu này.
    }
}
