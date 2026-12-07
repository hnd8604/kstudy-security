package vn.edu.actvn.kstudy.data.repository

import org.json.JSONArray
import org.json.JSONObject
import vn.edu.actvn.kstudy.data.model.AttendanceRecord
import vn.edu.actvn.kstudy.data.model.AttendanceStatus
import vn.edu.actvn.kstudy.data.model.CourseClass
import vn.edu.actvn.kstudy.data.model.Student
import vn.edu.actvn.kstudy.data.remote.Api
import vn.edu.actvn.kstudy.data.remote.ApiClass
import vn.edu.actvn.kstudy.data.remote.ApiClassAttendance
import vn.edu.actvn.kstudy.data.remote.ApiUser
import vn.edu.actvn.kstudy.data.remote.mapObjects
import vn.edu.actvn.kstudy.util.ApiDates

// Phía sinh viên qua backend. Điểm danh (quét QR/PIN) nằm ở CheckInRepository; ở đây chỉ ĐỌC:
// server chỉ trả cho sinh viên lớp và bản ghi của chính mình (AccessGuard).
class StudentRepository {

    // Hồ sơ của chính sinh viên đăng nhập (/api/me); studentId/userId chỉ để khớp chữ ký cũ
    suspend fun getStudentByUserId(@Suppress("UNUSED_PARAMETER") userId: String): Student? =
        ApiUser.from(JSONObject(Api.client().get("me"))).toStudent()

    suspend fun getClassesForStudent(@Suppress("UNUSED_PARAMETER") studentId: String): List<CourseClass> =
        JSONArray(Api.client().get("classes")).mapObjects(ApiClass::from).map { it.toCourseClass() }

    // Tỷ lệ đi học (%) của sinh viên trong một lớp: có mặt + muộn trên số bản ghi; chưa có bản ghi nào thì 100
    suspend fun getAttendanceRate(studentId: String, classId: String): Int {
        val data = ApiClassAttendance.from(JSONObject(Api.client().get("classes/${apiId(classId)}/attendance")))
        val own = data.records.filter { it.studentId.toString() == studentId }
        if (own.isEmpty()) return 100
        val attended = own.count { it.status == AttendanceStatus.PRESENT || it.status == AttendanceStatus.LATE }
        return attended * 100 / own.size
    }

    // Lịch sử điểm danh của sinh viên trong một lớp, buổi mới nhất trước.
    // timeMarked có dạng "07:35 (06/10/2026 07:31)": giờ quét và ngày giờ mở phiên (màn hình tách theo dấu ngoặc).
    suspend fun getAttendanceHistoryForStudentInClass(studentId: String, classId: String): List<AttendanceRecord> {
        val items = JSONArray(Api.client().get("attendance/me")).objects().filter { it.optLong("classId").toString() == classId }
        return items.sortedByDescending { ApiDates.instantToMillis(it.optString("sessionOpenedAt")) }.map {
            val sessionId = it.optLong("sessionId").toString()
            val opened = ApiDates.sessionDate(it.optString("sessionOpenedAt"))
            val checkedIn = if (it.isNull("checkedInAt")) null else it.optString("checkedInAt")
            AttendanceRecord(
                id = "$sessionId-$studentId",
                sessionId = sessionId,
                studentId = studentId,
                status = it.optString("status").ifEmpty { AttendanceStatus.ABSENT },
                timeMarked = "${ApiDates.timeOfDay(checkedIn)} ($opened)",
                method = it.optString("method"),
            )
        }
    }
}
