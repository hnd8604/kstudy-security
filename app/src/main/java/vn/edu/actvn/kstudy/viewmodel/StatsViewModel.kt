package vn.edu.actvn.kstudy.viewmodel

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.edu.actvn.kstudy.data.ai.AiService
import vn.edu.actvn.kstudy.data.ai.AiServiceException
import vn.edu.actvn.kstudy.data.remote.ApiError
import vn.edu.actvn.kstudy.data.repository.AttendanceDataSource
import vn.edu.actvn.kstudy.util.AiAliases
import vn.edu.actvn.kstudy.util.AiPromptBuilder
import vn.edu.actvn.kstudy.util.AttendanceAnalyzer
import vn.edu.actvn.kstudy.util.AttendanceReportBuilder
import vn.edu.actvn.kstudy.util.ClassReport
import vn.edu.actvn.kstudy.util.StatusCount
import vn.edu.actvn.kstudy.util.StudentClassStat
import vn.edu.actvn.kstudy.util.XlsxWriter
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed class AiAnalysisState {
    object Idle : AiAnalysisState()
    object Loading : AiAnalysisState()
    data class Success(val text: String) : AiAnalysisState()
    data class Error(val message: String) : AiAnalysisState()
}

// Một file Excel giữ trong bộ nhớ cho đến khi màn hình lưu và chia sẻ nó
class ExportedReport(val fileName: String, val bytes: ByteArray)

class StatsViewModel(
    private val dataSource: AttendanceDataSource,
    private val aiService: AiService,
    private val worker: CoroutineDispatcher = Dispatchers.Default,
    private val now: () -> Date = { Date() }
) : ViewModel() {

    private val _classReport = MutableLiveData<ClassReport?>()
    val classReport: LiveData<ClassReport?> = _classReport

    private val _studentStats = MutableLiveData<List<StudentClassStat>>()
    val studentStats: LiveData<List<StudentClassStat>> = _studentStats

    private val _systemOverview = MutableLiveData<StatusCount>()
    val systemOverview: LiveData<StatusCount> = _systemOverview

    private val _aiAnalysis = MutableLiveData<AiAnalysisState>(AiAnalysisState.Idle)
    val aiAnalysis: LiveData<AiAnalysisState> = _aiAnalysis

    private val _exportedReport = MutableLiveData<ExportedReport?>()
    val exportedReport: LiveData<ExportedReport?> = _exportedReport

    private val _errorMessage = MutableLiveData<String?>()
    val errorMessage: LiveData<String?> = _errorMessage

    fun loadClassReport(classId: String) {
        viewModelScope.launch {
            try {
                val data = dataSource.getClassAttendance(classId)
                if (data == null) {
                    _classReport.value = null
                    _errorMessage.value = "Không tìm thấy lớp học!"
                } else {
                    _classReport.value = withContext(worker) { AttendanceAnalyzer.analyzeClass(data) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _errorMessage.value = loadFailure(e)
            }
        }
    }

    // Số liệu tổng hợp tải một lần gần đây (cả hai đều là 1 + số lớp yêu cầu): màn hình dựng lại sau khi xoay
    // thì dùng ngay kết quả đang có thay vì gọi lại server. Thoát ra khỏi và vào lại màn hình là ViewModel mới.
    private var studentStatsFor: String? = null
    private var studentStatsAt = 0L
    private var overviewAt = 0L

    private fun isFresh(loadedAt: Long) = loadedAt != 0L && now().time - loadedAt < REUSE_MS

    fun loadStudentStats(studentId: String) {
        if (studentStatsFor == studentId && _studentStats.value != null && isFresh(studentStatsAt)) return
        viewModelScope.launch {
            try {
                val classes = dataSource.getAttendanceForStudent(studentId)
                _studentStats.value = withContext(worker) { AttendanceAnalyzer.analyzeStudent(studentId, classes) }
                studentStatsFor = studentId
                studentStatsAt = now().time
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _errorMessage.value = loadFailure(e)
            }
        }
    }

    fun loadSystemOverview() {
        if (_systemOverview.value != null && isFresh(overviewAt)) return
        viewModelScope.launch {
            try {
                val classes = dataSource.getAllAttendance()
                _systemOverview.value = withContext(worker) {
                    classes.fold(StatusCount()) { acc, data -> acc + AttendanceAnalyzer.analyzeClass(data).overall }
                }
                overviewAt = now().time
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _errorMessage.value = loadFailure(e)
            }
        }
    }

    fun analyzeClassWithAi() {
        val report = _classReport.value ?: return
        if (_aiAnalysis.value == AiAnalysisState.Loading) return
        if (report.sessions.isEmpty()) {
            _aiAnalysis.value = AiAnalysisState.Error("Chưa có buổi điểm danh nào đã chốt để phân tích.")
            return
        }
        _aiAnalysis.value = AiAnalysisState.Loading
        viewModelScope.launch {
            _aiAnalysis.value = try {
                // Họ tên và mã sinh viên không rời máy: gửi bí danh SV01... rồi thay lại trong câu trả lời
                val aliases = AiAliases()
                val answer = aliases.restore(
                    AiPromptBuilder.cleanReply(
                        aiService.generate(
                            AiPromptBuilder.classAnalysisContext(report, aliases),
                            emptyList(),
                            AiPromptBuilder.classAnalysisMessage()
                        )
                    )
                )
                if (answer.isEmpty()) AiAnalysisState.Error(AiChatViewModel.EMPTY_ANSWER) else AiAnalysisState.Success(answer)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AiServiceException) {
                AiAnalysisState.Error(e.message ?: AiChatViewModel.AI_FAILED)
            } catch (e: Exception) {
                AiAnalysisState.Error(AiChatViewModel.AI_FAILED)
            }
        }
    }

    fun exportClassReport() {
        val report = _classReport.value ?: return
        viewModelScope.launch {
            try {
                val date = now()
                val exportedAt = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(date)
                val timestamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(date)
                val bytes = withContext(worker) {
                    val out = ByteArrayOutputStream()
                    XlsxWriter.write(AttendanceReportBuilder.build(report, exportedAt), out)
                    out.toByteArray()
                }
                _exportedReport.value = ExportedReport(
                    AttendanceReportBuilder.fileName(report.courseClass.name, timestamp),
                    bytes
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _errorMessage.value = "Xuất báo cáo thất bại!"
            }
        }
    }

    // Đổi mức trừ điểm chuyên cần cho mỗi buổi vắng của lớp đang hiện trên màn hình.
    // Hộp thoại đã kiểm số này bằng AttendanceScore.parsePenalty.
    fun updateAbsencePenalty(penalty: Double) {
        val report = _classReport.value ?: return
        viewModelScope.launch {
            try {
                dataSource.setAbsencePenalty(report.courseClass.id, penalty)
                // Điểm tính từ thông tin lớp nên chỉ lớp thay đổi: không cần tải lại
                _classReport.value = report.copy(courseClass = report.courseClass.copy(absencePenalty = penalty))
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                // Ví dụ 400 (ngoài 0-10) hoặc 404: giữ thông báo của server
                _errorMessage.value = e.message.ifBlank { PENALTY_FAILED }
            } catch (e: Exception) {
                _errorMessage.value = PENALTY_FAILED
            }
        }
    }

    // Màn hình gọi các hàm này sau khi xử lý sự kiện một lần, để nó không bị phát lại khi xoay màn hình
    fun clearExportedReport() {
        _exportedReport.value = null
    }

    fun clearErrorMessage() {
        _errorMessage.value = null
    }

    // Lỗi mạng/phiên của tầng API đã có thông báo tiếng Việt; lỗi khác (dữ liệu hỏng...) báo chung
    private fun loadFailure(e: Exception): String = (e as? ApiError)?.message ?: LOAD_FAILED

    companion object {
        private const val LOAD_FAILED = "Không tải được dữ liệu thống kê. Vui lòng kiểm tra kết nối mạng!"
        // Thời gian dùng lại số liệu đã tải (xoay màn hình không gọi lại server)
        const val REUSE_MS = 60_000L
        const val PENALTY_FAILED = "Không lưu được mức trừ điểm. Vui lòng thử lại!"
    }
}
