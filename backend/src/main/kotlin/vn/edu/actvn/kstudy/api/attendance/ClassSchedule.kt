package vn.edu.actvn.kstudy.api.attendance

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime

// Lịch học của một lớp, phân tích từ chuỗi do app tạo: "Thứ 2, Thứ 5 (13:30-15:30)".
// Hàm thuần (không đọc đồng hồ, không đụng DB) để test đơn vị dễ. Bộ phân tích KHÔNG dùng regex: chỉ cắt chuỗi theo ký tự
// và đọc từng ký tự số, nên thời gian chạy tuyến tính theo độ dài đầu vào (đã bị chặn ở MAX_LENGTH).
class ClassSchedule private constructor(
    val days: Set<DayOfWeek>,
    val startMinute: Int, // phút tính từ 00:00
    val endMinute: Int,
) {
    // Cho phép khi: hôm nay là một ngày của lịch, giờ hiện tại (đến phút) trong [bắt đầu, kết thúc] gồm cả hai đầu (như app),
    // và ngày hôm nay trong [startDate, endDate] nếu có. `now` phải đã đổi sang múi giờ của trường (Asia/Ho_Chi_Minh).
    fun allows(now: LocalDateTime, startDate: LocalDate?, endDate: LocalDate?): Boolean {
        val today = now.toLocalDate()
        if (startDate != null && today.isBefore(startDate)) return false
        if (endDate != null && today.isAfter(endDate)) return false
        if (now.dayOfWeek !in days) return false
        val minuteOfDay = now.hour * 60 + now.minute
        return minuteOfDay in startMinute..endMinute
    }

    companion object {
        // Cột classes.schedule là VARCHAR(100) và DTO cũng giới hạn 100: dài hơn không phải lịch hợp lệ
        const val MAX_LENGTH = 100
        private const val MAX_DAY_TOKENS = 14 // 7 ngày, cho phép lặp

        private val DAY_NAMES: Map<String, DayOfWeek> = linkedMapOf(
            "thứ 2" to DayOfWeek.MONDAY,
            "thứ 3" to DayOfWeek.TUESDAY,
            "thứ 4" to DayOfWeek.WEDNESDAY,
            "thứ 5" to DayOfWeek.THURSDAY,
            "thứ 6" to DayOfWeek.FRIDAY,
            "thứ 7" to DayOfWeek.SATURDAY,
            "chủ nhật" to DayOfWeek.SUNDAY,
        )

        // null nếu rỗng, quá dài hoặc sai định dạng
        fun parse(text: String?): ClassSchedule? {
            if (text == null) return null
            if (text.length > MAX_LENGTH * 2) return null // chặn sớm trước cả khi chuẩn hóa/cắt khoảng trắng
            // NFC: "Thứ"/"Chủ" gõ dạng tổ hợp (NFD) từ bàn phím/hệ điều hành khác vẫn khớp tên ngày
            val s = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFC).trim()
            if (s.isEmpty() || s.length > MAX_LENGTH) return null

            val open = s.indexOf('(')
            if (open <= 0 || s.indexOf('(', open + 1) >= 0) return null
            val close = s.indexOf(')', open + 1)
            // Dấu ')' phải là ký tự cuối: không chấp nhận chữ thừa phía sau
            if (close != s.length - 1) return null

            val days = parseDays(s.substring(0, open)) ?: return null
            val (start, end) = parseRange(s.substring(open + 1, close)) ?: return null
            return ClassSchedule(days, start, end)
        }

        // Lịch của lớp có cho mở phiên lúc `now` không? Lịch rỗng/không phân tích được: không.
        fun isOpenAllowed(schedule: String?, startDate: LocalDate?, endDate: LocalDate?, now: LocalDateTime): Boolean =
            parse(schedule)?.allows(now, startDate, endDate) ?: false

        private fun parseDays(part: String): Set<DayOfWeek>? {
            val tokens = part.split(',')
            if (tokens.size > MAX_DAY_TOKENS) return null
            val days = HashSet<DayOfWeek>()
            for (token in tokens) {
                val name = token.trim().lowercase(java.util.Locale.ROOT)
                days += DAY_NAMES[name] ?: return null
            }
            return if (days.isEmpty()) null else days
        }

        // "HH:mm-HH:mm", bắt đầu < kết thúc
        private fun parseRange(part: String): Pair<Int, Int>? {
            val dash = part.indexOf('-')
            if (dash < 0 || part.indexOf('-', dash + 1) >= 0) return null
            val start = parseTime(part.substring(0, dash).trim()) ?: return null
            val end = parseTime(part.substring(dash + 1).trim()) ?: return null
            return if (start < end) start to end else null
        }

        // Đúng "HH:mm" (hai chữ số giờ 00-23, hai chữ số phút 00-59) -> phút trong ngày
        private fun parseTime(t: String): Int? {
            if (t.length != 5 || t[2] != ':') return null
            val h = twoDigits(t[0], t[1]) ?: return null
            val m = twoDigits(t[3], t[4]) ?: return null
            return if (h in 0..23 && m in 0..59) h * 60 + m else null
        }

        private fun twoDigits(a: Char, b: Char): Int? =
            if (a in '0'..'9' && b in '0'..'9') (a - '0') * 10 + (b - '0') else null
    }
}
