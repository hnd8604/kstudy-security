package vn.edu.actvn.kstudy.api.classroom

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.leave.LeaveAttackTestBase
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

// Bước 15: lớp học (PUT/DELETE admin, hệ số vắng, dữ liệu điểm danh cả lớp, xóa mềm). Dùng khung dữ liệu của LeaveAttackTestBase:
//   Lớp A (gv01): sv01, sv02. Lớp B (gv02): sv04. sv03 không học lớp nào. admin.
class ClassManagementTest : LeaveAttackTestBase() {

    private fun classBody(name: String = "AT18A-moi", teacherId: Long = this.teacherId, extra: Map<String, Any?> = emptyMap()) = mapOf(
        "name" to name, "academicYear" to "2026-2027", "room" to "TA1-305", "teacherId" to teacherId,
        "schedule" to "Thứ 2, Thứ 5 (07:30-09:00)", "startDate" to "2026-09-07", "endDate" to "2027-01-15",
    ) + extra

    private fun archive(id: Long = classId) = call(HttpMethod.DELETE, "/api/admin/classes/$id", admin)

    // ---------------- tạo / sửa ----------------

    @Test
    fun `tao lop co lich hoc va ngay, schedule bat buoc, sai thu tu ngay la 400 VALIDATION_FAILED`() {
        val created = post("/api/admin/classes", classBody(), admin).andExpect(status().isCreated)
            .andExpect(jsonPath("$.schedule").value("Thứ 2, Thứ 5 (07:30-09:00)"))
            .andExpect(jsonPath("$.startDate").value("2026-09-07"))
            .andExpect(jsonPath("$.endDate").value("2027-01-15"))
            .andExpect(jsonPath("$.absencePenalty").value(1.0))
        assertThat(json<Int>(created, "$.id")).isPositive()

        // Thiếu hẳn schedule (tham số Kotlin không null): 400 như mọi trường bắt buộc khác (name...); rỗng/toàn khoảng trắng thì VALIDATION_FAILED
        post("/api/admin/classes", classBody(extra = mapOf("schedule" to null)), admin).andExpect(status().isBadRequest)
        post("/api/admin/classes", classBody(extra = mapOf("schedule" to "   ")), admin).andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED")).andExpect(jsonPath("$.fields.schedule").exists())
        post("/api/admin/classes", classBody(extra = mapOf("schedule" to "x".repeat(101))), admin).andExpect(status().isBadRequest)
        post("/api/admin/classes", classBody(extra = mapOf("schedule" to "Thứ 2\nThứ 3")), admin).andExpect(status().isBadRequest)
        post("/api/admin/classes", classBody(extra = mapOf("startDate" to "2027-02-01")), admin).andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED")).andExpect(jsonPath("$.fields.endDate").exists())
        post("/api/admin/classes", classBody(extra = mapOf("endDate" to null)), admin).andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        // Không có ngày nào: hợp lệ
        post("/api/admin/classes", classBody(extra = mapOf("startDate" to null, "endDate" to null)), admin).andExpect(status().isCreated)
    }

    @Test
    fun `admin sua lop, doi giang vien, audit CLASS_UPDATED ghi ten truong va id giang vien cu moi`() {
        put("/api/admin/classes/$classId", classBody(name = "Ten moi", teacherId = otherTeacherId), admin)
            .andExpect(status().isOk).andExpect(jsonPath("$.name").value("Ten moi")).andExpect(jsonPath("$.teacherId").value(otherTeacherId))
        assertThat(count("SELECT count(*) FROM classes WHERE id = ? AND name = 'Ten moi' AND teacher_id = ?", classId, otherTeacherId)).isEqualTo(1)
        val details = jdbc.queryForObject("SELECT details FROM audit_logs WHERE action = 'CLASS_UPDATED'", String::class.java)!!
        assertThat(details).contains("name", "teacherId", "schedule").contains("\"oldTeacherId\":$teacherId").contains("\"newTeacherId\":$otherTeacherId")
        // Hệ số vắng không đổi qua PUT lớp
        assertThat(jdbc.queryForObject("SELECT absence_penalty::text FROM classes WHERE id = ?", String::class.java, classId)).isEqualTo("1.00")
    }

    @Test
    fun `sua lop khong doi gi thi khong ghi audit CLASS_UPDATED, doi mot truong thi chi ghi truong do`() {
        val body = classBody(name = "AT18A", extra = mapOf("room" to "301"))
        // Dữ liệu khớp đúng lớp hiện có (xem LeaveAttackTestBase) ngoại trừ schedule/ngày: lượt đầu đặt về trạng thái chuẩn
        put("/api/admin/classes/$classId", body, admin).andExpect(status().isOk)
        val before = count("SELECT count(*) FROM audit_logs WHERE action = 'CLASS_UPDATED'")
        put("/api/admin/classes/$classId", body, admin).andExpect(status().isOk)
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'CLASS_UPDATED'")).describedAs("PUT y hệt không ghi audit").isEqualTo(before)
        put("/api/admin/classes/$classId", classBody(name = "AT18A", extra = mapOf("room" to "302")), admin).andExpect(status().isOk)
        val last = jdbc.queryForList("SELECT details FROM audit_logs WHERE action = 'CLASS_UPDATED' ORDER BY id DESC", String::class.java).first()
        assertThat(last).contains("room").doesNotContain("name", "schedule", "teacherId")
    }

    @Test
    fun `sua lop voi teacherId khong phai giang vien dang bat la 400 INVALID_TEACHER`() {
        put("/api/admin/classes/$classId", classBody(teacherId = studentId), admin).andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_TEACHER"))
        put("/api/admin/classes/$classId", classBody(teacherId = 99999), admin).andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_TEACHER"))
        jdbc.update("UPDATE users SET enabled = FALSE WHERE id = ?", otherTeacherId)
        put("/api/admin/classes/$classId", classBody(teacherId = otherTeacherId), admin).andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_TEACHER"))
        post("/api/admin/classes", classBody(teacherId = otherTeacherId), admin).andExpect(status().isBadRequest)
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'CLASS_UPDATED'")).isZero()
    }

    @Test
    fun `sinh vien va giang vien khong goi duoc endpoint admin cua lop, 403`() {
        for (token in listOf(student, teacher, otherTeacher)) {
            put("/api/admin/classes/$classId", classBody(), token).andExpect(status().isForbidden)
            call(HttpMethod.DELETE, "/api/admin/classes/$classId", token).andExpect(status().isForbidden)
        }
        assertThat(count("SELECT count(*) FROM classes WHERE archived_at IS NOT NULL")).isZero()
        assertThat(count("SELECT count(*) FROM classes WHERE name = 'AT18A'")).isEqualTo(1)
    }

    // ---------------- hệ số vắng ----------------

    @Test
    fun `giang vien cua lop doi he so vang, audit ghi cu va moi`() {
        put("/api/classes/$classId/absence-penalty", mapOf("absencePenalty" to 1.5), teacher)
            .andExpect(status().isOk).andExpect(jsonPath("$.absencePenalty").value(1.5)).andExpect(jsonPath("$.id").value(classId))
        assertThat(jdbc.queryForObject("SELECT absence_penalty::text FROM classes WHERE id = ?", String::class.java, classId)).isEqualTo("1.50")
        val details = jdbc.queryForObject("SELECT details FROM audit_logs WHERE action = 'CLASS_PENALTY_CHANGED'", String::class.java)!!
        assertThat(details).contains("\"from\":\"1.00\"").contains("\"to\":\"1.50\"")
        put("/api/classes/$classId/absence-penalty", mapOf("absencePenalty" to 0), admin).andExpect(status().isOk)
        put("/api/classes/$classId/absence-penalty", mapOf("absencePenalty" to 10), admin).andExpect(status().isOk)
        get("/api/classes/$classId", student).andExpect(jsonPath("$.absencePenalty").value(10.0))
    }

    @Test
    fun `he so vang ngoai 0-10 hoac qua 2 chu so thap phan hoac thieu la 400`() {
        for (bad in listOf<Any?>(-0.5, 10.01, 11, 1.234, null)) {
            put("/api/classes/$classId/absence-penalty", mapOf("absencePenalty" to bad), teacher).andExpect(status().isBadRequest)
        }
        put("/api/classes/$classId/absence-penalty", emptyMap<String, Any>(), teacher).andExpect(status().isBadRequest)
        assertThat(jdbc.queryForObject("SELECT absence_penalty::text FROM classes WHERE id = ?", String::class.java, classId)).isEqualTo("1.00")
    }

    @Test
    fun `giang vien lop khac hoac sinh vien khong doi duoc he so vang, 404 va 403`() {
        put("/api/classes/$classId/absence-penalty", mapOf("absencePenalty" to 5), otherTeacher).andExpect(status().isNotFound)
        put("/api/classes/$classId/absence-penalty", mapOf("absencePenalty" to 5), student).andExpect(status().isForbidden)
        put("/api/classes/99999/absence-penalty", mapOf("absencePenalty" to 5), teacher).andExpect(status().isNotFound)
        assertThat(jdbc.queryForObject("SELECT absence_penalty::text FROM classes WHERE id = ?", String::class.java, classId)).isEqualTo("1.00")
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'CLASS_PENALTY_CHANGED'")).isZero()
    }

    // ---------------- GET /api/classes/{id}/attendance ----------------

    private fun seedAttendance(): Long {
        val sessionId = openSession()
        // sv01 có mặt (ghi trực tiếp bản ghi kèm khoảng cách để kiểm tra DTO không lộ), sv02 vắng sau khi đóng phiên
        jdbc.update(
            "INSERT INTO attendance_records (session_id, student_id, status, method, checked_in_at, location_enc, distance_meters, device_id, updated_at) " +
                "VALUES (?, ?, 'PRESENT', 'QR', now(), NULL, 22, NULL, now())",
            sessionId, studentId,
        )
        post("/api/sessions/$sessionId/close", token = teacher).andExpect(status().isOk)
        return sessionId
    }

    @Test
    fun `giang vien va admin thay ca lop, khong co toa do khoang cach thiet bi`() {
        val sessionId = seedAttendance()
        for (token in listOf(teacher, admin)) {
            val r = get("/api/classes/$classId/attendance", token).andExpect(status().isOk)
                .andExpect(jsonPath("$.class.id").value(classId))
                .andExpect(jsonPath("$.class.absencePenalty").value(1.0))
                .andExpect(jsonPath("$.students.length()").value(2))
                .andExpect(jsonPath("$.sessions.length()").value(1))
                .andExpect(jsonPath("$.sessions[0].id").value(sessionId))
                .andExpect(jsonPath("$.records.length()").value(2))
            val body = r.andReturn().response.contentAsString
            assertThat(body).doesNotContain("distance", "location", "latitude", "longitude", "deviceId")
            val statuses = com.jayway.jsonpath.JsonPath.read<List<String>>(body, "$.records[*].status")
            assertThat(statuses).containsExactlyInAnyOrder("PRESENT", "ABSENT")
        }
    }

    @Test
    fun `sinh vien chi thay chinh minh, khong thay ban cung lop`() {
        seedAttendance()
        val r = get("/api/classes/$classId/attendance", student).andExpect(status().isOk)
            .andExpect(jsonPath("$.students.length()").value(1))
            .andExpect(jsonPath("$.students[0].id").value(studentId))
            .andExpect(jsonPath("$.records.length()").value(1))
            .andExpect(jsonPath("$.records[0].studentId").value(studentId))
            .andExpect(jsonPath("$.records[0].status").value("PRESENT"))
        // Bản ghi ABSENT của bạn cùng lớp và tên/mã của bạn không xuất hiện ở bất kỳ đâu trong phản hồi
        val body = r.andReturn().response.contentAsString
        assertThat(body).doesNotContain("\"ABSENT\"", "sv02", "AT2", "\"studentId\":$classmateId")
        // Bạn cùng lớp cũng chỉ thấy mình
        get("/api/classes/$classId/attendance", classmate).andExpect(status().isOk)
            .andExpect(jsonPath("$.records.length()").value(1)).andExpect(jsonPath("$.records[0].status").value("ABSENT"))
    }

    @Test
    fun `lop khac, sinh vien ngoai lop, lop khong ton tai deu 404`() {
        seedAttendance()
        get("/api/classes/$classId/attendance", otherTeacher).andExpect(status().isNotFound)
        get("/api/classes/$classId/attendance", otherStudent).andExpect(status().isNotFound) // sinh viên lớp B xem lớp A
        get("/api/classes/$classId/attendance", outsider).andExpect(status().isNotFound)
        get("/api/classes/$otherClassId/attendance", student).andExpect(status().isNotFound) // sinh viên lớp A xem lớp B
        get("/api/classes/$otherClassId/attendance", teacher).andExpect(status().isNotFound)
        get("/api/classes/99999/attendance", admin).andExpect(status().isNotFound)
        get("/api/classes/$classId/attendance").andExpect(status().isUnauthorized)
    }

    // ---------------- xóa mềm ----------------

    @Test
    fun `xoa mem lop tra 204, audit, bien mat khoi moi danh sach, du lieu cu con trong DB`() {
        val sessionId = seedAttendance()
        archive().andExpect(status().isNoContent)
        assertThat(count("SELECT count(*) FROM classes WHERE id = ? AND archived_at IS NOT NULL", classId)).isEqualTo(1)
        assertThat(auditActions()).contains("CLASS_ARCHIVED")
        assertThat(count("SELECT count(*) FROM attendance_records WHERE session_id = ?", sessionId)).isEqualTo(2)

        for (token in listOf(admin, teacher, student)) {
            val ids = com.jayway.jsonpath.JsonPath.read<List<Int>>(get("/api/classes", token).andExpect(status().isOk).andReturn().response.contentAsString, "$[*].id")
            assertThat(ids).doesNotContain(classId.toInt())
            get("/api/classes/$classId", token).andExpect(status().isNotFound)
        }
        // Lớp khác không bị ảnh hưởng
        get("/api/classes/$otherClassId", otherTeacher).andExpect(status().isOk)
        get("/api/classes", admin).andExpect(jsonPath("$.length()").value(1))
        // Xóa lần hai, sửa lớp đã xóa: 404
        archive().andExpect(status().isNotFound)
        put("/api/admin/classes/$classId", classBody(), admin).andExpect(status().isNotFound)
        archive(99999).andExpect(status().isNotFound)
    }

    @Test
    fun `lop dang co phien mo thi xoa mem bi 409 SESSION_OPEN, dong phien xong xoa duoc`() {
        val sessionId = openSession()
        archive().andExpect(status().isConflict).andExpect(jsonPath("$.code").value("SESSION_OPEN"))
        assertThat(count("SELECT count(*) FROM classes WHERE archived_at IS NOT NULL")).isZero()
        post("/api/sessions/$sessionId/close", token = teacher).andExpect(status().isOk)
        archive().andExpect(status().isNoContent)
    }

    @Test
    fun `lop da xoa mem tra 404 o mo phien, xem phien, thanh vien, thong ke, he so vang va diem danh cu`() {
        val oldSession = seedAttendance()
        archive().andExpect(status().isNoContent)

        // GET attendance, hệ số vắng
        for (token in listOf(admin, teacher, student)) get("/api/classes/$classId/attendance", token).andExpect(status().isNotFound)
        put("/api/classes/$classId/absence-penalty", mapOf("absencePenalty" to 2), teacher).andExpect(status().isNotFound)
        put("/api/classes/$classId/absence-penalty", mapOf("absencePenalty" to 2), admin).andExpect(status().isNotFound)
        // Mở phiên, danh sách phiên, mã, bản ghi, đóng, sửa tay của phiên cũ
        post("/api/classes/$classId/sessions", mapOf("durationMinutes" to 15, "requireLocation" to false), teacher).andExpect(status().isNotFound)
        post("/api/classes/$classId/sessions", mapOf("durationMinutes" to 15, "requireLocation" to false), admin).andExpect(status().isNotFound)
        get("/api/classes/$classId/sessions", teacher).andExpect(status().isNotFound)
        get("/api/sessions/$oldSession/records", teacher).andExpect(status().isNotFound)
        get("/api/sessions/$oldSession/code", teacher).andExpect(status().isNotFound)
        put("/api/sessions/$oldSession/records/$studentId", mapOf("status" to "EXCUSED", "reason" to "thử sửa"), teacher).andExpect(status().isNotFound)
        // Thành viên
        get("/api/classes/$classId/students", teacher).andExpect(status().isNotFound)
        post("/api/admin/classes/$classId/members", mapOf("studentIds" to listOf(classmateId)), admin).andExpect(status().isNotFound)
        call(HttpMethod.DELETE, "/api/admin/classes/$classId/members/$studentId", admin).andExpect(status().isNotFound)
        assertThat(count("SELECT count(*) FROM class_members WHERE class_id = ?", classId)).isEqualTo(2)
        // Đơn nghỉ: gửi mới, xem đơn cũ của chính mình, danh sách của lớp, danh sách "của tôi"
        submit(classId, mapOf("reason" to "ốm", "leaveDate" to "2026-12-05"), student).andExpect(status().isNotFound)
        assertThat(count("SELECT count(*) FROM leave_requests")).isZero()
        // Lịch sử điểm danh của sinh viên không còn thấy lớp đã xóa
        get("/api/attendance/me", student).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(0))
        // Thống kê admin không đếm lớp đã xóa
        get("/api/admin/stats", admin).andExpect(status().isOk).andExpect(jsonPath("$.classes").value(1))
    }

    @Test
    fun `don nghi cu cua lop da xoa mem bi an voi sinh vien, giang vien va admin`() {
        val leaveId = createRequest(student, mapOf("reason" to reason, "leaveDate" to "2026-12-05"))
        val other = createRequest(otherStudent, mapOf("reason" to reason, "leaveDate" to "2026-12-05"), forClass = otherClassId)
        get("/api/leave-requests/me", student).andExpect(jsonPath("$.totalItems").value(1))
        archive().andExpect(status().isNoContent)

        get("/api/leave-requests/$leaveId", student).andExpect(status().isNotFound)
        get("/api/leave-requests/$leaveId", teacher).andExpect(status().isNotFound)
        get("/api/leave-requests/$leaveId", admin).andExpect(status().isNotFound)
        get("/api/leave-requests/me", student).andExpect(status().isOk).andExpect(jsonPath("$.totalItems").value(0)).andExpect(jsonPath("$.items.length()").value(0))
        get("/api/leave-requests/me?status=PENDING", student).andExpect(jsonPath("$.totalItems").value(0))
        get("/api/classes/$classId/leave-requests", teacher).andExpect(status().isNotFound)
        post("/api/leave-requests/$leaveId/approve", token = teacher).andExpect(status().isNotFound)
        post("/api/leave-requests/$leaveId/reject", mapOf("note" to "không"), teacher).andExpect(status().isNotFound)
        assertThat(requestStatus(leaveId)).isEqualTo("PENDING")
        // Lớp khác không ảnh hưởng
        get("/api/leave-requests/$other", otherStudent).andExpect(status().isOk)
        get("/api/leave-requests/me", otherStudent).andExpect(jsonPath("$.totalItems").value(1))
    }

    @Test
    fun `diem danh vao phien cua lop da xoa mem bi tu choi 404 (QR)`() {
        val key = newKeyPair()
        post("/api/devices", mapOf("publicKey" to Base64.getEncoder().encodeToString(key.public.encoded), "name" to "Pixel"), student).andExpect(status().isOk)
        val sessionId = openSession()
        val qr: String = json(get("/api/sessions/$sessionId/code", teacher), "$.qrToken")
        // Ép trạng thái "lớp đã xóa mềm nhưng phiên còn mở" (đường xóa mềm thật chặn việc này bằng SESSION_OPEN): AccessGuard.requireMember vẫn phải chặn
        jdbc.update("UPDATE classes SET archived_at = now() WHERE id = ?", classId)

        val timestamp = clock.millis()
        val message = listOf("KSTUDY-CHECKIN-V1", qr, "", "", "", timestamp.toString()).joinToString("\n")
        val body = mapOf("qrToken" to qr, "timestamp" to timestamp, "signature" to sign(key, message), "accuracyMeters" to 10.0)
        post("/api/attendance/check-in", body, student).andExpect(status().isNotFound)
        assertThat(count("SELECT count(*) FROM attendance_records WHERE session_id = ?", sessionId)).isZero()
        assertThat(jdbc.queryForObject("SELECT details FROM audit_logs WHERE action = 'CHECKIN_REJECTED'", String::class.java)).contains("NOT_FOUND")
    }

    @Test
    fun `mo phien va xoa mem dong thoi khong de lai lop da xoa mem con phien mo`() {
        repeat(6) {
            jdbc.update("UPDATE classes SET archived_at = NULL WHERE id = ?", classId)
            jdbc.update("DELETE FROM attendance_sessions WHERE class_id = ?", classId)
            val results = runConcurrently(
                listOf(
                    { post("/api/classes/$classId/sessions", mapOf("durationMinutes" to 15, "requireLocation" to false), teacher).reply().status },
                    { archive().reply().status },
                )
            )
            val archived = count("SELECT count(*) FROM classes WHERE id = ? AND archived_at IS NOT NULL", classId) == 1L
            val openSessions = count("SELECT count(*) FROM attendance_sessions WHERE class_id = ? AND closed_at IS NULL", classId)
            assertThat(archived && openSessions > 0).describedAs("lớp đã xóa mềm mà còn phiên mở, kết quả $results").isFalse()
        }
    }

    private fun newKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    private fun sign(keyPair: KeyPair, message: String): String = Base64.getEncoder().encodeToString(
        Signature.getInstance("SHA256withECDSA").run {
            initSign(keyPair.private)
            update(message.toByteArray())
            sign()
        }
    )
}
