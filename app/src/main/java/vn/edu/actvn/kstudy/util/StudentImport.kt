package vn.edu.actvn.kstudy.util

import vn.edu.actvn.kstudy.data.model.PersonalInfo
import vn.edu.actvn.kstudy.data.model.Student
import java.text.Normalizer
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale

// Một học sinh đọc từ file import, kèm tài khoản sẽ tạo cho họ
data class ImportedStudent(
    val username: String,
    // Mật khẩu tạm: để TRỐNG khi đọc file (không có cột mật khẩu), do SERVER sinh khi tạo tài khoản và
    // được điền vào bản trả về của import để admin chép/xuất file Excel. Học sinh phải đổi ở lần đăng nhập đầu.
    val password: String,
    val student: Student,
    // Dòng của học sinh này trong file (đếm từ 1 như bảng tính), để báo lỗi 409 IMPORT_CONFLICT đúng dòng
    val line: Int = 0
)

enum class ImportRowStatus {
    NEW,      // sẽ được tạo
    EXISTING, // mã sinh viên đã có trong hệ thống: không tạo gì
    INVALID   // bị bỏ qua, `note` nói lý do
}

// Một dòng của file như màn xem trước hiển thị
data class ImportRow(
    val line: Int, // số dòng trong file, đếm từ 1 như bảng tính
    val entry: ImportedStudent,
    val status: ImportRowStatus,
    val note: String = "",
    val existingId: String = "" // với EXISTING: tài khoản đang có mã sinh viên này
)

data class ImportPreview(val rows: List<ImportRow>) {
    val newStudents: List<ImportedStudent>
        get() = rows.filter { it.status == ImportRowStatus.NEW }.map { it.entry }
    val existingIds: List<String>
        get() = rows.filter { it.status == ImportRowStatus.EXISTING }.map { it.existingId }
    val invalidCount: Int
        get() = rows.count { it.status == ImportRowStatus.INVALID }
}

// Những gì hệ thống đã có, đều viết thường: tên đăng nhập và email của mọi tài khoản,
// và id tài khoản của từng học sinh theo mã sinh viên
data class ExistingAccounts(
    val usernames: Set<String> = emptySet(),
    val studentIdsByCode: Map<String, String> = emptyMap(),
    val emails: Set<String> = emptySet()
)

// Biến các dòng của bảng tính thành danh sách học sinh cần tạo; không phụ thuộc Android để test được
object StudentImport {

    // Một file nhập tối đa từng này học sinh; gửi lên server theo lô BATCH_SIZE (hợp đồng: tối đa 200 dòng mỗi lần
    // và 3 lần import mỗi phút cho mỗi admin, nên 400 dòng = 2 lô)
    const val MAX_STUDENTS = 400
    const val BATCH_SIZE = 200

    const val TEMPLATE_FILE_NAME = "mau_danh_sach_hoc_sinh.xlsx"

    const val NO_HEADER = "Không tìm thấy dòng tiêu đề. File cần có các cột Họ và tên, Mã sinh viên và Lớp."
    const val NO_CLASS_COLUMN = "File thiếu cột Lớp. Hãy thêm cột này rồi chọn lại file."
    const val NO_STUDENTS = "File không có học sinh nào bên dưới dòng tiêu đề."
    const val TOO_MANY = "File có quá nhiều học sinh (mỗi lần nhập tối đa $MAX_STUDENTS)."

    const val ALREADY_EXISTS = "Đã có trong hệ thống"
    const val USERNAME_HAS_WHITESPACE = "Tên đăng nhập không được chứa khoảng trắng"
    const val USERNAME_TAKEN = "Tên đăng nhập đã có người dùng"
    const val INVALID_BIRTH_DATE = "Ngày sinh không hợp lệ (cần dạng ngày/tháng/năm, từ năm 1901 đến nay)"
    const val INVALID_USERNAME = "Tên đăng nhập phải dài 3-50 ký tự, chỉ gồm chữ thường, số, dấu chấm, gạch dưới"
    const val INVALID_CODE = "Mã sinh viên chỉ gồm chữ và số (tối đa 20 ký tự)"
    const val INVALID_PHONE = "Số điện thoại không hợp lệ (9-15 chữ số)"
    const val EMAIL_TAKEN = "Email đã có người dùng"
    const val NAME_TOO_LONG = "Họ tên quá dài (tối đa 100 ký tự)"

    // Luật của server (hợp đồng POST /api/admin/users): kiểm trước để báo đúng dòng, server vẫn kiểm lại
    private val USERNAME_PATTERN = Regex("^[a-z0-9._]{3,50}$")
    private val CODE_PATTERN = Regex("^[A-Za-z0-9]{1,20}$")
    private val PHONE_PATTERN = Regex("^\\+?[0-9]{9,15}$")

    // Chỉ tìm dòng tiêu đề ở đầu file: phía trên nó có thể có dòng tiêu đề chung của bảng
    private const val HEADER_SEARCH_ROWS = 30

    // Các cột của file, mỗi cột kèm các tiêu đề để nhận ra nó (xem `key`)
    private enum class Column(vararg val headers: String) {
        FULL_NAME("hovaten", "hoten", "hovatenhocsinh", "hovatensinhvien", "hotenhocsinh", "hotensinhvien", "tenhocsinh", "tensinhvien", "fullname", "name"),
        // Danh sách lớp thường tách tên thành hai cột
        LAST_NAME("hodem", "holot", "hovatendem", "hovadem", "ho", "lastname"),
        FIRST_NAME("ten", "firstname"),
        CODE("masinhvien", "masv", "mssv", "msv", "mahocsinh", "mahs", "mshs", "maso", "masosinhvien", "masohocsinh", "studentcode", "studentid", "code"),
        CLASS("lop", "tenlop", "lopchuyennganh", "lopsinhvien", "lopquanly", "class", "classname"),
        MAJOR("nganh", "nganhhoc", "khoa", "khoanganh", "khoanganhhoc", "chuyennganh", "major"),
        PHONE("sodienthoai", "sdt", "dienthoai", "sodt", "phone", "phonenumber"),
        EMAIL("email", "diachiemail", "thudientu", "mail"),
        BIRTH_DATE("ngaysinh", "ngaythangnamsinh", "sinhngay", "dateofbirth", "birthday", "birthdate", "dob"),
        GENDER("gioitinh", "phai", "gender", "sex"),
        ADDRESS("diachi", "noio", "quequan", "address"),
        // Không còn cột mật khẩu: server sinh mật khẩu tạm; cột "Mật khẩu" nếu có trong file bị bỏ qua
        USERNAME("tendangnhap", "taikhoan", "tentaikhoan", "username", "user")
    }

    private val COLUMN_BY_HEADER: Map<String, Column> =
        Column.values().flatMap { column -> column.headers.map { it to column } }.toMap()

    // Ném ImportFileException khi cả file không dùng được
    fun preview(rows: List<List<String>>, existing: ExistingAccounts = ExistingAccounts()): ImportPreview {
        val headerIndex = rows.take(HEADER_SEARCH_ROWS).indexOfFirst { isHeader(columnsOf(it)) }
        if (headerIndex < 0) throw ImportFileException(NO_HEADER)
        val columns = columnsOf(rows[headerIndex])
        if (Column.CLASS !in columns) throw ImportFileException(NO_CLASS_COLUMN)

        // Khóa mã sinh viên của tài khoản có sẵn cũng về chữ hoa, để so trùng không phân biệt hoa/thường
        val existingByCode = existing.studentIdsByCode.mapKeys { StudentCodes.normalize(it.key) }
        val lineOfCode = HashMap<String, Int>()
        val lineOfUsername = HashMap<String, Int>()
        val lineOfEmail = HashMap<String, Int>()
        val result = ArrayList<ImportRow>()

        for (index in headerIndex + 1 until rows.size) {
            val row = rows[index]
            fun cell(column: Column): String = columns[column]?.let { row.getOrNull(it) }.orEmpty().clean()

            val name = cell(Column.FULL_NAME).ifEmpty { "${cell(Column.LAST_NAME)} ${cell(Column.FIRST_NAME)}".trim() }
            val code = StudentCodes.normalize(cell(Column.CODE)) // chữ hoa như server
            // Empty rows, and notes under the list such as "Tổng số: 40 sinh viên"
            if (name.isEmpty() && code.isEmpty()) continue
            if (result.size == MAX_STUDENTS) throw ImportFileException(TOO_MANY)

            val line = index + 1
            val className = cell(Column.CLASS)
            // Server chỉ nhận tên đăng nhập chữ thường: "Admin" trong file được hiểu là "admin"
            val username = cell(Column.USERNAME).lowercase().ifEmpty { code.lowercase().filterNot { it.isWhitespace() } }
            val email = cell(Column.EMAIL)
            val phone = normalizePhone(cell(Column.PHONE))
            val birthDate = cell(Column.BIRTH_DATE)
            val normalizedBirthDate = normalizeDate(birthDate)

            val entry = ImportedStudent(
                username = username,
                password = "",
                line = line,
                student = Student(
                    name = name,
                    studentCode = code,
                    className = className,
                    major = cell(Column.MAJOR),
                    phone = phone,
                    personal = PersonalInfo(
                        email = email,
                        dateOfBirth = normalizedBirthDate ?: birthDate,
                        gender = normalizeGender(cell(Column.GENDER)),
                        address = cell(Column.ADDRESS)
                    )
                )
            )

            val codeKey = code // đã chuẩn hóa chữ hoa: so trùng không phân biệt hoa/thường
            val usernameKey = username.lowercase()
            val firstLineOfCode = if (code.isEmpty()) null else lineOfCode.putIfAbsent(codeKey, line)
            val firstLineOfUsername = if (username.isEmpty()) null else lineOfUsername.putIfAbsent(usernameKey, line)
            val emailKey = email.lowercase()
            val firstLineOfEmail = if (email.isEmpty()) null else lineOfEmail.putIfAbsent(emailKey, line)

            val missing = listOfNotNull(
                "họ tên".takeIf { name.isEmpty() },
                "mã sinh viên".takeIf { code.isEmpty() },
                "lớp".takeIf { className.isEmpty() }
            )
            val existingId = existingByCode[codeKey]
            val problem = when {
                missing.isNotEmpty() -> "Thiếu ${missing.joinToString(", ")}"
                firstLineOfCode != null -> "Trùng mã sinh viên với dòng $firstLineOfCode"
                !CODE_PATTERN.matches(code) -> INVALID_CODE
                name.length > 100 -> NAME_TOO_LONG
                existingId != null -> null
                username.any { it.isWhitespace() } -> USERNAME_HAS_WHITESPACE
                !USERNAME_PATTERN.matches(username) -> INVALID_USERNAME
                !ProfileRules.isValidEmail(email) || email.length > 254 -> ProfileRules.INVALID_EMAIL
                phone.isNotEmpty() && !PHONE_PATTERN.matches(phone) -> INVALID_PHONE
                normalizedBirthDate == null || !isPlausibleBirthDate(normalizedBirthDate) -> INVALID_BIRTH_DATE
                firstLineOfUsername != null -> "Trùng tên đăng nhập với dòng $firstLineOfUsername"
                usernameKey in existing.usernames -> USERNAME_TAKEN
                firstLineOfEmail != null -> "Trùng email với dòng $firstLineOfEmail"
                emailKey in existing.emails -> EMAIL_TAKEN
                else -> null
            }
            result.add(
                when {
                    problem != null -> ImportRow(line, entry, ImportRowStatus.INVALID, problem)
                    existingId != null -> ImportRow(line, entry, ImportRowStatus.EXISTING, ALREADY_EXISTS, existingId)
                    else -> ImportRow(line, entry, ImportRowStatus.NEW)
                }
            )
        }

        if (result.isEmpty()) throw ImportFileException(NO_STUDENTS)
        return ImportPreview(result)
    }

    // Năm sinh sau 1900 và trước hôm nay (hợp đồng: ngày sinh trong quá khứ, sau 1900-01-01); chuỗi dạng dd/MM/yyyy hoặc ""
    private fun isPlausibleBirthDate(date: String): Boolean {
        if (date.isEmpty()) return true
        return try {
            val parsed = java.time.LocalDate.parse(date, java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.US))
            parsed.isAfter(java.time.LocalDate.of(1900, 1, 1)) && parsed.isBefore(java.time.LocalDate.now())
        } catch (e: java.time.format.DateTimeParseException) {
            false
        }
    }

    // Một workbook trống để điền: danh sách ở sheet đầu, hướng dẫn điền ở sheet thứ hai
    fun templateSheets(): List<XlsxSheet> {
        val headers = listOf(
            "Họ và tên" to 28, "Mã sinh viên" to 16, "Lớp" to 12, "Ngành" to 24, "Số điện thoại" to 16,
            "Email" to 28, "Ngày sinh" to 14, "Giới tính" to 12, "Địa chỉ" to 32
        )
        val notes = listOf(
            "Điền mỗi học sinh một dòng ở sheet Danh sách, ngay bên dưới dòng tiêu đề.",
            "Bắt buộc có Họ và tên, Mã sinh viên và Lớp. Các cột còn lại có thể để trống.",
            "Ngày sinh ghi dạng ngày/tháng/năm, ví dụ 15/03/2004. Giới tính ghi Nam, Nữ hoặc Khác.",
            "Mỗi học sinh được tạo một tài khoản: tên đăng nhập là mã sinh viên viết thường " +
                "(3-50 ký tự: chữ thường, số, dấu chấm, gạch dưới), mật khẩu tạm do máy chủ tạo ngẫu nhiên " +
                "và hiện ra một lần sau khi nhập.",
            "Muốn tự đặt tên đăng nhập, thêm cột Tên đăng nhập vào sheet Danh sách. Không có cột mật khẩu: máy chủ luôn tự tạo.",
            "Học sinh phải đổi mật khẩu ở lần đăng nhập đầu tiên.",
            "Học sinh đã có mã sinh viên trong hệ thống sẽ không bị tạo lại."
        )
        return listOf(
            XlsxSheet(
                name = "Danh sách",
                rows = listOf(headers.map { XlsxCell.text(it.first, XlsxStyle.HEADER) }),
                columnWidths = headers.map { it.second }
            ),
            XlsxSheet(
                name = "Hướng dẫn",
                rows = listOf(listOf(XlsxCell.text("Cách điền danh sách học sinh", XlsxStyle.TITLE))) +
                    notes.map { listOf(XlsxCell.text(it, XlsxStyle.DEFAULT)) },
                columnWidths = listOf(100)
            )
        )
    }

    // Các tài khoản vừa tạo kèm mật khẩu tạm, để admin phát cho học sinh. Đây là nơi duy nhất
    // các mật khẩu đó được ghi ra: server chỉ giữ bản băm.
    fun accountSheets(accounts: List<ImportedStudent>, createdAt: String): List<XlsxSheet> {
        val headers = listOf(
            "STT" to 6, "Họ và tên" to 28, "Mã sinh viên" to 16, "Lớp" to 12,
            "Tên đăng nhập" to 18, "Mật khẩu ban đầu" to 18
        )
        val rows = ArrayList<List<XlsxCell>>()
        rows.add(listOf(XlsxCell("DANH SÁCH TÀI KHOẢN HỌC SINH", style = XlsxStyle.TITLE)))
        rows.add(
            listOf(
                XlsxCell(
                    "Tạo lúc $createdAt. Mật khẩu ban đầu chỉ dùng cho lần đăng nhập đầu tiên: " +
                        "học sinh phải đổi mật khẩu ngay sau khi đăng nhập."
                )
            )
        )
        rows.add(emptyList())
        rows.add(headers.map { XlsxCell.text(it.first, XlsxStyle.HEADER) })
        accounts.forEachIndexed { index, account ->
            rows.add(
                listOf(
                    XlsxCell.number(index + 1),
                    XlsxCell.text(account.student.name),
                    XlsxCell.text(account.student.studentCode, XlsxStyle.BODY_CENTER),
                    XlsxCell.text(account.student.className, XlsxStyle.BODY_CENTER),
                    XlsxCell.text(account.username),
                    XlsxCell.text(account.password)
                )
            )
        }
        return listOf(XlsxSheet("Tài khoản", rows, headers.map { it.second }))
    }

    // e.g. "TaiKhoan_HocSinh_20261014_1130.xlsx"
    fun accountsFileName(timestamp: String) = "TaiKhoan_HocSinh_$timestamp.xlsx"

    // A header is told by what it means, not by how it is typed: "Mã sinh viên", "MÃ SINH VIÊN",
    // "Ma sinh vien" and "Mã sinh viên (*)" all give "masinhvien"
    internal fun key(header: String): String {
        val withoutNote = header.replace(Regex("\\(.*?\\)"), "")
        val withoutMarks = Normalizer.normalize(withoutNote.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace('đ', 'd')
        return withoutMarks.filter { it.isLetterOrDigit() }
    }

    // Vị trí từng cột đã biết trong dòng tiêu đề; hai cột cùng nghĩa thì cột đầu thắng
    private fun columnsOf(row: List<String>): Map<Column, Int> {
        val columns = HashMap<Column, Int>()
        row.forEachIndexed { index, header ->
            COLUMN_BY_HEADER[key(header)]?.let { columns.putIfAbsent(it, index) }
        }
        return columns
    }

    private fun isHeader(columns: Map<Column, Int>): Boolean =
        Column.CODE in columns && (Column.FULL_NAME in columns || Column.FIRST_NAME in columns)

    // Ô thường có khoảng trắng và ký tự xuống dòng thừa, nhất là khi sao chép từ tài liệu
    private fun String.clean(): String = trim().replace(Regex("\\s+"), " ")

    // Bảng tính lưu "0912345678" gõ vào ô số thành 912345678
    internal fun normalizePhone(phone: String): String {
        val digits = phone.filterNot { it.isWhitespace() || it == '.' || it == '-' }
        return if (digits.matches(Regex("[1-9]\\d{8}"))) "0$digits" else digits
    }

    internal fun normalizeGender(gender: String): String = when (key(gender)) {
        "" -> ""
        "nam", "male", "m" -> "Nam"
        "nu", "female", "f" -> "Nữ"
        else -> "Khác"
    }

    // Trả về ngày dạng dd/MM/yyyy, "" cho ô trống và null cho ngày không tồn tại
    internal fun normalizeDate(date: String): String? {
        if (date.isEmpty()) return ""
        val dayFirst = Regex("(\\d{1,2})[/.\\-](\\d{1,2})[/.\\-](\\d{4})").matchEntire(date)
        val yearFirst = Regex("(\\d{4})-(\\d{1,2})-(\\d{1,2})").matchEntire(date)
        val (day, month, year) = when {
            dayFirst != null -> dayFirst.groupValues.drop(1).map { it.toInt() }
            yearFirst != null -> yearFirst.groupValues.drop(1).map { it.toInt() }.reversed()
            else -> return null
        }
        return try {
            // Không dễ dãi: 31/02 là lỗi chứ không tự thành 03/03
            GregorianCalendar().apply {
                isLenient = false
                clear()
                set(year, month - 1, day)
            }.get(Calendar.DAY_OF_MONTH)
            String.format(Locale.US, "%02d/%02d/%04d", day, month, year)
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}
