package vn.edu.actvn.kstudy.util

import vn.edu.actvn.kstudy.data.model.GeoLocation
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

// Hằng số và kiểu dữ liệu quanh việc điểm danh theo vị trí. Việc CHẤP NHẬN hay TỪ CHỐI một lần quét (mã, thiết bị,
// khoảng cách, trạng thái đúng giờ/muộn) do SERVER quyết định; app không còn tự chấm điểm danh.
// Giữ không phụ thuộc Android để test được.
object CheckInRules {

    // Bán kính lớp học (mét) gửi lên khi mở phiên: sinh viên phải ở trong khoảng này quanh vị trí giảng viên
    const val MAX_DISTANCE_METERS = 100

    // Các lựa chọn đưa cho giáo viên khi mở phiên
    val LATE_OPTIONS_MINUTES = listOf(1, 5, 10, 15)
    const val DEFAULT_LATE_AFTER_MINUTES = 10

    // Vị trí hiện tại của máy. accuracyMeters là bán kính sai số máy tự báo cho vị trí
    // (0 khi không rõ); isMock là true khi vị trí đến từ app GPS giả.
    data class Position(
        val location: GeoLocation,
        val isMock: Boolean = false,
        val accuracyMeters: Float = 0f
    )

    // Khoảng cách đường tròn lớn (công thức haversine)
    fun distanceMeters(a: GeoLocation, b: GeoLocation): Double {
        val earthRadiusMeters = 6_371_000.0
        val dLat = Math.toRadians(b.latitude - a.latitude)
        val dLng = Math.toRadians(b.longitude - a.longitude)
        val h = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(a.latitude)) * cos(Math.toRadians(b.latitude)) * sin(dLng / 2).pow(2)
        return 2 * earthRadiusMeters * asin(sqrt(h))
    }
}
