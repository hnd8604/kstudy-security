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
import vn.edu.actvn.kstudy.data.model.CourseClass
import vn.edu.actvn.kstudy.data.remote.ApiError
import vn.edu.actvn.kstudy.data.repository.StudentImportException
import vn.edu.actvn.kstudy.data.repository.StudentImportStore
import vn.edu.actvn.kstudy.util.ImportFileException
import vn.edu.actvn.kstudy.util.ImportPreview
import vn.edu.actvn.kstudy.util.ImportedStudent
import vn.edu.actvn.kstudy.util.SpreadsheetReader
import vn.edu.actvn.kstudy.util.StudentImport
import vn.edu.actvn.kstudy.util.XlsxWriter
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed class ImportState {
    // Chưa có file; `error` nói vì sao file vừa chọn không dùng được
    data class ChooseFile(val error: String? = null) : ImportState()
    object Reading : ImportState()
    // Các dòng của file đã kiểm tra; `saving` là lúc đang ghi lên server
    data class Preview(val fileName: String, val preview: ImportPreview, val saving: Boolean = false) : ImportState()
}

// Kết quả một lần import để hiện MỘT lần: tóm tắt, và mật khẩu tạm (do SERVER sinh) của từng tài khoản đã tạo,
// không ai đọc lại được sau đó. `warning` có giá trị khi import dừng giữa chừng: các tài khoản trong
// `accounts` đã tồn tại, phần còn lại chưa được tạo.
class ImportResult(
    val message: String,
    val accounts: List<ImportedStudent>,
    // Cùng danh sách tài khoản dạng Excel để chia sẻ (chỉ ở bộ nhớ, ghi ra đĩa khi bấm "Chia sẻ"); null khi không có
    val accountsFile: ExportedReport?,
    val warning: String? = null
)

// Tạo hàng loạt tài khoản học sinh từ file Excel hoặc CSV: đọc, kiểm tra, xem trước, lưu
class ImportStudentsViewModel(
    private val store: StudentImportStore,
    private val worker: CoroutineDispatcher = Dispatchers.Default,
    private val now: () -> Date = { Date() }
) : ViewModel() {

    private val _state = MutableLiveData<ImportState>(ImportState.ChooseFile())
    val state: LiveData<ImportState> = _state

    // Các lớp có thể xếp học sinh mới vào ngay
    private val _classes = MutableLiveData<List<CourseClass>>(emptyList())
    val classes: LiveData<List<CourseClass>> = _classes

    // Có giá trị khi import đã lưu xong; màn hình hiện nó rồi đóng
    private val _finished = MutableLiveData<ImportResult?>()
    val finished: LiveData<ImportResult?> = _finished

    private val _template = MutableLiveData<ExportedReport?>()
    val template: LiveData<ExportedReport?> = _template

    private val _errorMessage = MutableLiveData<String?>()
    val errorMessage: LiveData<String?> = _errorMessage

    fun loadClasses() {
        viewModelScope.launch {
            try {
                _classes.value = store.getClasses().sortedBy { it.name }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Import vẫn chạy được, chỉ là không xếp học sinh vào lớp
                _classes.value = emptyList()
            }
        }
    }

    // open: đưa nội dung file admin đã chọn, null khi không mở được
    fun openFile(fileName: String, open: () -> InputStream?) {
        if (_state.value == ImportState.Reading) return
        _state.value = ImportState.Reading
        viewModelScope.launch {
            _state.value = try {
                val rows = withContext(worker) {
                    val input = open() ?: throw ImportFileException(CANNOT_OPEN)
                    input.use { SpreadsheetReader.read(it) }
                }
                val existing = try {
                    store.getExistingAccounts()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw ImportFileException(CANNOT_CHECK)
                }
                ImportState.Preview(fileName, withContext(worker) { StudentImport.preview(rows, existing) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: ImportFileException) {
                ImportState.ChooseFile(e.message)
            } catch (e: Exception) {
                ImportState.ChooseFile(CANNOT_OPEN)
            }
        }
    }

    fun chooseAnotherFile() {
        if ((_state.value as? ImportState.Preview)?.saving == true) return
        _state.value = ImportState.ChooseFile()
    }

    // classId: lớp để xếp học sinh vào, null là không xếp. Học sinh trong file đã có tài khoản
    // thì không tạo lại, nhưng vẫn được xếp vào lớp.
    fun importStudents(classId: String?) {
        val current = _state.value as? ImportState.Preview ?: return
        if (current.saving) return
        val students = current.preview.newStudents
        val alsoEnrollIds = if (classId != null) current.preview.existingIds else emptyList()
        if (students.isEmpty() && alsoEnrollIds.isEmpty()) {
            _errorMessage.value = NOTHING_TO_IMPORT
            return
        }
        _state.value = current.copy(saving = true)
        viewModelScope.launch {
            try {
                // Server sinh mật khẩu tạm và trả về cùng tài khoản đã tạo (theo lô ≤200 dòng)
                val created = store.importStudents(students, classId, alsoEnrollIds)
                _finished.value = ImportResult(
                    message = summary(created.size, classId, created.size + alsoEnrollIds.size),
                    accounts = created,
                    accountsFile = if (created.isEmpty()) null else accountsFile(created)
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: StudentImportException) {
                if (e.created.isEmpty()) {
                    _state.value = current
                    _errorMessage.value = e.message
                } else {
                    // Một số lô đã tạo xong: đưa mật khẩu tạm của chúng cho admin kèm lý do dừng
                    _finished.value = ImportResult(
                        message = summary(e.created.size, classId, e.created.size + alsoEnrollIds.size),
                        accounts = e.created,
                        accountsFile = accountsFile(e.created),
                        warning = e.message
                    )
                }
            } catch (e: Exception) {
                _state.value = current
                _errorMessage.value = if (e is ApiError) e.message else IMPORT_FAILED
            }
        }
    }

    fun exportTemplate() {
        viewModelScope.launch {
            try {
                val bytes = withContext(worker) {
                    val out = ByteArrayOutputStream()
                    XlsxWriter.write(StudentImport.templateSheets(), out)
                    out.toByteArray()
                }
                _template.value = ExportedReport(StudentImport.TEMPLATE_FILE_NAME, bytes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _errorMessage.value = "Không tạo được file mẫu!"
            }
        }
    }

    // Màn hình gọi các hàm này sau khi xử lý sự kiện một lần, để nó không bị phát lại khi xoay màn hình
    fun clearTemplate() {
        _template.value = null
    }

    fun clearErrorMessage() {
        _errorMessage.value = null
    }

    // Lúc này tài khoản đã được lưu: không tạo được file thì không được coi là thất bại,
    // mật khẩu vẫn đang hiện trên màn hình
    private suspend fun accountsFile(accounts: List<ImportedStudent>): ExportedReport? = try {
        val date = now()
        val createdAt = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(date)
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(date)
        val bytes = withContext(worker) {
            val out = ByteArrayOutputStream()
            XlsxWriter.write(StudentImport.accountSheets(accounts, createdAt), out)
            out.toByteArray()
        }
        ExportedReport(StudentImport.accountsFileName(timestamp), bytes)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private fun summary(created: Int, classId: String?, enrolled: Int): String {
        val className = _classes.value.orEmpty().firstOrNull { it.id == classId }?.name
        val parts = mutableListOf<String>()
        if (created > 0) parts.add("Đã nhập $created học sinh.")
        if (classId != null && enrolled > 0) {
            parts.add("Đã xếp $enrolled học sinh vào lớp${className?.let { " $it" }.orEmpty()}.")
        }
        return parts.joinToString(" ")
    }

    companion object {
        const val CANNOT_OPEN = "Không mở được file đã chọn."
        const val CANNOT_CHECK = "Không kiểm tra được các tài khoản đã có. Vui lòng kiểm tra kết nối mạng!"
        const val NOTHING_TO_IMPORT = "Không có học sinh nào để nhập."
        const val IMPORT_FAILED = "Nhập thất bại. Vui lòng kiểm tra kết nối mạng và thử lại!"
    }
}
