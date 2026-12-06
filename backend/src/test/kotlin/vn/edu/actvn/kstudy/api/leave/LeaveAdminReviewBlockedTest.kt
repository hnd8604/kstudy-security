package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

// Quyết định của người dùng: ADMIN chỉ xem, KHÔNG duyệt/từ chối đơn nghỉ. Test đi qua HTTP thật (MockMvc + Spring Security),
// không gọi thẳng service (LeaveReviewConsistencyTest đã kiểm lớp phòng thủ thứ hai trong service).
class LeaveAdminReviewBlockedTest : LeaveAttackTestBase() {

    private data class Snapshot(val request: Map<String, Any?>, val attendance: String?, val audit: List<String?>, val records: Long)

    private fun snapshot(id: Long, sessionId: Long) = Snapshot(
        jdbc.queryForMap("SELECT status, review_note_enc, reviewed_by, reviewed_at FROM leave_requests WHERE id = ?", id),
        attendanceStatus(sessionId, studentId),
        auditActions(),
        count("SELECT count(*) FROM attendance_records WHERE session_id = ?", sessionId),
    )

    @Test
    fun `admin duyet hoac tu choi qua HTTP deu bi 403, khong doi DB, khong doi diem danh, khong ghi audit duyet`() {
        val sessionId = openSession()
        post("/api/sessions/$sessionId/close", token = teacher).andExpect(status().isOk) // sv01 thành ABSENT
        val id = createRequest(student, session(sessionId))
        val before = snapshot(id, sessionId)
        assertThat(before.attendance).isEqualTo("ABSENT")

        val attempts = listOf(
            "approve không body" to post("/api/leave-requests/$id/approve", token = admin).reply(),
            "approve kèm ghi chú" to post("/api/leave-requests/$id/approve", mapOf("note" to "Admin duyệt hộ"), admin).reply(),
            "reject kèm ghi chú" to post("/api/leave-requests/$id/reject", mapOf("note" to "Admin từ chối hộ"), admin).reply(),
            "approve kèm trường giả" to post("/api/leave-requests/$id/approve", mapOf("note" to "x", "status" to "APPROVED", "reviewedBy" to teacherId), admin).reply(),
        )
        for ((label, reply) in attempts) {
            assertThat(reply.status).describedAs("$label -> $reply").isEqualTo(403)
            assertThat(reply.code).describedAs(label).isEqualTo("FORBIDDEN")
        }
        // Reject không body: thân request lỗi bị từ chối từ trước, miễn là KHÔNG phải 2xx và không đổi gì
        assertThat(post("/api/leave-requests/$id/reject", token = admin).reply().status).isBetween(400, 403)

        assertThat(snapshot(id, sessionId)).describedAs("DB, điểm danh và audit phải y nguyên").isEqualTo(before)
        assertThat(requestStatus(id)).isEqualTo("PENDING")
        assertThat(auditActions().filter { it in setOf("LEAVE_APPROVED", "LEAVE_REJECTED", "ATTENDANCE_EDITED") }).isEmpty()

        // Giảng viên đúng lớp vẫn duyệt được sau đó (chặn admin không làm hỏng luồng thật)
        post("/api/leave-requests/$id/approve", token = teacher).andExpect(status().isOk)
        assertThat(requestStatus(id)).isEqualTo("APPROVED")
        assertThat(attendanceStatus(sessionId, studentId)).isEqualTo("EXCUSED")
    }

    @Test
    fun `admin bi chan truoc khi kiem tra don, nen khong lo don da xu ly hay khong ton tai (403 giong nhau)`() {
        val id = createRequest(student, session(openSession()))
        post("/api/leave-requests/$id/reject", mapOf("note" to "Thiếu minh chứng"), teacher).andExpect(status().isOk) // đã xử lý
        val processed = post("/api/leave-requests/$id/approve", token = admin).reply()
        val missing = post("/api/leave-requests/${id + 999}/approve", token = admin).reply()
        val garbage = post("/api/leave-requests/abc/approve", token = admin).reply()

        assertThat(processed.status).isEqualTo(403)
        assertThat(missing.status).describedAs("id không tồn tại cũng 403, không phải 404 (không là cách dò id)").isEqualTo(403)
        assertThat(missing.body).isEqualTo(processed.body)
        assertThat(garbage.status).isBetween(400, 403)
        assertThat(requestStatus(id)).isEqualTo("REJECTED")
    }

    @Test
    fun `khong dang nhap thi 401, sinh vien va giang vien lop khac khong duyet duoc, DB khong doi`() {
        val sessionId = openSession()
        val id = createRequest(student, session(sessionId))
        val before = snapshot(id, sessionId)

        assertThat(post("/api/leave-requests/$id/approve").reply().status).isEqualTo(401)
        assertThat(post("/api/leave-requests/$id/approve", token = student).reply().status).isEqualTo(403)
        assertThat(post("/api/leave-requests/$id/approve", token = classmate).reply().status).isEqualTo(403)
        assertThat(post("/api/leave-requests/$id/approve", token = otherTeacher).reply().status).describedAs("giảng viên lớp khác: 404").isEqualTo(404)
        assertThat(snapshot(id, sessionId)).isEqualTo(before)
    }
}
