package vn.edu.actvn.kstudy.data.remote

import org.json.JSONArray
import org.json.JSONObject
import vn.edu.actvn.kstudy.data.model.Role

// Dữ liệu nhận từ backend (chỉ các trường app dùng)

data class ApiUser(
    val id: Long,
    val username: String,
    val role: Role,
    val fullName: String,
    val studentCode: String,
    val email: String,
    val phone: String,
    val mustChangePassword: Boolean,
    // Bước 15: tài khoản bị khóa vẫn hiện trong danh sách của admin; hồ sơ mở rộng (rỗng khi chưa có)
    val enabled: Boolean = true,
    val gender: String = "", // MALE / FEMALE / OTHER
    val dateOfBirth: String = "", // ISO yyyy-MM-dd
    val address: String = "",
    val major: String = "",
    val className: String = "",
    val department: String = "",
    val degree: String = "",
    val subject: String = "",
    // ISO-8601; chỉ có ở /api/admin/users*, rỗng nếu không có mật khẩu tạm đang chờ đổi
    val temporaryPasswordExpiresAt: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("username", username).put("role", role.name).put("fullName", fullName)
        .put("studentCode", studentCode).put("email", email).put("phone", phone)
        .put("mustChangePassword", mustChangePassword).put("enabled", enabled)
        .put("gender", gender).put("dateOfBirth", dateOfBirth).put("address", address)
        .put("major", major).put("className", className).put("department", department)
        .put("degree", degree).put("subject", subject)

    companion object {
        fun from(o: JSONObject) = ApiUser(
            id = o.getLong("id"),
            username = o.getString("username"),
            role = runCatching { Role.valueOf(o.getString("role")) }.getOrDefault(Role.STUDENT),
            fullName = o.optString("fullName"),
            studentCode = o.optStringOrEmpty("studentCode"),
            email = o.optStringOrEmpty("email"),
            phone = o.optStringOrEmpty("phone"),
            mustChangePassword = o.optBoolean("mustChangePassword"),
            enabled = o.optBoolean("enabled", true),
            gender = o.optStringOrEmpty("gender"),
            dateOfBirth = o.optStringOrEmpty("dateOfBirth"),
            address = o.optStringOrEmpty("address"),
            major = o.optStringOrEmpty("major"),
            className = o.optStringOrEmpty("className"),
            department = o.optStringOrEmpty("department"),
            degree = o.optStringOrEmpty("degree"),
            subject = o.optStringOrEmpty("subject"),
            temporaryPasswordExpiresAt = o.optStringOrEmpty("temporaryPasswordExpiresAt"),
        )
    }
}

// Tài khoản vừa tạo / vừa đặt lại mật khẩu kèm mật khẩu tạm do server sinh (chỉ hiện một lần, không ghi log)
class ApiCreatedUser(val user: ApiUser, val temporaryPassword: String) {
    companion object {
        fun from(o: JSONObject) = ApiCreatedUser(ApiUser.from(o.getJSONObject("user")), o.getString("temporaryPassword"))
    }
}

data class ApiClass(
    val id: Long,
    val name: String,
    val academicYear: String,
    val room: String,
    val studentCount: Long,
    val teacherId: Long = 0,
    val teacherName: String = "",
    val schedule: String = "",
    val startDate: String = "", // ISO yyyy-MM-dd hoặc rỗng
    val endDate: String = "",
    val absencePenalty: Double = 1.0,
) {
    companion object {
        fun from(o: JSONObject) = ApiClass(
            id = o.getLong("id"),
            name = o.optString("name"),
            academicYear = o.optString("academicYear"),
            room = o.optStringOrEmpty("room"),
            studentCount = o.optLong("studentCount"),
            teacherId = o.optLong("teacherId"),
            teacherName = o.optStringOrEmpty("teacherName"),
            schedule = o.optStringOrEmpty("schedule"),
            startDate = o.optStringOrEmpty("startDate"),
            endDate = o.optStringOrEmpty("endDate"),
            absencePenalty = if (o.isNull("absencePenalty")) 1.0 else o.optDouble("absencePenalty", 1.0),
        )
    }
}

data class ApiSession(
    val id: Long,
    val classId: Long,
    val expiresAt: String,
    val lateAfterMinutes: Int,
    val requireLocation: Boolean,
    val radiusMeters: Int,
    val active: Boolean,
    val openedAt: String = "",
) {
    companion object {
        fun from(o: JSONObject) = ApiSession(
            o.getLong("id"), o.getLong("classId"), o.optString("expiresAt"), o.optInt("lateAfterMinutes"),
            o.optBoolean("requireLocation"), o.optInt("radiusMeters"), o.optBoolean("active"),
            o.optStringOrEmpty("openedAt"),
        )
    }
}

data class SessionCode(val qrToken: String, val pin: String, val validForSeconds: Long) {
    companion object {
        fun from(o: JSONObject) = SessionCode(o.getString("qrToken"), o.getString("pin"), o.optLong("validForSeconds", 15))
    }
}

data class StudentAttendance(
    val studentId: Long,
    val fullName: String,
    val studentCode: String,
    val status: String?, // null: chưa điểm danh
    val checkedInAt: String?,
    val method: String? = null,
) {
    companion object {
        fun from(o: JSONObject) = StudentAttendance(
            o.getLong("studentId"), o.optString("fullName"), o.optStringOrEmpty("studentCode"),
            o.optStringOrNull("status"), o.optStringOrNull("checkedInAt"), o.optStringOrNull("method"),
        )
    }
}

data class CheckInResult(val status: String, val checkedInAt: String) {
    companion object {
        fun from(o: JSONObject) = CheckInResult(o.getString("status"), o.optString("checkedInAt"))
    }
}

data class DeviceInfo(val id: Long, val status: String) {
    companion object {
        fun from(o: JSONObject) = DeviceInfo(o.getLong("id"), o.getString("status"))
    }
}

// Một dòng điểm danh trong GET /api/classes/{id}/attendance (không có tọa độ/thiết bị)
data class ApiAttendanceRecord(val sessionId: Long, val studentId: Long, val status: String, val checkedInAt: String?) {
    companion object {
        fun from(o: JSONObject) = ApiAttendanceRecord(
            o.getLong("sessionId"), o.getLong("studentId"), o.optString("status"), o.optStringOrNull("checkedInAt"),
        )
    }
}

class ApiStudentSummary(val id: Long, val username: String, val fullName: String, val studentCode: String) {
    companion object {
        fun from(o: JSONObject) = ApiStudentSummary(
            o.getLong("id"), o.optStringOrEmpty("username"), o.optString("fullName"), o.optStringOrEmpty("studentCode"),
        )
    }
}

// GET /api/classes/{id}/attendance: mọi thứ app cần để tự tính thống kê và xuất Excel
class ApiClassAttendance(
    val courseClass: ApiClass,
    val students: List<ApiStudentSummary>,
    val sessions: List<ApiSession>,
    val records: List<ApiAttendanceRecord>,
) {
    companion object {
        fun from(o: JSONObject) = ApiClassAttendance(
            ApiClass.from(o.getJSONObject("class")),
            o.optJSONArray("students")?.mapObjects(ApiStudentSummary::from).orEmpty(),
            o.optJSONArray("sessions")?.mapObjects(ApiSession::from).orEmpty(),
            o.optJSONArray("records")?.mapObjects(ApiAttendanceRecord::from).orEmpty(),
        )
    }
}

class ApiActiveSession(val sessionId: Long, val classId: Long, val className: String, val openedAt: String)

// GET /api/admin/stats
class ApiStats(val students: Int, val teachers: Int, val classes: Int, val activeSessions: List<ApiActiveSession>) {
    companion object {
        fun from(o: JSONObject) = ApiStats(
            o.optInt("students"), o.optInt("teachers"), o.optInt("classes"),
            o.optJSONArray("activeSessions")?.mapObjects {
                ApiActiveSession(it.optLong("sessionId"), it.optLong("classId"), it.optString("className"), it.optStringOrEmpty("openedAt"))
            }.orEmpty(),
        )
    }
}

class ApiNotification(val id: Long, val type: String, val title: String, val body: String, val createdAt: String, val read: Boolean) {
    companion object {
        fun from(o: JSONObject) = ApiNotification(
            o.getLong("id"), o.optString("type"), o.optString("title"), o.optString("body"),
            o.optString("createdAt"), o.optBoolean("read"),
        )
    }
}

class ApiNotificationPage(val items: List<ApiNotification>, val unread: Int) {
    companion object {
        fun from(o: JSONObject) = ApiNotificationPage(
            o.optJSONArray("items")?.mapObjects(ApiNotification::from).orEmpty(), o.optInt("unread"),
        )
    }
}

class ApiAttachment(val id: Long, val fileName: String, val contentType: String, val sizeBytes: Long) {
    companion object {
        fun from(o: JSONObject) = ApiAttachment(o.getLong("id"), o.optString("fileName"), o.optString("contentType"), o.optLong("sizeBytes"))
    }
}

class ApiLeaveRequest(
    val id: Long,
    val classId: Long,
    val studentId: Long,
    val studentName: String,
    val studentCode: String,
    val sessionId: Long?,
    val leaveDate: String?, // ISO
    val reason: String,
    val status: String,
    val reviewNote: String?,
    val createdAt: String,
    val attachments: List<ApiAttachment>,
) {
    companion object {
        fun from(o: JSONObject) = ApiLeaveRequest(
            id = o.getLong("id"),
            classId = o.getLong("classId"),
            studentId = o.optLong("studentId"),
            studentName = o.optStringOrEmpty("studentName"),
            studentCode = o.optStringOrEmpty("studentCode"),
            sessionId = if (o.isNull("sessionId")) null else o.optLong("sessionId"),
            leaveDate = o.optStringOrNull("leaveDate"),
            reason = o.optStringOrEmpty("reason"),
            status = o.optString("status"),
            reviewNote = o.optStringOrNull("reviewNote"),
            createdAt = o.optStringOrEmpty("createdAt"),
            attachments = o.optJSONArray("attachments")?.mapObjects(ApiAttachment::from).orEmpty(),
        )
    }
}

// Danh sách phân trang { items, page, size, totalItems }
class ApiPage<T>(val items: List<T>, val page: Int, val size: Int, val totalItems: Long)

// org.json trả chuỗi "null" cho giá trị null với optString: tự xử lý
fun JSONObject.optStringOrNull(name: String): String? = if (isNull(name)) null else optString(name)
fun JSONObject.optStringOrEmpty(name: String): String = optStringOrNull(name).orEmpty()

fun <T> JSONArray.mapObjects(transform: (JSONObject) -> T): List<T> = (0 until length()).map { transform(getJSONObject(it)) }

// AdminDeviceResponse = DeviceResponse + thông tin chủ máy (GET /api/admin/devices/pending, /api/admin/users/{id}/devices)
class ApiAdminDevice(
    val id: Long,
    val userId: Long,
    val name: String,
    val status: String,
    val createdAt: String,
    val username: String,
    val fullName: String,
    val studentCode: String,
    val approvedAt: String,
) {
    companion object {
        fun from(o: JSONObject) = ApiAdminDevice(
            o.getLong("id"), o.optLong("userId"), o.optString("name"), o.optString("status"),
            o.optStringOrEmpty("createdAt"), o.optStringOrEmpty("username"), o.optStringOrEmpty("fullName"),
            o.optStringOrEmpty("studentCode"), o.optStringOrEmpty("approvedAt"),
        )
    }
}
