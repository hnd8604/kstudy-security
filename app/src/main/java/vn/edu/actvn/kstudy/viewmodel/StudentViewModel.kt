package vn.edu.actvn.kstudy.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import vn.edu.actvn.kstudy.data.location.DeviceLocation
import vn.edu.actvn.kstudy.data.model.*
import vn.edu.actvn.kstudy.data.remote.ApiError
import vn.edu.actvn.kstudy.data.remote.FilePart
import vn.edu.actvn.kstudy.data.remote.userMessage
import vn.edu.actvn.kstudy.data.repository.ApiAuthRepository
import vn.edu.actvn.kstudy.data.repository.CheckInRepository
import vn.edu.actvn.kstudy.data.repository.LeaveRequestRepository
import vn.edu.actvn.kstudy.data.repository.StudentRepository
import vn.edu.actvn.kstudy.security.DeviceIntegrity
import vn.edu.actvn.kstudy.util.CheckInPayload
import vn.edu.actvn.kstudy.util.AttachmentRules
import vn.edu.actvn.kstudy.util.LeaveRequestRules

class StudentViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = StudentRepository()
    private val auth = ApiAuthRepository()
    private val checkIns = CheckInRepository(application.applicationContext)
    private val leaveRepository = LeaveRequestRepository()

    private val _student = MutableLiveData<Student?>()
    val student: LiveData<Student?> = _student

    private val _classes = MutableLiveData<List<CourseClass>>()
    val classes: LiveData<List<CourseClass>> = _classes

    private val _attendanceRates = MutableLiveData<Map<String, Int>>()
    val attendanceRates: LiveData<Map<String, Int>> = _attendanceRates

    private val _history = MutableLiveData<List<AttendanceRecord>>()
    val history: LiveData<List<AttendanceRecord>> = _history

    private val _attendanceResult = MutableLiveData<Pair<Boolean, String>?>()
    val attendanceResult: LiveData<Pair<Boolean, String>?> = _attendanceResult

    // True khi một lần quét đang được kiểm (mã, thiết bị, vị trí)
    private val _checkingIn = MutableLiveData(false)
    val checkingIn: LiveData<Boolean> = _checkingIn

    private val _leaveRequests = MutableLiveData<List<LeaveRequest>>()
    val leaveRequests: LiveData<List<LeaveRequest>> = _leaveRequests

    private val _leaveResult = MutableLiveData<Pair<Boolean, String>?>()
    val leaveResult: LiveData<Pair<Boolean, String>?> = _leaveResult

    // Lỗi tải dữ liệu (mất mạng, phiên hết hạn...) để màn hình báo; màn hình gọi clearErrorMessage sau khi hiện
    private val _errorMessage = MutableLiveData<String?>()
    val errorMessage: LiveData<String?> = _errorMessage

    fun clearErrorMessage() {
        _errorMessage.value = null
    }

    private fun launchSafely(failure: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _errorMessage.value = if (e is ApiError) e.userMessage() else failure
            }
        }
    }

    fun loadStudent(userId: String) {
        launchSafely("Không tải được thông tin học sinh!") {
            val s = repository.getStudentByUserId(userId)
            _student.value = s
            if (s != null) {
                loadClasses(s.id)
            }
        }
    }

    fun loadClasses(studentId: String) {
        launchSafely("Không tải được danh sách lớp!") {
            val list = repository.getClassesForStudent(studentId)
            _classes.value = list

            val rates = mutableMapOf<String, Int>()
            for (c in list) {
                rates[c.id] = repository.getAttendanceRate(studentId, c.id)
            }
            _attendanceRates.value = rates
        }
    }

    fun loadHistory(studentId: String, classId: String) {
        launchSafely("Không tải được lịch sử điểm danh!") {
            _history.value = repository.getAttendanceHistoryForStudentInClass(studentId, classId)
        }
    }

    // Điểm danh qua backend: phân loại mã (QR của server / PIN 6 ký tự), lấy vị trí kèm cờ giả lập,
    // kiểm tra máy (root, emulator, Developer Options), ký yêu cầu bằng khóa thiết bị rồi gửi.
    // Server quyết định cuối cùng; app chỉ chặn trước những yêu cầu chắc chắn bị từ chối.
    fun markAttendance(rawCode: String) {
        val code = CheckInPayload.classify(rawCode)
        if (code == null) {
            _attendanceResult.value = Pair(false, if (rawCode.isBlank()) "Vui lòng nhập mã hoặc quét mã QR!" else "Mã không hợp lệ: cần mã QR của giảng viên hoặc mã PIN 6 ký tự")
            return
        }
        val user = auth.cachedUser()
        if (user == null) {
            _attendanceResult.value = Pair(false, ApiError.sessionExpired().message)
            return
        }
        if (_checkingIn.value == true) return
        _checkingIn.value = true
        viewModelScope.launch {
            val app = getApplication<Application>()
            // Vị trí giả lập vẫn gửi lên (mockLocation = true): server từ chối MOCK_LOCATION và ghi audit CHECKIN_REJECTED
            val res = try {
                val integrity = DeviceIntegrity.check(app)
                val position = DeviceLocation.current(app)
                val result = checkIns.checkIn(user.id, code, position, integrity)
                val label = if (result.status == "LATE") "đi muộn" else "có mặt"
                Pair(true, "Điểm danh thành công ($label)!")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Pair(false, e.userMessage())
            } finally {
                _checkingIn.value = false
            }
            _attendanceResult.value = res
        }
    }

    // Cảnh báo về máy (root, máy ảo, Developer Options) hiện trên màn quét
    fun deviceWarnings(): List<String> = DeviceIntegrity.check(getApplication()).warnings()

    fun clearAttendanceResult() {
        _attendanceResult.value = null
    }

    fun loadLeaveRequests(studentId: String, classId: String) {
        viewModelScope.launch {
            try {
                _leaveRequests.value = LeaveRequestRules.sorted(leaveRepository.getForStudent(studentId, classId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _leaveResult.value = Pair(false, if (e is ApiError) e.userMessage() else "Không tải được đơn xin nghỉ!")
            }
        }
    }

    // Gửi đơn cho một ngày của lớp. Id sinh viên lấy từ token ở server; server báo cho giảng viên của lớp.
    // files: minh chứng đã kiểm loại/dung lượng ở AttachmentRules (tối đa 3 tệp)
    fun submitLeaveRequest(studentId: String, classId: String, date: String, reason: String, files: List<FilePart> = emptyList()) {
        viewModelScope.launch {
            _leaveResult.value = try {
                val existing = leaveRepository.getForStudent(studentId, classId)
                val problem = LeaveRequestRules.problemWith(date, reason, existing) ?: AttachmentRules.problemWithCount(files.size)
                if (problem != null) {
                    Pair(false, problem)
                } else {
                    leaveRepository.submit(LeaveRequest(classId = classId, studentId = studentId, date = date, reason = reason.trim()), files)
                    Pair(true, "Đã gửi đơn xin nghỉ, chờ giáo viên duyệt.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Pair(false, if (e is ApiError) e.userMessage() else "Không gửi được đơn xin nghỉ. Vui lòng thử lại!")
            }
            loadLeaveRequests(studentId, classId)
        }
    }

    fun clearLeaveResult() {
        _leaveResult.value = null
    }
}
