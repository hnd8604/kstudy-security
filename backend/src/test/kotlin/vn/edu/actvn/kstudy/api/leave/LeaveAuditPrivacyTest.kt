package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

// M3 (bổ sung cho LeaveAccessAuditTest): LEAVE_VIEWED / LEAVE_ATTACHMENT_DOWNLOADED không rò dữ liệu sức khỏe,
// và dòng audit không bị "giả" bởi người không có quyền.
class LeaveAuditPrivacyTest : LeaveAttackTestBase() {

    private val secretNote = "Ghi chu-rieng-ve-benh-HIV-duong-tinh"
    private val secretFile = "ket-qua-xet-nghiem-HIV.png"

    private fun rows(action: String): List<Map<String, Any?>> =
        jdbc.queryForList("SELECT action, actor_username, target_type, target_id, details FROM audit_logs WHERE action = ? ORDER BY id", action)

    private fun countAction(action: String) = count("SELECT count(*) FROM audit_logs WHERE action = ?", action)

    @Test
    fun `sau khi duyet kem ghi chu, xem va tai boi giang vien va admin chi ghi ID, khong ghi ly do, ghi chu, ten tep`() {
        val id = createRequest(student, session(openSession()), file(secretFile, png))
        val att = jdbc.queryForObject("SELECT id FROM leave_request_attachments", Long::class.java)!!
        post("/api/leave-requests/$id/approve", mapOf("note" to secretNote), teacher).andExpect(status().isOk)

        get("/api/leave-requests/$id", student).andExpect(status().isOk) // chủ đơn tự xem: không ghi LEAVE_VIEWED
        assertThat(rows("LEAVE_VIEWED")).isEmpty()
        get("/api/leave-requests/$id", teacher).andExpect(status().isOk)
        get("/api/leave-requests/$id", admin).andExpect(status().isOk)
        get("/api/leave-requests/$id/attachments/$att", teacher).andExpect(status().isOk)
        get("/api/leave-requests/$id/attachments/$att", admin).andExpect(status().isOk)

        assertThat(rows("LEAVE_VIEWED").map { it["actor_username"] }).containsExactly("gv01", "admin")
        assertThat(rows("LEAVE_ATTACHMENT_DOWNLOADED").map { it["actor_username"] }).containsExactly("gv01", "admin")

        // Mọi dòng audit: không có ghi chú, tên tệp, lý do, và không có nội dung tệp
        val all = jdbc.queryForList("SELECT coalesce(details, '') || coalesce(actor_username, '') || coalesce(target_type, '') FROM audit_logs", String::class.java).joinToString("\n")
        assertThat(all).doesNotContain(secretNote, "HIV", "xet-nghiem", reason, "SECRET-MARKER")
        // Dòng duyệt chỉ ghi "có ghi chú hay không", không ghi nội dung
        assertThat(rows("LEAVE_APPROVED").single()["details"] as String).contains("\"hasNote\":true")
        assertThat(auditService.verifyChain().valid).isTrue()
    }

    @Test
    fun `nguoi khong co quyen hoac chua dang nhap khong sinh duoc dong LEAVE_VIEWED hay LEAVE_ATTACHMENT_DOWNLOADED gia`() {
        val id = createRequest(student, session(openSession()), file("a.png", png))
        val att = jdbc.queryForObject("SELECT id FROM leave_request_attachments", Long::class.java)!!
        val before = auditActions()

        for (token in listOf(classmate, outsider, otherTeacher, otherStudent)) {
            get("/api/leave-requests/$id", token).andExpect(status().isNotFound)
            get("/api/leave-requests/$id/attachments/$att", token).andExpect(status().isNotFound)
        }
        get("/api/leave-requests/$id").andExpect(status().isUnauthorized)
        get("/api/leave-requests/$id/attachments/$att").andExpect(status().isUnauthorized)
        get("/api/leave-requests/${id + 500}", teacher).andExpect(status().isNotFound)
        get("/api/leave-requests/${id + 500}", admin).andExpect(status().isNotFound)

        assertThat(auditActions()).describedAs("không có dòng audit mới nào").isEqualTo(before)
    }

    @Test
    fun `tai tep bang ID tep cua don khac (tron id don va id tep) bi 404 va khong ghi dong da tai`() {
        // sv01 và sv02 cùng lớp A; mỗi người một đơn có tệp
        val own = createRequest(student, session(openSession()), file("cua-toi.png", png))
        val mate = createRequest(classmate, session(openSession()), file("cua-ban.pdf", pdf))
        val ownAtt = jdbc.queryForObject("SELECT id FROM leave_request_attachments WHERE leave_request_id = ?", Long::class.java, own)!!
        val mateAtt = jdbc.queryForObject("SELECT id FROM leave_request_attachments WHERE leave_request_id = ?", Long::class.java, mate)!!
        val before = countAction("LEAVE_ATTACHMENT_DOWNLOADED")

        // Đơn của mình + tệp của bạn: phải 404 (không được trả tệp của bạn nhờ đơn của mình)
        get("/api/leave-requests/$own/attachments/$mateAtt", student).andExpect(status().isNotFound)
        // Đơn của bạn + tệp của mình: sv01 không được xem đơn của sv02 nên 404
        get("/api/leave-requests/$mate/attachments/$ownAtt", student).andExpect(status().isNotFound)
        // Giảng viên đúng lớp nhưng ghép sai id đơn và id tệp: 404, không có dòng audit
        get("/api/leave-requests/$own/attachments/$mateAtt", teacher).andExpect(status().isNotFound)
        // Giảng viên lớp khác ghép id bất kỳ: 404
        get("/api/leave-requests/$own/attachments/$ownAtt", otherTeacher).andExpect(status().isNotFound)
        assertThat(countAction("LEAVE_ATTACHMENT_DOWNLOADED")).describedAs("tải bị từ chối không được ghi là 'đã tải'").isEqualTo(before)

        // Ghép đúng thì tải được và có đúng một dòng
        get("/api/leave-requests/$mate/attachments/$mateAtt", classmate).andExpect(status().isOk)
        assertThat(countAction("LEAVE_ATTACHMENT_DOWNLOADED")).isEqualTo(before + 1)
        assertThat(rows("LEAVE_ATTACHMENT_DOWNLOADED").single()["target_id"]).isEqualTo(mateAtt)
    }
}
