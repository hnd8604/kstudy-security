package vn.edu.actvn.kstudy.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import vn.edu.actvn.kstudy.data.model.*
import vn.edu.actvn.kstudy.data.remote.ApiError
import vn.edu.actvn.kstudy.data.remote.userMessage
import vn.edu.actvn.kstudy.data.repository.AdminRepository
import vn.edu.actvn.kstudy.data.repository.TemporaryCredentials
import vn.edu.actvn.kstudy.util.ProfileRules

// Mật khẩu tạm do server sinh cho một tài khoản mới hoặc vừa đặt lại, để admin chép một lần.
// Không có toString/log: mật khẩu chỉ nằm trong bộ nhớ tới khi hộp thoại đóng (clearCredentials).
class IssuedCredentials(val credentials: TemporaryCredentials, val newAccount: Boolean)

class AdminViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = AdminRepository()

    private val _teachers = MutableLiveData<List<Teacher>>()
    val teachers: LiveData<List<Teacher>> = _teachers

    private val _students = MutableLiveData<List<Student>>()
    val students: LiveData<List<Student>> = _students

    private val _classes = MutableLiveData<List<CourseClass>>()
    val classes: LiveData<List<CourseClass>> = _classes

    private val _classStudents = MutableLiveData<List<Student>>()
    val classStudents: LiveData<List<Student>> = _classStudents

    private val _nonClassStudents = MutableLiveData<List<Student>>()
    val nonClassStudents: LiveData<List<Student>> = _nonClassStudents

    private val _stats = MutableLiveData<Map<String, Any>>()
    val stats: LiveData<Map<String, Any>> = _stats

    private val _activeSessions = MutableLiveData<List<Pair<String, String>>>()
    val activeSessions: LiveData<List<Pair<String, String>>> = _activeSessions

    private val _operationResult = MutableLiveData<Pair<Boolean, String>>()
    val operationResult: LiveData<Pair<Boolean, String>> = _operationResult

    // Mật khẩu tạm vừa được cấp; màn hình hiện trong hộp thoại FLAG_SECURE rồi gọi clearCredentials
    private val _credentials = MutableLiveData<IssuedCredentials?>()
    val credentials: LiveData<IssuedCredentials?> = _credentials

    fun clearCredentials() {
        _credentials.value = null
    }

    // Chạy một lần gọi API; lỗi API giữ thông báo tiếng Việt của server (trùng email/mã sinh viên, lớp đang có phiên mở...)
    private fun run(failure: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _operationResult.value = Pair(false, if (e is ApiError) e.userMessage() else failure)
            }
        }
    }

    // Số liệu tổng và các phiên đang mở trong MỘT lần gọi GET /api/admin/stats
    fun loadDashboardStats() {
        run("Không tải được số liệu tổng quan!") {
            val stats = repository.getStats()
            _stats.value = mapOf("students" to stats.students, "teachers" to stats.teachers, "classes" to stats.classes)
            _activeSessions.value = stats.activeSessions
        }
    }

    // Báo email không đúng dạng địa chỉ; các form đã đánh dấu lỗi ngay ở ô nhập trước khi tới đây
    private fun hasInvalidEmail(personal: PersonalInfo): Boolean {
        val invalid = !ProfileRules.isValidEmail(personal.email)
        if (invalid) _operationResult.value = Pair(false, ProfileRules.INVALID_EMAIL)
        return invalid
    }

    private fun hasInvalidPhone(phone: String): Boolean {
        val invalid = !ProfileRules.isValidPhone(phone)
        if (invalid) _operationResult.value = Pair(false, ProfileRules.INVALID_PHONE)
        return invalid
    }

    private fun hasInvalidUsername(username: String): Boolean {
        val invalid = !ProfileRules.isValidUsername(username)
        if (invalid) _operationResult.value = Pair(false, ProfileRules.INVALID_USERNAME)
        return invalid
    }

    // --- ACCOUNTS ---

    // Server sinh mật khẩu tạm mới (không còn nhập tay); chủ tài khoản phải đổi ở lần đăng nhập sau.
    // personName chỉ hiện trong thông báo.
    fun resetPassword(userId: String, personName: String) {
        run("Đặt lại mật khẩu thất bại!") {
            _credentials.value = IssuedCredentials(repository.resetPassword(userId, personName), newAccount = false)
            _operationResult.value = Pair(true, "Đã đặt lại mật khẩu cho $personName!")
        }
    }

    // --- TEACHERS ---

    fun loadTeachers() {
        run("Không tải được danh sách giáo viên!") {
            _teachers.value = repository.getTeachers()
        }
    }

    // Không còn ô mật khẩu: server sinh mật khẩu tạm và trả về trong phản hồi
    fun addTeacher(username: String, teacher: Teacher) {
        if (username.isBlank() || teacher.name.isBlank() || teacher.subject.isBlank()) {
            _operationResult.value = Pair(false, "Vui lòng nhập đầy đủ thông tin!")
            return
        }
        if (hasInvalidUsername(username) || hasInvalidEmail(teacher.personal) || hasInvalidPhone(teacher.phone)) return
        run("Thêm giáo viên thất bại!") {
            val issued = repository.addTeacher(username, teacher)
            loadTeachers()
            loadDashboardStats()
            _credentials.value = IssuedCredentials(issued, newAccount = true)
            _operationResult.value = Pair(true, "Thêm giáo viên thành công!")
        }
    }

    fun updateTeacher(teacher: Teacher) {
        if (teacher.name.isBlank() || teacher.subject.isBlank()) {
            _operationResult.value = Pair(false, "Vui lòng nhập đầy đủ thông tin!")
            return
        }
        if (hasInvalidEmail(teacher.personal) || hasInvalidPhone(teacher.phone)) return
        run("Cập nhật thất bại!") {
            repository.updateTeacher(teacher)
            loadTeachers()
            _operationResult.value = Pair(true, "Cập nhật thành công!")
        }
    }

    // "Xóa" giáo viên = khóa tài khoản (giữ lịch sử điểm danh và audit); mở khóa bằng setTeacherEnabled
    fun deleteTeacher(userId: String) = setTeacherEnabled(userId, false)

    fun setTeacherEnabled(userId: String, enabled: Boolean) {
        run(if (enabled) "Mở khóa thất bại!" else "Khóa tài khoản thất bại!") {
            repository.setAccountEnabled(userId, enabled)
            loadTeachers()
            loadDashboardStats()
            _operationResult.value = Pair(true, if (enabled) "Đã mở khóa tài khoản giáo viên!" else "Đã khóa tài khoản giáo viên!")
        }
    }

    // --- STUDENTS ---

    fun loadStudents() {
        run("Không tải được danh sách học sinh!") {
            _students.value = repository.getStudents()
        }
    }

    fun addStudent(username: String, student: Student) {
        if (username.isBlank() || student.name.isBlank() || student.studentCode.isBlank() || student.className.isBlank()) {
            _operationResult.value = Pair(false, "Vui lòng nhập đầy đủ thông tin!")
            return
        }
        if (hasInvalidUsername(username) || hasInvalidEmail(student.personal) || hasInvalidPhone(student.phone)) return
        run("Thêm học sinh thất bại!") {
            val issued = repository.addStudent(username, student)
            loadStudents()
            loadDashboardStats()
            _credentials.value = IssuedCredentials(issued, newAccount = true)
            _operationResult.value = Pair(true, "Thêm học sinh thành công!")
        }
    }

    fun updateStudent(student: Student) {
        if (student.name.isBlank() || student.studentCode.isBlank() || student.className.isBlank()) {
            _operationResult.value = Pair(false, "Vui lòng nhập đầy đủ thông tin!")
            return
        }
        if (hasInvalidEmail(student.personal) || hasInvalidPhone(student.phone)) return
        run("Cập nhật thất bại!") {
            repository.updateStudent(student)
            loadStudents()
            _operationResult.value = Pair(true, "Cập nhật thành công!")
        }
    }

    // "Xóa" học sinh = khóa tài khoản (giữ lịch sử điểm danh và audit); mở khóa bằng setStudentEnabled
    fun deleteStudent(userId: String) = setStudentEnabled(userId, false)

    fun setStudentEnabled(userId: String, enabled: Boolean) {
        run(if (enabled) "Mở khóa thất bại!" else "Khóa tài khoản thất bại!") {
            repository.setAccountEnabled(userId, enabled)
            loadStudents()
            loadDashboardStats()
            _operationResult.value = Pair(true, if (enabled) "Đã mở khóa tài khoản học sinh!" else "Đã khóa tài khoản học sinh!")
        }
    }

    // --- CLASSES ---

    fun loadClasses() {
        run("Không tải được danh sách lớp!") {
            _classes.value = repository.getClasses()
        }
    }

    // startDate, endDate: "dd/MM/yyyy", hoặc để trống nếu lớp không có ngày đó
    fun addClass(
        name: String, academicYear: String, teacherId: String, room: String, schedule: String,
        startDate: String, endDate: String
    ) {
        if (name.isBlank() || academicYear.isBlank() || teacherId.isBlank() || room.isBlank() || schedule.isBlank()) {
            _operationResult.value = Pair(false, "Vui lòng nhập đầy đủ thông tin!")
            return
        }
        run("Thêm thất bại!") {
            repository.addClass(name, academicYear, teacherId, room, schedule, startDate, endDate)
            loadClasses()
            loadDashboardStats()
            _operationResult.value = Pair(true, "Thêm lớp học thành công!")
        }
    }

    fun updateClass(
        classId: String, name: String, academicYear: String, teacherId: String, room: String, schedule: String,
        startDate: String, endDate: String
    ) {
        if (name.isBlank() || academicYear.isBlank() || teacherId.isBlank() || room.isBlank() || schedule.isBlank()) {
            _operationResult.value = Pair(false, "Vui lòng nhập đầy đủ thông tin!")
            return
        }
        run("Cập nhật thất bại!") {
            repository.updateClass(classId, name, academicYear, teacherId, room, schedule, startDate, endDate)
            loadClasses()
            _operationResult.value = Pair(true, "Cập nhật lớp học thành công!")
        }
    }

    // Xóa mềm ở server (dữ liệu điểm danh giữ lại); lớp đang có phiên mở bị từ chối với thông báo của server
    fun deleteClass(classId: String) {
        run("Xóa thất bại!") {
            repository.deleteClass(classId)
            loadClasses()
            loadDashboardStats()
            _operationResult.value = Pair(true, "Xóa lớp học thành công!")
        }
    }

    // --- ENROLLMENTS ---

    fun loadEnrollmentStudents(classId: String) {
        run("Không tải được danh sách học sinh của lớp!") {
            _classStudents.value = repository.getStudentsInClass(classId)
            _nonClassStudents.value = repository.getStudentsNotInClass(classId)
        }
    }

    fun enrollStudent(classId: String, studentId: String) {
        run("Không thể thêm học sinh!") {
            repository.enrollStudent(classId, studentId)
            loadEnrollmentStudents(classId)
            loadClasses()
            _operationResult.value = Pair(true, "Thêm học sinh vào lớp thành công!")
        }
    }

    fun unenrollStudent(classId: String, studentId: String) {
        run("Không thể xóa học sinh!") {
            repository.unenrollStudent(classId, studentId)
            loadEnrollmentStudents(classId)
            loadClasses()
            _operationResult.value = Pair(true, "Xóa học sinh khỏi lớp thành công!")
        }
    }
}
