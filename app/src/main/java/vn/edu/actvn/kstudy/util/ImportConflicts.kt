package vn.edu.actvn.kstudy.util

// Biến phần `fields` của lỗi 409 IMPORT_CONFLICT ("students[3].username" -> lý do) thành các dòng lỗi
// theo dòng trong file Excel/CSV mà admin đang xem. Không phụ thuộc Android để test được.
object ImportConflicts {

    private val KEY = Regex("^students\\[(\\d+)]\\.(\\w+)$")
    private const val MAX_LINES = 10

    private fun label(field: String) = when (field) {
        "username" -> "tên đăng nhập"
        "studentCode" -> "mã sinh viên"
        "email" -> "email"
        "phone" -> "số điện thoại"
        "fullName" -> "họ tên"
        else -> field
    }

    // batch: các học sinh của lô đã gửi (chỉ số trong `fields` là chỉ số trong lô). Trả về từng dòng một câu,
    // sắp theo dòng trong file, tối đa MAX_LINES dòng rồi "và N lỗi khác".
    fun describe(fields: Map<String, String>, batch: List<ImportedStudent>): List<String> {
        val parsed = fields.mapNotNull { (key, reason) ->
            val match = KEY.matchEntire(key) ?: return@mapNotNull null
            val index = match.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            val line = batch.getOrNull(index)?.line ?: 0
            Triple(line, label(match.groupValues[2]), reason)
        }.sortedBy { it.first }
        val lines = parsed.take(MAX_LINES).map { (line, field, reason) ->
            val where = if (line > 0) "Dòng $line" else "Một dòng"
            "$where ($field): $reason"
        }
        val more = parsed.size - lines.size
        return if (more > 0) lines + "và $more lỗi khác" else lines
    }
}
