package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

// M3: truy cập dữ liệu sức khỏe phải để lại dấu vết.
//  - Mọi lần tải tệp minh chứng (kể cả chủ đơn) → LEAVE_ATTACHMENT_DOWNLOADED (ghi ID, KHÔNG ghi tên tệp).
//  - Người xem chi tiết đơn không phải chủ đơn → LEAVE_VIEWED. Không bao giờ ghi lý do nghỉ hay ghi chú.
class LeaveAccessAuditTest : LeaveAttackTestBase() {

    private val secretName = "giay-kham-ung-thu-benh-vien-k.png"

    private fun auditRows(action: String): List<Map<String, Any?>> =
        jdbc.queryForList("SELECT actor_id, actor_username, target_type, target_id, details FROM audit_logs WHERE action = ? ORDER BY id", action)

    @Test
    fun `moi lan tai tep deu co audit, voi moi vai tro duoc phep, ghi ID va khong ghi ten tep hay ly do`() {
        val created = submit(classId, session(openSession()), student, file(secretName, png)).andExpect(status().isCreated)
        val id = json<Int>(created, "$.id")
        val att = json<Int>(created, "$.attachments[0].id")

        listOf(student to "sv01", teacher to "gv01", admin to "admin", student to "sv01").forEach { (token, _) ->
            assertThat(get("/api/leave-requests/$id/attachments/$att", token).reply().status).isEqualTo(200)
        }

        val rows = auditRows("LEAVE_ATTACHMENT_DOWNLOADED")
        assertThat(rows).describedAs("4 lần tải = 4 dòng audit").hasSize(4)
        assertThat(rows.map { it["actor_username"] }).containsExactly("sv01", "gv01", "admin", "sv01")
        assertThat(rows.map { it["actor_id"] }).containsExactly(studentId, teacherId, jdbc.queryForObject("SELECT id FROM users WHERE username='admin'", Long::class.java), studentId)
        rows.forEach { row ->
            assertThat(row["target_type"]).isEqualTo("LEAVE_ATTACHMENT")
            assertThat(row["target_id"]).isEqualTo(att.toLong())
            val details = row["details"] as String
            assertThat(details).contains("\"attachmentId\":$att", "\"leaveRequestId\":$id", "\"classId\":$classId")
            assertThat(details).doesNotContain("giay-kham", "ung-thu", "benh-vien", ".png", reason, "sốt")
        }
        // Tên tệp (đã làm sạch) và lý do không xuất hiện ở BẤT KỲ dòng audit nào
        val everything = jdbc.queryForList("SELECT details || coalesce(actor_username, '') FROM audit_logs", String::class.java).joinToString("\n")
        assertThat(everything).doesNotContain("giay-kham", "ung-thu", reason)
        assertThat(auditService.verifyChain().valid).isTrue()
    }

    @Test
    fun `tai that bai (khong co quyen, khong ton tai) khong sinh dong tai tep`() {
        val id = createRequest(student, session(openSession()), file("a.png", png))
        val att = jdbc.queryForObject("SELECT id FROM leave_request_attachments", Long::class.java)!!

        get("/api/leave-requests/$id/attachments/$att", classmate).andExpect(status().isNotFound)
        get("/api/leave-requests/$id/attachments/$att", otherTeacher).andExpect(status().isNotFound)
        get("/api/leave-requests/$id/attachments/$att", outsider).andExpect(status().isNotFound)
        get("/api/leave-requests/$id/attachments/${att + 99}", student).andExpect(status().isNotFound)
        get("/api/leave-requests/${id + 99}/attachments/$att", student).andExpect(status().isNotFound)
        assertThat(auditRows("LEAVE_ATTACHMENT_DOWNLOADED")).isEmpty()
    }

    @Test
    fun `xem chi tiet don cua nguoi khac thi co LEAVE_VIEWED, chu don tu xem thi khong, khong ghi ly do`() {
        val id = createRequest(student, session(openSession()), file("a.png", png))

        get("/api/leave-requests/$id", student).andExpect(status().isOk)
        assertThat(auditRows("LEAVE_VIEWED")).describedAs("chủ đơn tự xem: không ghi").isEmpty()

        get("/api/leave-requests/$id", teacher).andExpect(status().isOk)
        get("/api/leave-requests/$id", admin).andExpect(status().isOk)
        // Không có quyền: 404 và không có audit xem
        get("/api/leave-requests/$id", otherTeacher).andExpect(status().isNotFound)
        get("/api/leave-requests/$id", classmate).andExpect(status().isNotFound)

        val rows = auditRows("LEAVE_VIEWED")
        assertThat(rows.map { it["actor_username"] }).containsExactly("gv01", "admin")
        rows.forEach { row ->
            assertThat(row["target_type"]).isEqualTo("LEAVE_REQUEST")
            assertThat(row["target_id"]).isEqualTo(id)
            val details = row["details"] as String
            assertThat(details).contains("\"classId\":$classId", "\"studentId\":$studentId")
            assertThat(details).doesNotContain(reason, "sốt", "reason")
        }

        // Danh sách không sinh LEAVE_VIEWED (chỉ xem chi tiết một đơn)
        get("/api/classes/$classId/leave-requests", teacher).andExpect(status().isOk)
        assertThat(auditRows("LEAVE_VIEWED")).hasSize(2)
        assertThat(auditService.verifyChain().valid).isTrue()
    }
}
