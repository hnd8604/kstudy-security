package vn.edu.actvn.kstudy.data.repository

import org.json.JSONArray
import org.json.JSONObject
import vn.edu.actvn.kstudy.data.model.AttendanceRecord
import vn.edu.actvn.kstudy.data.model.ClassAttendanceData
import vn.edu.actvn.kstudy.data.model.CourseClass
import vn.edu.actvn.kstudy.data.remote.Api
import vn.edu.actvn.kstudy.data.remote.ApiClass
import vn.edu.actvn.kstudy.data.remote.ApiError
import vn.edu.actvn.kstudy.data.remote.ApiClassAttendance
import vn.edu.actvn.kstudy.data.remote.mapObjects
import vn.edu.actvn.kstudy.util.ApiDates

// Nguồn dữ liệu điểm danh thô phía sau thống kê, báo cáo và trợ lý AI; tất cả chỉ đọc
// trừ setAbsencePenalty. Là interface để ViewModel test được bằng bản giả trong bộ nhớ.
interface AttendanceDataSource {
    suspend fun getClassAttendance(classId: String): ClassAttendanceData?
    suspend fun getAttendanceForTeacher(teacherId: String): List<ClassAttendanceData>
    suspend fun getAttendanceForStudent(studentId: String): List<ClassAttendanceData>
    suspend fun getAllAttendance(): List<ClassAttendanceData>

    // Chỉ riêng các lớp, không kèm học sinh và điểm danh: thời khóa biểu chỉ cần vậy
    suspend fun getClassesForTeacher(teacherId: String): List<CourseClass>
    suspend fun getClassesForStudent(studentId: String): List<CourseClass>

    // Việc ghi duy nhất ở đây: mỗi buổi vắng trừ bao nhiêu điểm chuyên cần của lớp này.
    // Nó nằm cùng chỗ với dữ liệu mà nó làm thay đổi cách đọc.
    suspend fun setAbsencePenalty(classId: String, penalty: Double)
}

// Dữ liệu thống kê lấy từ GET /api/classes/{id}/attendance: server lọc theo vai trò (giảng viên: lớp mình dạy,
// sinh viên: chỉ chính mình, admin: mọi lớp) nên các hàm "ForTeacher/ForStudent/All" cùng đọc danh sách lớp
// của người đang đăng nhập rồi lấy dữ liệu từng lớp. teacherId/studentId chỉ để khớp chữ ký cũ.
class AttendanceStatsRepository : AttendanceDataSource {

    override suspend fun getClassAttendance(classId: String): ClassAttendanceData? = try {
        loadAttendance(apiId(classId))
    } catch (e: ApiError) {
        // 404: lớp không tồn tại, đã xóa hoặc không thuộc người này (server không phân biệt)
        if (e.httpStatus == 404) null else throw e
    }

    override suspend fun getAttendanceForTeacher(teacherId: String): List<ClassAttendanceData> = allMine()

    override suspend fun getAttendanceForStudent(studentId: String): List<ClassAttendanceData> = allMine()

    override suspend fun getAllAttendance(): List<ClassAttendanceData> = allMine()

    override suspend fun getClassesForTeacher(teacherId: String): List<CourseClass> = classes()

    override suspend fun getClassesForStudent(studentId: String): List<CourseClass> = classes()

    override suspend fun setAbsencePenalty(classId: String, penalty: Double) {
        Api.client().put("classes/${apiId(classId)}/absence-penalty", JSONObject().put("absencePenalty", penalty))
    }

    private suspend fun classes(): List<CourseClass> =
        JSONArray(Api.client().get("classes")).mapObjects(ApiClass::from).map { it.toCourseClass() }

    // Một yêu cầu cho mỗi 50 lớp (GET /api/attendance/overview) thay vì 1 + (số lớp) yêu cầu: admin nhiều lớp
    // không chạm giới hạn 120 yêu cầu/phút. Sinh viên chỉ nhận bản ghi của chính mình.
    private suspend fun allMine(): List<ClassAttendanceData> =
        fetchAllPagesOfSize("attendance/overview", OVERVIEW_PAGE_SIZE) { ApiClassAttendance.from(it) }.map { toData(it) }

    private suspend fun loadAttendance(classId: Long): ClassAttendanceData =
        toData(ApiClassAttendance.from(JSONObject(Api.client().get("classes/$classId/attendance"))))

    companion object {
        // Tối đa của server cho /api/attendance/overview
        private const val OVERVIEW_PAGE_SIZE = 50

        // Server chỉ trả bản ghi đã có; sinh viên chưa có bản ghi ở một buổi thì thiếu dòng (analyzer bỏ qua)
        internal fun toData(api: ApiClassAttendance): ClassAttendanceData {
            val students = api.students.map { it.toStudent() }
            val byId = students.associateBy { it.id }
            val records = api.records.map {
                val studentId = it.studentId.toString()
                val sessionId = it.sessionId.toString()
                AttendanceRecord(
                    id = "$sessionId-$studentId",
                    sessionId = sessionId,
                    studentId = studentId,
                    studentName = byId[studentId]?.name.orEmpty(),
                    studentCode = byId[studentId]?.studentCode.orEmpty(),
                    status = it.status,
                    timeMarked = ApiDates.timeOfDay(it.checkedInAt),
                )
            }
            return ClassAttendanceData(api.courseClass.toCourseClass(), students, api.sessions.map { it.toAttendanceSession() }, records)
        }
    }
}
