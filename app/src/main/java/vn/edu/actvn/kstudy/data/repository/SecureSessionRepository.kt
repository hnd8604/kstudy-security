package vn.edu.actvn.kstudy.data.repository

import org.json.JSONArray
import org.json.JSONObject
import vn.edu.actvn.kstudy.data.model.GeoLocation
import vn.edu.actvn.kstudy.data.remote.Api
import vn.edu.actvn.kstudy.data.remote.ApiClass
import vn.edu.actvn.kstudy.data.remote.ApiSession
import vn.edu.actvn.kstudy.data.remote.SessionCode
import vn.edu.actvn.kstudy.data.remote.StudentAttendance
import vn.edu.actvn.kstudy.data.remote.mapObjects

// Phiên điểm danh phía giảng viên qua backend: mã QR/PIN do SERVER sinh bằng HMAC (app không giữ bí mật nào)
class SecureSessionRepository {

    suspend fun classes(): List<ApiClass> = JSONArray(Api.client().get("classes")).mapObjects(ApiClass::from)

    suspend fun activeSession(classId: Long): ApiSession? =
        JSONArray(Api.client().get("classes/$classId/sessions")).mapObjects(ApiSession::from).firstOrNull { it.active }

    // Không có vị trí giảng viên thì phiên không kiểm tra vị trí (giảng viên được báo trước)
    suspend fun open(classId: Long, lateAfterMinutes: Int, durationMinutes: Int, location: GeoLocation?, radiusMeters: Int): ApiSession {
        val body = JSONObject()
            .put("durationMinutes", durationMinutes)
            .put("lateAfterMinutes", lateAfterMinutes)
            .put("requireLocation", location != null)
            .put("radiusMeters", radiusMeters)
        if (location != null) body.put("latitude", location.latitude).put("longitude", location.longitude)
        return ApiSession.from(JSONObject(Api.client().post("classes/$classId/sessions", body)))
    }

    suspend fun code(sessionId: Long): SessionCode = SessionCode.from(JSONObject(Api.client().get("sessions/$sessionId/code")))

    suspend fun records(sessionId: Long): List<StudentAttendance> =
        JSONArray(Api.client().get("sessions/$sessionId/records")).mapObjects(StudentAttendance::from)

    // Sửa tay có lý do bắt buộc; server ghi audit giá trị cũ/mới
    suspend fun adjust(sessionId: Long, studentId: Long, status: String, reason: String) {
        Api.client().put("sessions/$sessionId/records/$studentId", JSONObject().put("status", status).put("reason", reason))
    }

    suspend fun close(sessionId: Long) {
        Api.client().post("sessions/$sessionId/close")
    }
}
