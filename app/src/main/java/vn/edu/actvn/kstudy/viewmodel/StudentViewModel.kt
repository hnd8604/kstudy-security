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
import vn.edu.actvn.kstudy.data.remote.userMessage
import vn.edu.actvn.kstudy.data.repository.ApiAuthRepository
import vn.edu.actvn.kstudy.data.repository.CheckInRepository
import vn.edu.actvn.kstudy.data.repository.LeaveRequestRepository
import vn.edu.actvn.kstudy.data.repository.NotificationRepository
import vn.edu.actvn.kstudy.data.repository.StudentRepository
import vn.edu.actvn.kstudy.data.repository.notificationScope
import vn.edu.actvn.kstudy.security.DeviceIntegrity
import vn.edu.actvn.kstudy.util.CheckInPayload
import vn.edu.actvn.kstudy.util.LeaveRequestRules
import vn.edu.actvn.kstudy.util.NotificationRules

class StudentViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = StudentRepository(application.applicationContext)
    private val auth = ApiAuthRepository()
    private val checkIns = CheckInRepository(application.applicationContext)
    private val leaveRepository = LeaveRequestRepository()
    private val notifications = NotificationRepository()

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

    // True while a scan is being checked (code, device, position)
    private val _checkingIn = MutableLiveData(false)
    val checkingIn: LiveData<Boolean> = _checkingIn

    private val _leaveRequests = MutableLiveData<List<LeaveRequest>>()
    val leaveRequests: LiveData<List<LeaveRequest>> = _leaveRequests

    private val _leaveResult = MutableLiveData<Pair<Boolean, String>?>()
    val leaveResult: LiveData<Pair<Boolean, String>?> = _leaveResult

    fun loadStudent(userId: String) {
        viewModelScope.launch {
            val s = repository.getStudentByUserId(userId)
            _student.value = s
            if (s != null) {
                loadClasses(s.id)
            }
        }
    }

    fun loadClasses(studentId: String) {
        viewModelScope.launch {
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
        viewModelScope.launch {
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
                _leaveResult.value = Pair(false, "Không tải được đơn xin nghỉ!")
            }
        }
    }

    fun submitLeaveRequest(studentId: String, classId: String, date: String, reason: String) {
        viewModelScope.launch {
            _leaveResult.value = try {
                val existing = leaveRepository.getForStudent(studentId, classId)
                val problem = LeaveRequestRules.problemWith(date, reason, existing)
                val student = if (problem == null) repository.getStudentByUserId(studentId) else null
                when {
                    problem != null -> Pair(false, problem)
                    student == null -> Pair(false, "Lỗi tải thông tin học sinh!")
                    else -> {
                        val request = LeaveRequest(
                            classId = classId,
                            studentId = studentId,
                            studentName = student.name,
                            studentCode = student.studentCode,
                            date = date,
                            reason = reason.trim(),
                            createdAt = System.currentTimeMillis()
                        )
                        leaveRepository.submit(request)
                        notifyTeacher(request)
                        Pair(true, "Đã gửi đơn xin nghỉ, chờ giáo viên duyệt.")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Pair(false, "Không gửi được đơn xin nghỉ. Vui lòng thử lại!")
            }
            loadLeaveRequests(studentId, classId)
        }
    }

    fun clearLeaveResult() {
        _leaveResult.value = null
    }

    // Lets the teacher of the class know there is a request to decide. The request has been
    // sent either way: this runs afterwards and never fails it.
    private fun notifyTeacher(request: LeaveRequest) {
        notificationScope.launch {
            try {
                val courseClass = repository.getClassesForStudent(request.studentId)
                    .firstOrNull { it.id == request.classId } ?: return@launch
                val notification = NotificationRules.leaveSubmitted(request, courseClass, System.currentTimeMillis())
                    ?: return@launch
                notifications.sendQuietly(listOf(notification))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Only the notification is missing
            }
        }
    }
}
