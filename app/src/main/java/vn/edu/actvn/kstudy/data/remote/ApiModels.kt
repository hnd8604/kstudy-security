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
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("username", username).put("role", role.name).put("fullName", fullName)
        .put("studentCode", studentCode).put("email", email).put("phone", phone)
        .put("mustChangePassword", mustChangePassword)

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
        )
    }
}

data class ApiClass(val id: Long, val name: String, val academicYear: String, val room: String, val studentCount: Long) {
    companion object {
        fun from(o: JSONObject) = ApiClass(
            o.getLong("id"), o.optString("name"), o.optString("academicYear"), o.optStringOrEmpty("room"), o.optLong("studentCount"),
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
) {
    companion object {
        fun from(o: JSONObject) = ApiSession(
            o.getLong("id"), o.getLong("classId"), o.optString("expiresAt"), o.optInt("lateAfterMinutes"),
            o.optBoolean("requireLocation"), o.optInt("radiusMeters"), o.optBoolean("active"),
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
) {
    companion object {
        fun from(o: JSONObject) = StudentAttendance(
            o.getLong("studentId"), o.optString("fullName"), o.optStringOrEmpty("studentCode"),
            o.optStringOrNull("status"), o.optStringOrNull("checkedInAt"),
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

// org.json trả chuỗi "null" cho giá trị null với optString: tự xử lý
fun JSONObject.optStringOrNull(name: String): String? = if (isNull(name)) null else optString(name)
fun JSONObject.optStringOrEmpty(name: String): String = optStringOrNull(name).orEmpty()

fun <T> JSONArray.mapObjects(transform: (JSONObject) -> T): List<T> = (0 until length()).map { transform(getJSONObject(it)) }
