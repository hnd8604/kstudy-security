package vn.edu.actvn.kstudy.api.leave

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.nio.file.Files
import java.nio.file.Path

// Rò rỉ dữ liệu: giữa các lớp, trong phản hồi (trường nội bộ), trong DB (lý do dạng rõ), trong audit và trong log.
@ExtendWith(OutputCaptureExtension::class)
class LeaveDataExposureTest : LeaveAttackTestBase() {

    private val reasonA = "LYDO-BIMAT-A-7f3a91"
    private val reasonB = "LYDO-BIMAT-LOPB-c20e55"
    private val noteB = "GHICHU-BIMAT-LOPB-91ab34"
    private val noteA = "GHICHU-BIMAT-A-5d7e12"
    private val secretFileName = "TENFILE-BIMAT-ung-thu-9b1"

    // ---- giữa các lớp ----

    @Test
    fun `danh sach cua giang vien lop A khong chua bat ky du lieu nao cua lop B, du loc hay phan trang the nao`() {
        val sA = openSession()
        val sB = openSession(otherClassId, otherTeacher)
        createRequest(student, mapOf("reason" to reasonA, "sessionId" to sA))
        createRequest(classmate, mapOf("reason" to reasonA, "leaveDate" to java.time.LocalDate.now(clock).plusDays(1).toString()))
        val b = createRequest(otherStudent, mapOf("reason" to reasonB, "sessionId" to sB), file("$secretFileName.png", png), forClass = otherClassId)
        post("/api/leave-requests/$b/approve", mapOf("note" to noteB), otherTeacher).andExpect(status().isOk)

        val urls = listOf(
            "/api/classes/$classId/leave-requests",
            "/api/classes/$classId/leave-requests?status=PENDING",
            "/api/classes/$classId/leave-requests?status=APPROVED",
            "/api/classes/$classId/leave-requests?status=REJECTED",
            "/api/classes/$classId/leave-requests?size=100",
            "/api/classes/$classId/leave-requests?size=1000000&page=0",
            "/api/classes/$classId/leave-requests?size=1&page=1",
            "/api/classes/$classId/leave-requests?size=1&page=5",
        )
        for (url in urls) {
            val body = get(url, teacher).andExpect(status().isOk).bodyText()
            assertThat(body).describedAs(url).doesNotContain(
                reasonB, noteB, secretFileName.take(12), "sv04", "BT4", "AT18B", "Người dùng sv04",
            )
            val classIds = JsonPath.read<List<Int>>(body, "$.items[*].classId")
            assertThat(classIds).describedAs(url).isSubsetOf(classId.toInt())
            assertThat(JsonPath.read<List<String>>(body, "$.items[*].studentCode")).describedAs(url).isSubsetOf("AT1", "AT2")
        }
        assertThat(JsonPath.read<Int>(get(urls[0], teacher).bodyText(), "$.totalItems")).isEqualTo(2)

        // Ngược lại: giảng viên lớp B không thấy gì của lớp A; sinh viên chỉ thấy đơn của mình
        val bodyB = get("/api/classes/$otherClassId/leave-requests?size=100", otherTeacher).andExpect(status().isOk).bodyText()
        assertThat(bodyB).doesNotContain(reasonA, "sv01", "sv02", "\"AT1\"", "\"AT2\"", "AT18A")
        assertThat(JsonPath.read<Int>(bodyB, "$.totalItems")).isEqualTo(1)
        val mineB = get("/api/leave-requests/me?size=100", otherStudent).bodyText()
        assertThat(mineB).doesNotContain(reasonA)
        assertThat(JsonPath.read<List<Int>>(mineB, "$.items[*].studentId")).containsOnly(otherStudentId.toInt())
        // Admin xem được từng lớp riêng rẽ; mỗi danh sách chỉ chứa lớp được hỏi
        val adminA = get("/api/classes/$classId/leave-requests", admin).bodyText()
        assertThat(JsonPath.read<List<Int>>(adminA, "$.items[*].classId")).containsOnly(classId.toInt())
        assertThat(adminA).doesNotContain(reasonB)
    }

    // ---- trường nội bộ trong phản hồi ----

    @Test
    fun `phan hoi chi co dung cac truong da cong bo, khong lo ten tep luu tru, duong dan hay ciphertext`() {
        val sessionId = openSession()
        val created = submit(classId, session(sessionId), student, file("a.png", png), file("b.pdf", pdf)).andExpect(status().isCreated)
        val id = json<Int>(created, "$.id")
        val storedNames = jdbc.queryForList("SELECT stored_name FROM leave_request_attachments", String::class.java)
        val encrypted = jdbc.queryForList("SELECT reason_enc FROM leave_requests", String::class.java)
        assertThat(storedNames).hasSize(2)

        val expectedKeys = setOf(
            "id", "classId", "className", "studentId", "studentName", "studentCode", "sessionId", "leaveDate", "reason", "status",
            "reviewNote", "reviewedBy", "reviewedAt", "createdAt", "attachments",
        )
        val responses = listOf(
            created.bodyText(),
            post("/api/leave-requests/$id/approve", mapOf("note" to "ok"), teacher).bodyText(),
            get("/api/leave-requests/$id", student).bodyText(),
            get("/api/leave-requests/$id", teacher).bodyText(),
            get("/api/leave-requests/$id", admin).bodyText(),
        )
        for (body in responses) {
            assertThat(JsonPath.read<Map<String, Any?>>(body, "$").keys).isEqualTo(expectedKeys)
            for (att in JsonPath.read<List<Map<String, Any?>>>(body, "$.attachments")) {
                assertThat(att.keys).isEqualTo(setOf("id", "fileName", "contentType", "sizeBytes"))
            }
            assertThat(body).doesNotContain(storageDir, "stored_name", "storedName", "sha256", "_enc", "v1:", "password", "hash")
            storedNames.forEach { assertThat(body).doesNotContain(it) }
            encrypted.forEach { assertThat(body).doesNotContain(it) }
        }
        // Danh sách (sinh viên, giảng viên) cũng cùng cấu trúc
        for (body in listOf(get("/api/leave-requests/me", student).bodyText(), get("/api/classes/$classId/leave-requests", teacher).bodyText())) {
            for (item in JsonPath.read<List<Map<String, Any?>>>(body, "$.items")) assertThat(item.keys).isEqualTo(expectedKeys)
            assertThat(JsonPath.read<Map<String, Any?>>(body, "$").keys).isEqualTo(setOf("items", "page", "size", "totalItems"))
        }
    }

    // ---- DB và audit ----

    @Test
    fun `ly do, ghi chu va ten tep khong bao gio o dang ro trong DB hay audit_logs, cung noi dung nhung ciphertext khac nhau`() {
        val s1 = openSession()
        val s2 = openSession()
        val a = createRequest(student, mapOf("reason" to reasonA, "sessionId" to s1), file("$secretFileName.png", png))
        val b = createRequest(classmate, mapOf("reason" to reasonA, "sessionId" to s1), file("$secretFileName.pdf", pdf)) // cùng lý do
        val c = createRequest(student, mapOf("reason" to reasonB, "sessionId" to s2))
        post("/api/leave-requests/$a/approve", mapOf("note" to noteA), teacher).andExpect(status().isOk)
        post("/api/leave-requests/$c/reject", mapOf("note" to noteB), teacher).andExpect(status().isOk)

        val markers = listOf(reasonA, reasonB, noteA, noteB, secretFileName, "TENFILE", "BIMAT")
        for (table in listOf("leave_requests", "leave_request_attachments", "audit_logs", "attendance_records", "attendance_sessions", "class_members")) {
            val dump = jdbc.queryForList("SELECT row_to_json(t)::text FROM $table t", String::class.java).joinToString("\n")
            markers.forEach { assertThat(dump).describedAs("bảng $table chứa '$it' dạng rõ").doesNotContain(it) }
        }
        // Cột nhạy cảm đều ở dạng ciphertext phiên bản v1
        assertThat(jdbc.queryForList("SELECT reason_enc FROM leave_requests", String::class.java)).allSatisfy { assertThat(it).startsWith("v1:") }
        assertThat(jdbc.queryForList("SELECT review_note_enc FROM leave_requests WHERE review_note_enc IS NOT NULL", String::class.java))
            .hasSize(2).allSatisfy { assertThat(it).startsWith("v1:") }
        assertThat(jdbc.queryForList("SELECT original_name_enc FROM leave_request_attachments", String::class.java))
            .hasSize(2).allSatisfy { assertThat(it).startsWith("v1:") }
        // IV ngẫu nhiên: hai đơn cùng lý do không cho cùng ciphertext (không thể đối chiếu/đếm lý do trùng nhau qua DB)
        val encA = jdbc.queryForObject("SELECT reason_enc FROM leave_requests WHERE id = ?", String::class.java, a)
        val encB = jdbc.queryForObject("SELECT reason_enc FROM leave_requests WHERE id = ?", String::class.java, b)
        assertThat(encA).isNotEqualTo(encB)
        // Audit không có khóa nào mang lý do/ghi chú/tên tệp
        val details = jdbc.queryForList("SELECT details FROM audit_logs WHERE action LIKE 'LEAVE_%' OR action = 'ATTENDANCE_EDITED'", String::class.java)
        assertThat(details).isNotEmpty().allSatisfy { assertThat(it).doesNotContain("\"reason\":\"$reasonA", "\"note\"", "fileName", "originalName") }
        // Chính API vẫn đọc ra được đúng (mã hóa không làm hỏng dữ liệu)
        assertThat(get("/api/leave-requests/$a", student).bodyMap()["reason"]).isEqualTo(reasonA)
        assertThat(get("/api/leave-requests/$a", teacher).bodyMap()["reviewNote"]).isEqualTo(noteA)
        assertThat(get("/api/leave-requests/$c", student).bodyMap()["reviewNote"]).isEqualTo(noteB)
    }

    @Test
    fun `tep tren dia khong chua noi dung hay ten tep dang ro`() {
        val sessionId = openSession()
        createRequest(student, session(sessionId), file("$secretFileName.png", png), file("b.pdf", pdf), file("c.jpg", jpeg))
        val files = filesOnDisk()
        assertThat(files).hasSize(3)
        files.forEach { p ->
            val raw = String(Files.readAllBytes(p), Charsets.ISO_8859_1)
            assertThat(raw).doesNotContain("SECRET-MARKER", "JFIF", "%PDF", "PNG", secretFileName)
            assertThat(p.fileName.toString()).doesNotContain(secretFileName, ".png", ".pdf", ".jpg")
        }
        assertThat(Files.isDirectory(Path.of(storageDir))).isTrue()
    }

    // ---- log ứng dụng ----

    @Test
    fun `log ung dung khong chua ly do, ghi chu, ten tep hay noi dung tep, ke ca khi co loi`(output: CapturedOutput) {
        val sessionId = openSession()
        val a = createRequest(student, mapOf("reason" to reasonA, "sessionId" to sessionId), file("$secretFileName.png", png))
        val att = jdbc.queryForObject("SELECT id FROM leave_request_attachments", Long::class.java)!!
        val stored = jdbc.queryForObject("SELECT stored_name FROM leave_request_attachments", String::class.java)!!
        get("/api/leave-requests/$a", student).andExpect(status().isOk)
        get("/api/classes/$classId/leave-requests", teacher).andExpect(status().isOk)
        get("/api/leave-requests/$a/attachments/$att", teacher).andExpect(status().isOk)
        // Đường lỗi: tệp mất khỏi đĩa -> code có log.error; kiểm tra log lỗi cũng sạch
        Files.delete(Path.of(storageDir).resolve(stored))
        get("/api/leave-requests/$a/attachments/$att", student).andExpect(status().isNotFound)
        // Từ chối sai: log lỗi nghiệp vụ không kèm dữ liệu
        post("/api/leave-requests/$a/reject", mapOf("note" to noteB), otherTeacher).andExpect(status().isNotFound)
        post("/api/leave-requests/$a/reject", mapOf("note" to noteB), teacher).andExpect(status().isOk)
        post("/api/leave-requests/$a/approve", mapOf("note" to noteA), teacher).andExpect(status().isConflict)

        val log = output.all
        // Đối chứng: log được bắt thật (dòng log.error của AttachmentStorage khi mất tệp) và chỉ ghi tên UUID
        assertThat(log).describedAs("OutputCapture không bắt được log, test vô nghĩa").contains(stored)
        listOf(reasonA, noteA, noteB, secretFileName, "SECRET-MARKER", "sốt xuất huyết").forEach {
            assertThat(log).describedAs("log chứa '$it'").doesNotContain(it)
        }
        // Token và mật khẩu cũng không lọt vào log
        assertThat(log).doesNotContain(student, teacher, PASSWORD)
    }
}
