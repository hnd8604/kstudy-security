package vn.edu.actvn.kstudy.util

import vn.edu.actvn.kstudy.data.model.LeaveRequest
import vn.edu.actvn.kstudy.data.model.LeaveStatus
import java.text.SimpleDateFormat
import java.util.Locale

// Luật của quy trình đơn xin nghỉ, kiểm trên máy trước khi gửi (server kiểm lại),
// không phụ thuộc Android để test được. Việc duyệt đơn và đổi điểm danh sang EXCUSED do server làm.
object LeaveRequestRules {

    const val DATE_PATTERN = "dd/MM/yyyy"
    const val MAX_REASON_LENGTH = 1000

    // Says what is wrong with a new request, or returns null when it can be sent.
    // `existing` are the requests this student already made for the same class.
    fun problemWith(date: String, reason: String, existing: List<LeaveRequest>): String? = when {
        !isValidDate(date) -> "Vui lòng chọn ngày xin nghỉ!"
        reason.isBlank() -> "Vui lòng nhập lý do xin nghỉ!"
        reason.trim().length > MAX_REASON_LENGTH -> "Lý do xin nghỉ quá dài (tối đa $MAX_REASON_LENGTH ký tự)!"
        // A rejected request may be sent again, e.g. with a better reason
        existing.any { it.date == date && it.status != LeaveStatus.REJECTED } ->
            "Bạn đã gửi đơn xin nghỉ cho ngày này rồi!"
        else -> null
    }

    // Requests still waiting for a decision first, then the most recent
    fun sorted(requests: List<LeaveRequest>): List<LeaveRequest> =
        requests.sortedWith(
            compareBy<LeaveRequest> { it.status != LeaveStatus.PENDING }.thenByDescending { it.createdAt }
        )

    private fun isValidDate(date: String): Boolean {
        if (!Regex("\\d{2}/\\d{2}/\\d{4}").matches(date)) return false
        return try {
            val format = SimpleDateFormat(DATE_PATTERN, Locale.US)
            format.isLenient = false
            format.parse(date) != null
        } catch (e: Exception) {
            false
        }
    }
}
