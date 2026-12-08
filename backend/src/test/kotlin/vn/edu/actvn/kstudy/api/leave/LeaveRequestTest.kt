package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.classroom.ClassMember
import vn.edu.actvn.kstudy.api.classroom.ClassMemberRepository
import vn.edu.actvn.kstudy.api.classroom.CourseClass
import vn.edu.actvn.kstudy.api.classroom.CourseClassRepository
import vn.edu.actvn.kstudy.api.user.Role
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readBytes

class LeaveRequestTest : IntegrationTest() {
    @Autowired lateinit var classes: CourseClassRepository
    @Autowired lateinit var members: ClassMemberRepository
    @Value("\${app.storage.dir}") lateinit var storageDir: String

    private var classId = 0L
    private var otherClassId = 0L
    private lateinit var teacher: String      // gv01: dạy lớp A
    private lateinit var otherTeacher: String // gv02: dạy lớp B
    private lateinit var student: String      // sv01: học lớp A
    private lateinit var classmate: String    // sv02: học lớp A
    private lateinit var outsider: String     // sv03: không học lớp nào
    private lateinit var admin: String

    private val reason = "Em bị sốt xuất huyết, có giấy của bệnh viện"
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + "SECRET-MARKER-NOI-DUNG-ANH".toByteArray()
    private val pdf = "%PDF-1.4\nSECRET-MARKER-PDF\n%%EOF".toByteArray()
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + "JFIF-SECRET-MARKER".toByteArray()

    @BeforeEach
    fun setUp() {
        cleanStorage()
        val gv1 = createUser("gv01", Role.TEACHER)
        val gv2 = createUser("gv02", Role.TEACHER)
        createUser("admin", Role.ADMIN)
        val sv1 = createUser("sv01", Role.STUDENT, "AT1")
        val sv2 = createUser("sv02", Role.STUDENT, "AT2")
        createUser("sv03", Role.STUDENT, "AT3")
        classId = classes.save(CourseClass("AT18A", "2026-2027", "301", gv1.id!!, clock.instant(), schedule = ALL_WEEK_SCHEDULE)).id!!
        otherClassId = classes.save(CourseClass("AT18B", "2026-2027", "302", gv2.id!!, clock.instant(), schedule = ALL_WEEK_SCHEDULE)).id!!
        members.saveAll(listOf(ClassMember(classId, sv1.id!!), ClassMember(classId, sv2.id!!)))
        teacher = login("gv01"); otherTeacher = login("gv02"); admin = login("admin")
        student = login("sv01"); classmate = login("sv02"); outsider = login("sv03")
    }

    @AfterEach
    fun cleanStorage() {
        Path.of(storageDir).toFile().deleteRecursively()
    }

    // ---- luồng chính ----

    @Test
    fun `gui don co file, giang vien duyet, diem danh thanh co phep va audit ghi gia tri cu moi`() {
        val sessionId = openSession()
        val created = submit(classId, session(sessionId), student, file("giay-kham.png", png), file("don-thuoc.pdf", pdf))
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.status").value("PENDING"))
            .andExpect(jsonPath("$.reason").value(reason))
            .andExpect(jsonPath("$.attachments.length()").value(2))
        val id = json<Int>(created, "$.id")
        val studentId = users.findByUsername("sv01")!!.id

        // Chưa có bản ghi điểm danh nào: duyệt sẽ tạo bản ghi EXCUSED
        post("/api/leave-requests/$id/approve", mapOf("note" to "Đã xem giấy khám"), teacher)
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.status").value("APPROVED"))
            .andExpect(jsonPath("$.reviewNote").value("Đã xem giấy khám"))
        assertThat(jdbc.queryForObject("SELECT status FROM attendance_records WHERE session_id = ? AND student_id = ?", String::class.java, sessionId, studentId))
            .isEqualTo("EXCUSED")

        assertThat(auditActions()).contains("LEAVE_REQUESTED", "LEAVE_APPROVED", "ATTENDANCE_EDITED")
        val edited = jdbc.queryForObject("SELECT details FROM audit_logs WHERE action = 'ATTENDANCE_EDITED'", String::class.java)!!
        assertThat(edited).contains("\"from\":null", "\"to\":\"EXCUSED\"")
        // Lý do nghỉ không bao giờ nằm trong audit log
        assertThat(jdbc.queryForList("SELECT details FROM audit_logs", String::class.java)).noneMatch { it!!.contains("sốt xuất huyết") }
    }

    @Test
    fun `duyet don cho phien da dong va sinh vien dang bi vang thi doi ABSENT thanh EXCUSED`() {
        val sessionId = openSession()
        post("/api/sessions/$sessionId/close", token = teacher).andExpect(status().isOk)
        val studentId = users.findByUsername("sv01")!!.id
        assertThat(attendanceStatus(sessionId, studentId!!)).isEqualTo("ABSENT")

        val id = json<Int>(submit(classId, session(sessionId), student).andExpect(status().isCreated), "$.id")
        post("/api/leave-requests/$id/approve", token = teacher).andExpect(status().isOk)

        assertThat(attendanceStatus(sessionId, studentId)).isEqualTo("EXCUSED")
        val edited = jdbc.queryForObject("SELECT details FROM audit_logs WHERE action = 'ATTENDANCE_EDITED'", String::class.java)!!
        assertThat(edited).contains("\"from\":\"ABSENT\"", "\"to\":\"EXCUSED\"")
        val approved = jdbc.queryForObject("SELECT details FROM audit_logs WHERE action = 'LEAVE_APPROVED'", String::class.java)!!
        assertThat(approved).contains("\"attendanceFrom\":\"ABSENT\"", "\"attendanceTo\":\"EXCUSED\"")
    }

    @Test
    fun `don gan voi mot ngay duoc duyet thi khong dong vao diem danh`() {
        val date = LocalDate.parse("2026-12-10")
        val id = json<Int>(submit(classId, mapOf("reason" to reason, "leaveDate" to date.toString()), student).andExpect(status().isCreated), "$.id")

        post("/api/leave-requests/$id/approve", token = teacher).andExpect(status().isOk).andExpect(jsonPath("$.leaveDate").value("2026-12-10"))
        assertThat(jdbc.queryForObject("SELECT count(*) FROM attendance_records", Long::class.java)).isZero()
        assertThat(auditActions()).doesNotContain("ATTENDANCE_EDITED")
    }

    @Test
    fun `tu choi can ghi chu, khong doi diem danh, va khong xu ly lai duoc`() {
        val sessionId = openSession()
        val id = json<Int>(submit(classId, session(sessionId), student).andExpect(status().isCreated), "$.id")

        post("/api/leave-requests/$id/reject", mapOf("note" to "  "), teacher)
            .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("NOTE_REQUIRED"))
        post("/api/leave-requests/$id/reject", mapOf("note" to "Thiếu giấy xác nhận"), teacher)
            .andExpect(status().isOk).andExpect(jsonPath("$.status").value("REJECTED")).andExpect(jsonPath("$.reviewNote").value("Thiếu giấy xác nhận"))

        assertThat(jdbc.queryForObject("SELECT count(*) FROM attendance_records", Long::class.java)).isZero()
        assertThat(auditActions()).contains("LEAVE_REJECTED")
        // Chỉ đơn đang chờ mới xử lý được
        post("/api/leave-requests/$id/approve", token = teacher).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("LEAVE_NOT_PENDING"))
        post("/api/leave-requests/$id/reject", mapOf("note" to "lại"), teacher).andExpect(status().isConflict)
        // Ghi chú của giảng viên và lý do được mã hóa trong DB
        assertThat(jdbc.queryForObject("SELECT review_note_enc FROM leave_requests", String::class.java)!!).startsWith("v1:").doesNotContain("Thiếu giấy")
    }

    @Test
    fun `moi sinh vien toi da mot don cho moi phien, bi tu choi roi thi gui lai duoc`() {
        val sessionId = openSession()
        val first = json<Int>(submit(classId, session(sessionId), student).andExpect(status().isCreated), "$.id")

        submit(classId, session(sessionId), student).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("LEAVE_ALREADY_PENDING"))
        // Bạn cùng lớp vẫn gửi được cho cùng phiên
        submit(classId, session(sessionId), classmate).andExpect(status().isCreated)

        post("/api/leave-requests/$first/reject", mapOf("note" to "Bổ sung minh chứng"), teacher).andExpect(status().isOk)
        submit(classId, session(sessionId), student).andExpect(status().isCreated)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM leave_requests WHERE status = 'PENDING'", Long::class.java)).isEqualTo(2)
    }

    @Test
    fun `danh sach, sinh vien chi thay don cua minh, giang vien va admin loc theo trang thai`() {
        val s1 = openSession()
        post("/api/sessions/$s1/close", token = teacher).andExpect(status().isOk)
        val s2 = openSession()
        val a = json<Int>(submit(classId, session(s1), student).andExpect(status().isCreated), "$.id")
        submit(classId, session(s2), student).andExpect(status().isCreated)
        submit(classId, session(s2), classmate).andExpect(status().isCreated)
        post("/api/leave-requests/$a/approve", token = teacher).andExpect(status().isOk)

        val mine = get("/api/leave-requests/me", student).andExpect(status().isOk).andExpect(jsonPath("$.totalItems").value(2))
        assertThat(json<List<String>>(mine, "$.items[*].studentCode")).containsExactly("AT1", "AT1")
        get("/api/leave-requests/me?status=APPROVED", student).andExpect(jsonPath("$.totalItems").value(1))
        get("/api/leave-requests/me", classmate).andExpect(jsonPath("$.totalItems").value(1))
        get("/api/leave-requests/me", outsider).andExpect(jsonPath("$.totalItems").value(0))

        get("/api/classes/$classId/leave-requests", teacher).andExpect(jsonPath("$.totalItems").value(3))
        get("/api/classes/$classId/leave-requests?status=PENDING", teacher).andExpect(jsonPath("$.totalItems").value(2))
        get("/api/classes/$classId/leave-requests?status=PENDING&page=0&size=1", teacher)
            .andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.totalItems").value(2))
        get("/api/classes/$classId/leave-requests?status=KHONG_CO", teacher).andExpect(status().isBadRequest)
        get("/api/classes/$classId/leave-requests", admin).andExpect(status().isOk).andExpect(jsonPath("$.totalItems").value(3))
    }

    // ---- upload ----

    @Test
    fun `tep luu ma hoa duoi ten UUID, tai ve dung noi dung voi header an toan`() {
        val sessionId = openSession()
        val created = submit(classId, session(sessionId), student, file("../../etc/giay kham.php", png, "text/html"), file("a.pdf", pdf), file("b.jpg", jpeg))
            .andExpect(status().isCreated)
        val id = json<Int>(created, "$.id")
        // Content-Type và đuôi file client gửi bị bỏ qua: loại file lấy theo magic bytes
        assertThat(json<List<String>>(created, "$.attachments[*].fileName")).containsExactly("giay kham.png", "a.pdf", "b.jpg")
        assertThat(json<List<String>>(created, "$.attachments[*].contentType")).containsExactly("image/png", "application/pdf", "image/jpeg")
        val attachmentIds = json<List<Int>>(created, "$.attachments[*].id")

        // Trên đĩa: tên UUID, không có đuôi, nội dung đã mã hóa (không lộ magic bytes lẫn chuỗi gốc)
        val onDisk = Path.of(storageDir).listDirectoryEntries()
        assertThat(onDisk).hasSize(3)
        onDisk.forEach { p ->
            assertThat(p.fileName.toString()).matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
            val raw = p.readBytes()
            assertThat(String(raw, Charsets.ISO_8859_1)).startsWith("v1:").doesNotContain("SECRET-MARKER")
        }
        // DB: lý do và tên tệp được mã hóa, có kích thước (không còn cột sha256: đã bỏ ở V4)
        assertThat(jdbc.queryForObject("SELECT reason_enc FROM leave_requests", String::class.java)!!).startsWith("v1:").doesNotContain("sốt xuất huyết")
        assertThat(jdbc.queryForObject("SELECT original_name_enc FROM leave_request_attachments WHERE id = ?", String::class.java, attachmentIds[0])!!).startsWith("v1:")
        val row = jdbc.queryForMap("SELECT size_bytes FROM leave_request_attachments WHERE id = ?", attachmentIds[0])
        assertThat(row["size_bytes"]).isEqualTo(png.size.toLong())

        val download = get("/api/leave-requests/$id/attachments/${attachmentIds[0]}", student)
            .andExpect(status().isOk)
            .andExpect(header().string("Content-Type", "image/png"))
            .andExpect(header().string("X-Content-Type-Options", "nosniff"))
            .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("attachment")))
            .andReturn().response
        assertThat(download.contentAsByteArray).isEqualTo(png)
        assertThat(download.getHeader("Content-Disposition")).doesNotContain("..", "/")
        // Giảng viên của lớp và admin cũng tải được
        get("/api/leave-requests/$id/attachments/${attachmentIds[1]}", teacher).andExpect(status().isOk).andExpect(header().string("Content-Type", "application/pdf"))
        get("/api/leave-requests/$id/attachments/${attachmentIds[2]}", admin).andExpect(status().isOk)
    }

    @Test
    fun `tep gia mao, rong, qua lon, qua nhieu va dinh dang la bi tu choi, khong de lai gi tren dia hay DB`() {
        val sessionId = openSession()
        val exe = "MZ\u0090\u0000 this is an executable".toByteArray()
        val svg = "<svg xmlns='http://www.w3.org/2000/svg'><script>alert(1)</script></svg>".toByteArray()
        val html = "<html><script>alert(1)</script></html>".toByteArray()
        val bigPng = png + ByteArray(1_048_576)

        // Đuôi .png và Content-Type image/png nhưng nội dung là exe/svg/html
        submit(classId, session(sessionId), student, file("anh.png", exe, "image/png"))
            .andExpect(status().isUnsupportedMediaType).andExpect(jsonPath("$.code").value("UNSUPPORTED_FILE_TYPE"))
        submit(classId, session(sessionId), student, file("anh.png", svg, "image/png")).andExpect(status().isUnsupportedMediaType)
        submit(classId, session(sessionId), student, file("anh.jpg", html, "image/jpeg")).andExpect(status().isUnsupportedMediaType)
        // Một tệp xấu trong nhiều tệp: cả đơn bị từ chối, tệp tốt cũng không được lưu
        submit(classId, session(sessionId), student, file("tot.png", png), file("xau.png", exe)).andExpect(status().isUnsupportedMediaType)
        submit(classId, session(sessionId), student, file("rong.png", ByteArray(0))).andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("EMPTY_FILE"))
        submit(classId, session(sessionId), student, file("lon.png", bigPng)).andExpect(status().isContentTooLarge).andExpect(jsonPath("$.code").value("FILE_TOO_LARGE"))
        submit(classId, session(sessionId), student, file("1.png", png), file("2.png", png), file("3.png", png), file("4.png", png))
            .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("TOO_MANY_FILES"))

        assertThat(jdbc.queryForObject("SELECT count(*) FROM leave_requests", Long::class.java)).isZero()
        assertThat(jdbc.queryForObject("SELECT count(*) FROM leave_request_attachments", Long::class.java)).isZero()
        val dir = Path.of(storageDir)
        assertThat(if (Files.exists(dir)) dir.listDirectoryEntries() else emptyList<Path>()).isEmpty()
    }

    @Test
    fun `du lieu dau vao sai bi tu choi`() {
        val sessionId = openSession()
        val today = LocalDate.now(clock)
        submit(classId, mapOf("reason" to ""), student).andExpect(status().isBadRequest)
        submit(classId, mapOf("reason" to "x".repeat(1001), "sessionId" to sessionId), student).andExpect(status().isBadRequest)
        // Phải có đúng một trong hai: phiên hoặc ngày
        submit(classId, mapOf("reason" to reason), student).andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_TARGET"))
        submit(classId, mapOf("reason" to reason, "sessionId" to sessionId, "leaveDate" to today.toString()), student).andExpect(status().isBadRequest)
        submit(classId, mapOf("reason" to reason, "leaveDate" to today.minusDays(400).toString()), student)
            .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_DATE"))
        submit(classId, mapOf("reason" to "y".repeat(1000), "leaveDate" to today.toString()), student).andExpect(status().isCreated)
    }

    // ---- bảo mật tối thiểu: sai vai trò, IDOR ----

    @Test
    fun `sai vai tro bi chan 403 va khong dang nhap bi 401`() {
        val sessionId = openSession()
        val id = json<Int>(submit(classId, session(sessionId), student).andExpect(status().isCreated), "$.id")

        // Giảng viên/admin không gửi đơn được
        submit(classId, session(sessionId), teacher).andExpect(status().isForbidden)
        submit(classId, session(sessionId), admin).andExpect(status().isForbidden)
        // Sinh viên không duyệt/từ chối/xem danh sách lớp được
        post("/api/leave-requests/$id/approve", token = student).andExpect(status().isForbidden)
        post("/api/leave-requests/$id/reject", mapOf("note" to "x"), student).andExpect(status().isForbidden)
        post("/api/leave-requests/$id/approve", token = classmate).andExpect(status().isForbidden)
        get("/api/classes/$classId/leave-requests", student).andExpect(status().isForbidden)
        // Admin xem được nhưng không duyệt thay giảng viên
        post("/api/leave-requests/$id/approve", token = admin).andExpect(status().isForbidden)
        get("/api/leave-requests/me", teacher).andExpect(status().isForbidden)
        // Không có token
        get("/api/leave-requests/$id").andExpect(status().isUnauthorized)
        post("/api/leave-requests/$id/approve").andExpect(status().isUnauthorized)
        assertThat(jdbc.queryForObject("SELECT status FROM leave_requests WHERE id = ?", String::class.java, id)).isEqualTo("PENDING")
    }

    @Test
    fun `giang vien lop khac va sinh vien khac khong thay, khong duyet, khong tai duoc (IDOR 404)`() {
        val sessionId = openSession()
        val created = submit(classId, session(sessionId), student, file("a.png", png)).andExpect(status().isCreated)
        val id = json<Int>(created, "$.id")
        val att = json<Int>(created, "$.attachments[0].id")

        // Giảng viên lớp B
        get("/api/classes/$classId/leave-requests", otherTeacher).andExpect(status().isNotFound)
        get("/api/leave-requests/$id", otherTeacher).andExpect(status().isNotFound)
        post("/api/leave-requests/$id/approve", token = otherTeacher).andExpect(status().isNotFound)
        post("/api/leave-requests/$id/reject", mapOf("note" to "x"), otherTeacher).andExpect(status().isNotFound)
        get("/api/leave-requests/$id/attachments/$att", otherTeacher).andExpect(status().isNotFound)
        // Sinh viên cùng lớp và sinh viên ngoài lớp
        for (token in listOf(classmate, outsider)) {
            get("/api/leave-requests/$id", token).andExpect(status().isNotFound)
            get("/api/leave-requests/$id/attachments/$att", token).andExpect(status().isNotFound)
        }
        // Id không tồn tại cho cùng kết quả với id của người khác (không lộ sự tồn tại)
        get("/api/leave-requests/999999", otherTeacher).andExpect(status().isNotFound)
        post("/api/leave-requests/999999/approve", token = teacher).andExpect(status().isNotFound)
        // Tệp có id đúng nhưng ghép với đơn khác
        val other = json<Int>(submit(classId, session(sessionId), classmate).andExpect(status().isCreated), "$.id")
        get("/api/leave-requests/$other/attachments/$att", classmate).andExpect(status().isNotFound)

        assertThat(jdbc.queryForObject("SELECT status FROM leave_requests WHERE id = ?", String::class.java, id)).isEqualTo("PENDING")
        assertThat(jdbc.queryForObject("SELECT count(*) FROM attendance_records", Long::class.java)).isZero()
    }

    @Test
    fun `gui don cho lop khong hoc hoac phien cua lop khac bi 404, studentId trong body bi bo qua`() {
        val sessionId = openSession()
        submit(otherClassId, mapOf("reason" to reason, "leaveDate" to LocalDate.now(clock).toString()), student).andExpect(status().isNotFound)
        submit(classId, session(sessionId), outsider).andExpect(status().isNotFound)
        // Phiên của lớp A gắn vào đơn của lớp B
        val otherSession = json<Int>(
            post("/api/classes/$otherClassId/sessions", mapOf("durationMinutes" to 15, "requireLocation" to false), otherTeacher).andExpect(status().isCreated), "$.id",
        )
        submit(classId, session(otherSession.toLong()), student).andExpect(status().isNotFound)

        // Cố mạo danh sv02 bằng studentId trong body: bị bỏ qua, đơn thuộc về người đang đăng nhập
        val forged = session(sessionId) + mapOf("studentId" to users.findByUsername("sv02")!!.id, "status" to "APPROVED")
        val id = json<Int>(submit(classId, forged, student).andExpect(status().isCreated), "$.id")
        assertThat(jdbc.queryForObject("SELECT student_id FROM leave_requests WHERE id = ?", Long::class.java, id)).isEqualTo(users.findByUsername("sv01")!!.id)
        assertThat(jdbc.queryForObject("SELECT status FROM leave_requests WHERE id = ?", String::class.java, id)).isEqualTo("PENDING")
    }

    // ---- helpers ----

    private class Upload(val name: String, val bytes: ByteArray, val contentType: String)

    private fun file(name: String, bytes: ByteArray, contentType: String = "application/octet-stream") = Upload(name, bytes, contentType)

    private fun session(sessionId: Long) = mapOf("reason" to reason, "sessionId" to sessionId)

    private fun submit(classId: Long, data: Map<String, Any?>, token: String, vararg files: Upload): ResultActions {
        val builder = MockMvcRequestBuilders.multipart("/api/classes/$classId/leave-requests")
            .file(MockMultipartFile("data", null, "application/json", mapper.writeValueAsBytes(data)))
            .header("Authorization", "Bearer $token")
        files.forEach { builder.file(MockMultipartFile("files", it.name, it.contentType, it.bytes)) }
        return mockMvc.perform(builder)
    }

    private fun openSession(): Long {
        val body = mapOf("durationMinutes" to 15, "lateAfterMinutes" to 10, "requireLocation" to false, "radiusMeters" to 100)
        return json<Int>(post("/api/classes/$classId/sessions", body, teacher).andExpect(status().isCreated), "$.id").toLong()
    }

    private fun attendanceStatus(sessionId: Long, studentId: Long): String? =
        jdbc.queryForList("SELECT status FROM attendance_records WHERE session_id = ? AND student_id = ?", String::class.java, sessionId, studentId).firstOrNull()
}
