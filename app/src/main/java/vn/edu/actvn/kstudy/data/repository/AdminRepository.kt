package vn.edu.actvn.kstudy.data.repository

import org.json.JSONArray
import org.json.JSONObject
import vn.edu.actvn.kstudy.data.model.CourseClass
import vn.edu.actvn.kstudy.data.model.Role
import vn.edu.actvn.kstudy.data.model.Student
import vn.edu.actvn.kstudy.data.model.Teacher
import vn.edu.actvn.kstudy.data.remote.Api
import vn.edu.actvn.kstudy.data.remote.ApiClass
import vn.edu.actvn.kstudy.data.remote.ApiCreatedUser
import vn.edu.actvn.kstudy.data.remote.ApiStats
import vn.edu.actvn.kstudy.data.remote.ApiStudentSummary
import vn.edu.actvn.kstudy.data.remote.ApiUser
import vn.edu.actvn.kstudy.data.remote.mapObjects
import vn.edu.actvn.kstudy.util.ApiDates
import vn.edu.actvn.kstudy.util.StudentCodes

// Tài khoản vừa tạo hoặc vừa đặt lại mật khẩu: mật khẩu tạm do SERVER sinh, chỉ hiện một lần cho admin chép.
// Không có toString để mật khẩu không lọt vào log/thông báo lỗi.
class TemporaryCredentials(val username: String, val fullName: String, val temporaryPassword: String)

// Số liệu dashboard admin (GET /api/admin/stats). activeSessions: (tên lớp, ngày giờ mở phiên)
class AdminStats(val students: Int, val teachers: Int, val classes: Int, val activeSessions: List<Pair<String, String>>)

// Quản trị người dùng và lớp học qua backend. Mọi hàm ném ApiError (thông báo tiếng Việt của server,
// ví dụ trùng email/mã sinh viên, lớp đang có phiên mở) thay vì trả false.
class AdminRepository {

    // --- ACCOUNTS ---

    // Server sinh mật khẩu tạm mới và bắt chủ tài khoản đổi ở lần đăng nhập sau; mật khẩu cũ không cần biết
    suspend fun resetPassword(userId: String, fullName: String): TemporaryCredentials {
        val json = JSONObject(Api.client().post("admin/users/${apiId(userId)}/reset-password"))
        // Phản hồi chỉ có temporaryPassword: tên đăng nhập lấy từ danh sách đã có ở màn hình
        return TemporaryCredentials("", fullName, json.getString("temporaryPassword"))
    }

    // Khóa hoặc mở khóa: "xóa" người dùng trên app = enabled=false (giữ lịch sử điểm danh và audit)
    suspend fun setAccountEnabled(userId: String, enabled: Boolean) {
        Api.client().put("admin/users/${apiId(userId)}/enabled", JSONObject().put("enabled", enabled))
    }

    // --- GIÁO VIÊN ---

    suspend fun getTeachers(): List<Teacher> = users(Role.TEACHER).map { it.toTeacher() }

    suspend fun addTeacher(username: String, teacher: Teacher): TemporaryCredentials {
        val body = JSONObject()
            .put("username", username.trim())
            .put("role", Role.TEACHER.name)
            .put("fullName", teacher.name.trim())
            .putPersonal(teacher.phone, teacher.personal)
            .putNullable("department", teacher.department)
            .putNullable("degree", teacher.degree)
            .putNullable("subject", teacher.subject)
        return created(Api.client().post("admin/users", body))
    }

    suspend fun updateTeacher(teacher: Teacher) {
        val body = JSONObject()
            .put("fullName", teacher.name.trim())
            .putPersonal(teacher.phone, teacher.personal)
            .putNullable("department", teacher.department)
            .putNullable("degree", teacher.degree)
            .putNullable("subject", teacher.subject)
        Api.client().put("admin/users/${apiId(teacher.userId)}", body)
    }

    suspend fun deleteTeacher(userId: String) = setAccountEnabled(userId, false)

    // --- HỌC SINH ---

    suspend fun getStudents(): List<Student> = users(Role.STUDENT).map { it.toStudent() }

    suspend fun addStudent(username: String, student: Student): TemporaryCredentials {
        val body = JSONObject()
            .put("username", username.trim())
            .put("role", Role.STUDENT.name)
            .put("fullName", student.name.trim())
            .putNullable("studentCode", StudentCodes.normalize(student.studentCode))
            .putPersonal(student.phone, student.personal)
            .putNullable("major", student.major)
            .putNullable("className", student.className)
        return created(Api.client().post("admin/users", body))
    }

    suspend fun updateStudent(student: Student) {
        val body = JSONObject()
            .put("fullName", student.name.trim())
            .putNullable("studentCode", StudentCodes.normalize(student.studentCode))
            .putPersonal(student.phone, student.personal)
            .putNullable("major", student.major)
            .putNullable("className", student.className)
        Api.client().put("admin/users/${apiId(student.userId)}", body)
    }

    suspend fun deleteStudent(userId: String) = setAccountEnabled(userId, false)

    // --- LỚP HỌC ---

    suspend fun getClasses(): List<CourseClass> =
        JSONArray(Api.client().get("classes")).mapObjects(ApiClass::from).map { it.toCourseClass() }

    // startDate, endDate: "dd/MM/yyyy" hoặc rỗng (lớp không có ngày bắt đầu/kết thúc)
    suspend fun addClass(
        name: String, academicYear: String, teacherId: String, room: String, schedule: String,
        startDate: String, endDate: String
    ) {
        Api.client().post("admin/classes", classBody(name, academicYear, teacherId, room, schedule, startDate, endDate))
    }

    suspend fun updateClass(
        classId: String, name: String, academicYear: String, teacherId: String, room: String, schedule: String,
        startDate: String, endDate: String
    ) {
        Api.client().put(
            "admin/classes/${apiId(classId)}",
            classBody(name, academicYear, teacherId, room, schedule, startDate, endDate)
        )
    }

    // Xóa mềm ở server: dữ liệu điểm danh cũ được giữ; lớp đang có phiên mở thì 409 SESSION_OPEN
    suspend fun deleteClass(classId: String) {
        Api.client().delete("admin/classes/${apiId(classId)}")
    }

    // --- ENROLLMENTS ---

    suspend fun getStudentsInClass(classId: String): List<Student> =
        JSONArray(Api.client().get("classes/${apiId(classId)}/students")).mapObjects(ApiStudentSummary::from).map { it.toStudent() }

    // Sinh viên đang hoạt động chưa có trong lớp
    suspend fun getStudentsNotInClass(classId: String): List<Student> {
        val enrolled = getStudentsInClass(classId).map { it.id }.toSet()
        return getStudents().filter { it.enabled && it.id !in enrolled }
    }

    suspend fun enrollStudent(classId: String, studentId: String) {
        Api.client().post(
            "admin/classes/${apiId(classId)}/members",
            JSONObject().put("studentIds", JSONArray().put(apiId(studentId)))
        )
    }

    suspend fun unenrollStudent(classId: String, studentId: String) {
        Api.client().delete("admin/classes/${apiId(classId)}/members/${apiId(studentId)}")
    }

    // --- SỐ LIỆU HỆ THỐNG ---

    // Một lần gọi cho cả số liệu tổng và các phiên đang mở
    suspend fun getStats(): AdminStats {
        val stats = ApiStats.from(JSONObject(Api.client().get("admin/stats")))
        return AdminStats(
            stats.students, stats.teachers, stats.classes,
            stats.activeSessions.map { it.className.ifBlank { "Lớp học" } to ApiDates.sessionDate(it.openedAt) }
        )
    }

    // Tỷ lệ đi học trên bảng điều khiển lấy từ StatsViewModel.loadSystemOverview()

    private suspend fun users(role: Role): List<ApiUser> =
        JSONArray(Api.client().get("admin/users?role=${role.name}")).mapObjects(ApiUser::from)

    private fun created(json: String): TemporaryCredentials {
        val result = ApiCreatedUser.from(JSONObject(json))
        return TemporaryCredentials(result.user.username, result.user.fullName, result.temporaryPassword)
    }

    private fun classBody(
        name: String, academicYear: String, teacherId: String, room: String, schedule: String,
        startDate: String, endDate: String
    ): JSONObject = JSONObject()
        .put("name", name.trim())
        .put("academicYear", academicYear.trim())
        .put("teacherId", apiId(teacherId))
        .putNullable("room", room)
        .put("schedule", schedule.trim())
        .putNullable("startDate", ApiDates.appDateToIso(startDate))
        .putNullable("endDate", ApiDates.appDateToIso(endDate))
}
