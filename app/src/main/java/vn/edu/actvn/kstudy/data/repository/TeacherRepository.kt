package vn.edu.actvn.kstudy.data.repository

import org.json.JSONArray
import org.json.JSONObject
import vn.edu.actvn.kstudy.data.model.AttendanceRecord
import vn.edu.actvn.kstudy.data.model.AttendanceSession
import vn.edu.actvn.kstudy.data.model.AttendanceStatus
import vn.edu.actvn.kstudy.data.model.CourseClass
import vn.edu.actvn.kstudy.data.model.Student
import vn.edu.actvn.kstudy.data.model.Teacher
import vn.edu.actvn.kstudy.data.remote.Api
import vn.edu.actvn.kstudy.data.remote.ApiClass
import vn.edu.actvn.kstudy.data.remote.ApiSession
import vn.edu.actvn.kstudy.data.remote.ApiStudentSummary
import vn.edu.actvn.kstudy.data.remote.ApiUser
import vn.edu.actvn.kstudy.data.remote.StudentAttendance
import vn.edu.actvn.kstudy.data.remote.mapObjects
import vn.edu.actvn.kstudy.util.ApiDates

// Phía giảng viên qua backend. Mở phiên và mã QR/PIN nằm ở SecureSessionRepository (server ký);
// ở đây chỉ đọc lớp, danh sách sinh viên, lịch sử phiên, bản ghi, và sửa tay có lý do (server ghi audit).
class TeacherRepository {

    // Hồ sơ của chính giảng viên đăng nhập (/api/me); userId chỉ để khớp chữ ký cũ
    suspend fun getTeacherByUserId(@Suppress("UNUSED_PARAMETER") userId: String): Teacher? =
        ApiUser.from(JSONObject(Api.client().get("me"))).toTeacher()

    // Server tự lọc: giảng viên chỉ thấy lớp mình dạy
    suspend fun getClassesForTeacher(@Suppress("UNUSED_PARAMETER") teacherId: String): List<CourseClass> =
        JSONArray(Api.client().get("classes")).mapObjects(ApiClass::from).map { it.toCourseClass() }

    suspend fun getStudentsForClass(classId: String): List<Student> =
        JSONArray(Api.client().get("classes/${apiId(classId)}/students"))
            .mapObjects(ApiStudentSummary::from).map { it.toStudent() }

    suspend fun closeAttendanceSession(sessionId: String) {
        Api.client().post("sessions/${apiId(sessionId)}/close")
    }

    // Chưa có bản ghi (phiên đang mở, chưa quét) hiện là vắng như trước đây
    suspend fun getRecordsForSession(sessionId: String): List<AttendanceRecord> {
        val rows = JSONArray(Api.client().get("sessions/${apiId(sessionId)}/records")).mapObjects(StudentAttendance::from)
        return rows.map {
            AttendanceRecord(
                id = "$sessionId-${it.studentId}",
                sessionId = sessionId,
                studentId = it.studentId.toString(),
                studentName = it.fullName,
                studentCode = it.studentCode,
                status = it.status ?: AttendanceStatus.ABSENT,
                timeMarked = ApiDates.timeOfDay(it.checkedInAt),
                method = it.method.orEmpty(),
            )
        }.sortedBy { it.studentName }
    }

    // Sửa tay: bắt buộc có lý do (3-500 ký tự), server ghi audit giá trị cũ/mới. App KHÔNG tự ghi trạng thái.
    suspend fun updateRecordStatus(sessionId: String, studentId: String, status: String, reason: String) {
        Api.client().put(
            "sessions/${apiId(sessionId)}/records/${apiId(studentId)}",
            JSONObject().put("status", status).put("reason", reason.trim())
        )
    }

    suspend fun getActiveSession(classId: String): AttendanceSession? =
        sessions(classId).firstOrNull { it.isActive }

    suspend fun getPastSessionsForClass(classId: String): List<AttendanceSession> =
        sessions(classId).filter { !it.isActive }

    private suspend fun sessions(classId: String): List<AttendanceSession> =
        JSONArray(Api.client().get("classes/${apiId(classId)}/sessions")).mapObjects(ApiSession::from).map { it.toAttendanceSession() }
}
