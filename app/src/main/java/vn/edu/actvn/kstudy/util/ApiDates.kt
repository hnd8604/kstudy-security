package vn.edu.actvn.kstudy.util

import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Date
import java.util.Locale

// Đổi ngày giờ giữa hợp đồng API (ISO-8601: ngày yyyy-MM-dd, thời điểm UTC) và dạng app hiển thị
// (dd/MM/yyyy, "dd/MM/yyyy HH:mm" theo múi giờ máy). Không phụ thuộc Android để test được.
object ApiDates {

    // STRICT: "31/02/2026" là ngày không tồn tại, không được tự lùi về 28/02
    private val APP_DATE: DateTimeFormatter =
        DateTimeFormatter.ofPattern("dd/MM/uuuu", Locale.US).withResolverStyle(java.time.format.ResolverStyle.STRICT)

    // "2026-12-04" -> "04/12/2026"; rỗng/null/sai định dạng -> ""
    fun isoToAppDate(iso: String?): String {
        if (iso.isNullOrBlank()) return ""
        return try {
            LocalDate.parse(iso.trim()).format(APP_DATE)
        } catch (e: DateTimeParseException) {
            ""
        }
    }

    // "04/12/2026" -> "2026-12-04"; rỗng hoặc ngày không tồn tại -> null (server nhận null là "không có ngày")
    fun appDateToIso(app: String?): String? {
        if (app.isNullOrBlank()) return null
        return try {
            LocalDate.parse(app.trim(), APP_DATE).toString()
        } catch (e: DateTimeParseException) {
            null
        }
    }

    // Thời điểm ISO-8601 -> epoch millis; 0 khi rỗng/sai (như SessionDates.toMillis)
    fun instantToMillis(iso: String?): Long {
        if (iso.isNullOrBlank()) return 0L
        return try {
            Instant.parse(iso.trim()).toEpochMilli()
        } catch (e: DateTimeParseException) {
            0L
        }
    }

    // Chuỗi ngày giờ của phiên điểm danh trong app: "dd/MM/yyyy HH:mm" theo múi giờ máy ("" khi không rõ)
    fun sessionDate(openedAtIso: String?): String {
        val millis = instantToMillis(openedAtIso)
        if (millis == 0L) return ""
        return SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(millis))
    }

    // Giờ điểm danh "HH:mm" theo múi giờ máy; "-" khi chưa điểm danh
    fun timeOfDay(iso: String?): String {
        val millis = instantToMillis(iso)
        if (millis == 0L) return "-"
        return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(millis))
    }

    // Giới tính: app hiển thị Nam/Nữ/Khác, server dùng MALE/FEMALE/OTHER
    fun genderToApi(app: String?): String? = when (app?.trim()) {
        "Nam" -> "MALE"
        "Nữ" -> "FEMALE"
        "Khác" -> "OTHER"
        else -> null
    }

    fun genderFromApi(api: String?): String = when (api) {
        "MALE" -> "Nam"
        "FEMALE" -> "Nữ"
        "OTHER" -> "Khác"
        else -> ""
    }
}
