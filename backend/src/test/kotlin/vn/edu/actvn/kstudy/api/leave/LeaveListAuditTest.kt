package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

// R5: danh sách đơn của lớp trả lý do nghỉ (dữ liệu sức khỏe) của nhiều sinh viên một lần, nên mỗi lần giảng viên/admin gọi phải có
// dòng audit LEAVE_LISTED: ai, lớp nào, trang nào, những ID đơn nào. KHÔNG ghi lý do hay tên tệp. Gọi vào lớp không phải của mình (404)
// thì không ghi gì. Sinh viên xem danh sách đơn của chính mình (/leave-requests/me) không ghi audit.
class LeaveListAuditTest : LeaveAttackTestBase() {

    private val secretName = "giay-kham-ung-thu-benh-vien-k.png"

    private fun listed(): List<Map<String, Any?>> =
        jdbc.queryForList("SELECT actor_id, actor_username, target_type, target_id, details FROM audit_logs WHERE action = 'LEAVE_LISTED' ORDER BY id")

    private fun ids(node: tools.jackson.databind.JsonNode): List<Long> = (0 until node.size()).map { node[it].asLong() }

    @Test
    fun `giang vien va admin goi danh sach lop deu co LEAVE_LISTED dung metadata, khong co ly do hay ten tep`() {
        val sessionA = openSession()
        val id1 = createRequest(student, session(sessionA), file(secretName, png))
        val id2 = createRequest(classmate, session(sessionA), file("b.png", png))

        get("/api/classes/$classId/leave-requests?page=0&size=1", teacher).andExpect(status().isOk)
        get("/api/classes/$classId/leave-requests?status=PENDING", admin).andExpect(status().isOk)

        val rows = listed()
        assertThat(rows.map { it["actor_username"] }).containsExactly("gv01", "admin")
        assertThat(rows.map { it["actor_id"] }).containsExactly(teacherId, jdbc.queryForObject("SELECT id FROM users WHERE username='admin'", Long::class.java))
        rows.forEach {
            assertThat(it["target_type"]).isEqualTo("CLASS")
            assertThat(it["target_id"]).isEqualTo(classId)
        }
        // Đơn mới nhất xếp trước: trang 0 cỡ 1 chỉ có id2; lần sau lọc PENDING trả cả hai
        val first = mapper.readTree(rows[0]["details"] as String)
        assertThat(first["classId"].asLong()).isEqualTo(classId)
        assertThat(first["page"].asInt()).isZero()
        assertThat(first["size"].asInt()).isEqualTo(1)
        assertThat(ids(first["leaveRequestIds"])).containsExactly(id2)
        val second = mapper.readTree(rows[1]["details"] as String)
        assertThat(second["status"].asText()).isEqualTo("PENDING")
        assertThat(ids(second["leaveRequestIds"])).containsExactlyInAnyOrder(id1, id2)

        val everything = jdbc.queryForList("SELECT details FROM audit_logs", String::class.java).joinToString("\n")
        assertThat(everything).doesNotContain("giay-kham", "ung-thu", "benh-vien", ".png", reason, "sốt", "\"reason\"")
        assertThat(auditService.verifyChain().valid).isTrue()
    }

    @Test
    fun `lop rong van ghi mot dong voi danh sach id rong`() {
        get("/api/classes/$classId/leave-requests", teacher).andExpect(status().isOk)
        val details = mapper.readTree(listed().single()["details"] as String)
        assertThat(details["leaveRequestIds"].size()).isZero()
    }

    @Test
    fun `404 va 403 thi khong ghi LEAVE_LISTED`() {
        createRequest(student, session(openSession()), file("a.png", png))

        get("/api/classes/$classId/leave-requests", otherTeacher).andExpect(status().isNotFound) // giảng viên lớp khác
        get("/api/classes/${classId + 999}/leave-requests", teacher).andExpect(status().isNotFound) // lớp không tồn tại
        get("/api/classes/$classId/leave-requests", student).andExpect(status().isForbidden) // sinh viên không có quyền
        get("/api/classes/$classId/leave-requests?page=999999999999", teacher).andExpect(status().isBadRequest)
        assertThat(listed()).isEmpty()
    }

    @Test
    fun `sinh vien xem danh sach don cua chinh minh thi khong ghi LEAVE_LISTED`() {
        createRequest(student, session(openSession()), file("a.png", png))
        get("/api/leave-requests/me", student).andExpect(status().isOk)
        assertThat(listed()).isEmpty()
    }
}
