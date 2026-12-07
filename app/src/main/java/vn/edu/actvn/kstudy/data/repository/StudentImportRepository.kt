package vn.edu.actvn.kstudy.data.repository

import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import vn.edu.actvn.kstudy.data.model.CourseClass
import vn.edu.actvn.kstudy.data.model.Role
import vn.edu.actvn.kstudy.data.remote.Api
import vn.edu.actvn.kstudy.data.remote.ApiClass
import vn.edu.actvn.kstudy.data.remote.ApiError
import vn.edu.actvn.kstudy.data.remote.ApiUser
import vn.edu.actvn.kstudy.data.remote.mapObjects
import vn.edu.actvn.kstudy.util.ApiDates
import vn.edu.actvn.kstudy.util.ExistingAccounts
import vn.edu.actvn.kstudy.util.ImportConflicts
import vn.edu.actvn.kstudy.util.ImportedStudent
import vn.edu.actvn.kstudy.util.StudentCodes
import vn.edu.actvn.kstudy.util.StudentImport

// Import dừng giữa chừng: các lô trước đó ĐÃ tạo tài khoản (mật khẩu tạm chỉ có ở `created`, server không
// trả lại lần nữa) nên phải đưa cho admin cùng thông báo lỗi.
class StudentImportException(
    message: String,
    val created: List<ImportedStudent>,
    cause: Throwable? = null,
) : Exception(message, cause)

// Những gì việc import danh sách học sinh cần từ backend. Là interface để ViewModel
// test được bằng bản giả chạy trong bộ nhớ.
interface StudentImportStore {
    suspend fun getExistingAccounts(): ExistingAccounts
    suspend fun getClasses(): List<CourseClass>

    // Tạo tài khoản (server sinh mật khẩu tạm) và, khi có lớp, xếp họ cùng alsoEnrollIds (sinh viên đã có tài khoản)
    // vào lớp. Trả về các học sinh đã tạo kèm mật khẩu tạm trong `password`. Ném StudentImportException nếu lỗi
    // sau khi một số lô đã tạo xong (xem created).
    suspend fun importStudents(students: List<ImportedStudent>, classId: String?, alsoEnrollIds: List<String>): List<ImportedStudent>
}

class StudentImportRepository : StudentImportStore {

    // Mọi tài khoản (cả đã khóa: tên đăng nhập, mã sinh viên, email vẫn bị giữ chỗ)
    override suspend fun getExistingAccounts(): ExistingAccounts {
        val users = JSONArray(Api.client().get("admin/users")).mapObjects(ApiUser::from)
        val usernames = HashSet<String>()
        val emails = HashSet<String>()
        val studentIdsByCode = HashMap<String, String>()
        for (user in users) {
            usernames.add(user.username.trim().lowercase())
            if (user.email.isNotBlank()) emails.add(user.email.trim().lowercase())
            val code = user.studentCode.trim()
            if (user.role == Role.STUDENT && code.isNotEmpty()) studentIdsByCode[StudentCodes.normalize(code)] = user.id.toString()
        }
        return ExistingAccounts(usernames, studentIdsByCode, emails)
    }

    override suspend fun getClasses(): List<CourseClass> =
        JSONArray(Api.client().get("classes")).mapObjects(ApiClass::from).map { it.toCourseClass() }

    override suspend fun importStudents(
        students: List<ImportedStudent>, classId: String?, alsoEnrollIds: List<String>
    ): List<ImportedStudent> {
        val classApiId = classId?.let { apiId(it) }
        // Xếp sinh viên có sẵn vào lớp TRƯỚC (lặp lại vô hại): lỗi ở bước này chưa làm mất mật khẩu tạm nào
        if (classApiId != null && alsoEnrollIds.isNotEmpty()) {
            for (chunk in alsoEnrollIds.map { apiId(it) }.chunked(StudentImport.BATCH_SIZE)) {
                Api.client().post(
                    "admin/classes/$classApiId/members",
                    JSONObject().put("studentIds", JSONArray(chunk))
                )
            }
        }
        val created = ArrayList<ImportedStudent>()
        for (batch in batches(students)) {
            try {
                created += importWithRetry(batch, classApiId)
            } catch (e: ApiError) {
                throw StudentImportException(describe(e, batch, created.isNotEmpty()), created.toList(), e)
            }
        }
        return created
    }

    // Chia lô: tối đa BATCH_SIZE dòng VÀ thân JSON dưới MAX_BODY_BYTES (server từ chối thân trên 64 KB: 413;
    // 200 dòng có địa chỉ tiếng Việt dài có thể vượt)
    internal fun batches(students: List<ImportedStudent>): List<List<ImportedStudent>> {
        val result = ArrayList<List<ImportedStudent>>()
        var current = ArrayList<ImportedStudent>()
        var bytes = BODY_OVERHEAD_BYTES
        for (entry in students) {
            val rowBytes = rowJson(entry).toString().toByteArray(Charsets.UTF_8).size + 1
            if (current.isNotEmpty() && (current.size >= StudentImport.BATCH_SIZE || bytes + rowBytes > MAX_BODY_BYTES)) {
                result += current
                current = ArrayList()
                bytes = BODY_OVERHEAD_BYTES
            }
            current += entry
            bytes += rowBytes
        }
        if (current.isNotEmpty()) result += current
        return result
    }

    private fun rowJson(entry: ImportedStudent): JSONObject = JSONObject()
        .put("username", entry.username)
        .put("fullName", entry.student.name)
        .put("studentCode", StudentCodes.normalize(entry.student.studentCode))
        .putNullable("email", entry.student.personal.email)
        .putNullable("phone", entry.student.phone)
        .putNullable("gender", ApiDates.genderToApi(entry.student.personal.gender))
        .putNullable("dateOfBirth", ApiDates.appDateToIso(entry.student.personal.dateOfBirth))
        .putNullable("address", entry.student.personal.address)
        .putNullable("major", entry.student.major)
        .putNullable("className", entry.student.className)

    // Server giới hạn 3 lần import/phút/admin (429) và mỗi lúc một lượt import toàn server (503 IMPORT_BUSY):
    // chờ đúng Retry-After (tối đa 60 giây) rồi gửi lại lô đó. Cả hai lỗi xảy ra trước khi server tạo tài khoản nào
    // nên gửi lại không tạo trùng.
    private suspend fun importWithRetry(batch: List<ImportedStudent>, classApiId: Long?): List<ImportedStudent> {
        repeat(MAX_RATE_LIMIT_RETRIES) {
            try {
                return importBatch(batch, classApiId)
            } catch (e: ApiError) {
                val wait = e.retryAfterSeconds
                val retryable = e.httpStatus == 429 || (e.httpStatus == 503 && e.code == "IMPORT_BUSY")
                if (!retryable || wait == null || wait > 60) throw e
                delay(wait * 1000L)
            }
        }
        return importBatch(batch, classApiId)
    }

    // Một lô: tất cả hoặc không (409 IMPORT_CONFLICT không tạo tài khoản nào của lô này)
    private suspend fun importBatch(batch: List<ImportedStudent>, classApiId: Long?): List<ImportedStudent> {
        val rows = JSONArray()
        for (entry in batch) rows.put(rowJson(entry))
        val body = JSONObject().put("students", rows)
        if (classApiId != null) body.put("classId", classApiId)
        val items = JSONObject(Api.client().post("admin/users/import", body)).getJSONArray("created")
        // Ghép lại theo tên đăng nhập: không phụ thuộc thứ tự server trả về
        val passwords = HashMap<String, String>()
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            passwords[item.getJSONObject("user").getString("username").lowercase()] = item.getString("temporaryPassword")
        }
        return batch.map { it.copy(password = passwords[it.username.lowercase()].orEmpty()) }
    }

    private fun describe(e: ApiError, batch: List<ImportedStudent>, partial: Boolean): String {
        val base = if (e.code == "IMPORT_CONFLICT") {
            val lines = ImportConflicts.describe(e.fields, batch)
            (listOf("Có dòng trùng hoặc không hợp lệ, không tạo tài khoản nào của lô này:") + lines).joinToString("\n")
        } else {
            e.message
        }
        return if (partial) "$base\nCác lô trước đó đã được tạo, hãy lưu mật khẩu tạm của chúng." else base
    }

    companion object {
        // Server: 64 KB; chừa lề cho classId và ngoặc
        internal const val MAX_BODY_BYTES = 60_000
        private const val BODY_OVERHEAD_BYTES = 64
        private const val MAX_RATE_LIMIT_RETRIES = 2
    }
}
