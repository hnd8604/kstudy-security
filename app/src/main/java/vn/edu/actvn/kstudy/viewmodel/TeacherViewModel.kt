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
import vn.edu.actvn.kstudy.data.repository.LeaveRequestRepository
import vn.edu.actvn.kstudy.data.repository.TeacherRepository
import vn.edu.actvn.kstudy.util.LeaveRequestRules
import vn.edu.actvn.kstudy.util.SessionDates

// Phía giảng viên. Mở phiên/mã QR nằm ở SecureSessionRepository (server ký). Thông báo cho sinh viên
// (mở phiên, vắng, duyệt đơn) do SERVER tạo trong cùng transaction với sự kiện: app không tạo thông báo nữa.
class TeacherViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = TeacherRepository()
    private val leaveRepository = LeaveRequestRepository()

    private val _teacher = MutableLiveData<Teacher?>()
    val teacher: LiveData<Teacher?> = _teacher

    private val _classes = MutableLiveData<List<CourseClass>>()
    val classes: LiveData<List<CourseClass>> = _classes

    private val _classStudents = MutableLiveData<List<Student>>()
    val classStudents: LiveData<List<Student>> = _classStudents

    private val _activeSession = MutableLiveData<AttendanceSession?>()
    val activeSession: LiveData<AttendanceSession?> = _activeSession

    private val _records = MutableLiveData<List<AttendanceRecord>>()
    val records: LiveData<List<AttendanceRecord>> = _records

    private val _pastSessions = MutableLiveData<List<AttendanceSession>>()
    val pastSessions: LiveData<List<AttendanceSession>> = _pastSessions

    private val _leaveRequests = MutableLiveData<List<LeaveRequest>>()
    val leaveRequests: LiveData<List<LeaveRequest>> = _leaveRequests

    private val _operationResult = MutableLiveData<Pair<Boolean, String>>()
    val operationResult: LiveData<Pair<Boolean, String>> = _operationResult

    // Chạy một lần gọi API: lỗi mạng/máy chủ hiện thông báo tiếng Việt thay vì làm app dừng đột ngột
    private fun launchSafely(failure: String, block: suspend () -> Unit) {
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

    fun loadTeacher(userId: String) {
        launchSafely("Không tải được thông tin giáo viên!") {
            val t = repository.getTeacherByUserId(userId)
            _teacher.value = t
            if (t != null) loadClasses(t.id)
        }
    }

    fun loadClasses(teacherId: String) {
        launchSafely("Không tải được danh sách lớp!") {
            _classes.value = repository.getClassesForTeacher(teacherId)
        }
    }

    fun loadClassStudents(classId: String) {
        launchSafely("Không tải được danh sách học sinh!") {
            _classStudents.value = repository.getStudentsForClass(classId)
        }
    }

    fun loadActiveSession(classId: String) {
        launchSafely("Không tải được phiên điểm danh!") {
            val sess = repository.getActiveSession(classId)
            _activeSession.value = sess
            if (sess != null) {
                _records.value = repository.getRecordsForSession(sess.id)
            } else {
                _records.value = emptyList()
            }
        }
    }

    fun closeSession(sessionId: String, classId: String) {
        launchSafely("Đóng phiên điểm danh thất bại!") {
            repository.closeAttendanceSession(sessionId)
            loadActiveSession(classId)
            _operationResult.value = Pair(true, "Đã đóng phiên điểm danh!")
        }
    }

    fun loadRecordsForSession(sessionId: String) {
        launchSafely("Không tải được bản ghi điểm danh!") {
            _records.value = repository.getRecordsForSession(sessionId)
        }
    }

    // Sửa tay: server ghi trạng thái mới cùng lý do vào audit (giá trị cũ/mới); app không tự ghi gì vào bản ghi
    fun updateRecordStatus(sessionId: String, studentId: String, status: String, reason: String) {
        if (reason.trim().length < MIN_REASON) {
            _operationResult.value = Pair(false, "Vui lòng nhập lý do sửa (ít nhất $MIN_REASON ký tự)!")
            return
        }
        launchSafely("Không lưu được thay đổi. Vui lòng thử lại!") {
            repository.updateRecordStatus(sessionId, studentId, status, reason)
            loadRecordsForSession(sessionId)
        }
    }

    fun loadPastSessions(classId: String) {
        launchSafely("Không tải được lịch sử phiên điểm danh!") {
            val list = repository.getPastSessionsForClass(classId)
            _pastSessions.value = list.sortedByDescending { SessionDates.toMillis(it.date) }
        }
    }

    fun loadLeaveRequests(classId: String) {
        launchSafely("Không tải được đơn xin nghỉ!") {
            _leaveRequests.value = LeaveRequestRules.sorted(leaveRepository.getForClass(classId))
        }
    }

    // Từ chối bắt buộc có ghi chú; server đổi trạng thái đơn VÀ điểm danh (EXCUSED) trong cùng một transaction
    fun decideLeaveRequest(request: LeaveRequest, approve: Boolean, note: String = "") {
        if (!approve && note.isBlank()) {
            _operationResult.value = Pair(false, "Vui lòng nhập lý do từ chối!")
            return
        }
        launchSafely("Không lưu được quyết định. Vui lòng thử lại!") {
            leaveRepository.decide(request, approve, note)
            loadLeaveRequests(request.classId)
        }
    }

    companion object {
        // Lý do sửa điểm danh server yêu cầu 3-500 ký tự
        const val MIN_REASON = 3
    }
}
