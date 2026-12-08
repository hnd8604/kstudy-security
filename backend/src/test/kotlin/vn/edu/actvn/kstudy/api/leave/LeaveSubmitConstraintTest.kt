package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.LocalDate

// LeaveRequestService.submit: chỉ vi phạm chỉ mục UNIQUE "một đơn chờ" mới được báo là LEAVE_ALREADY_PENDING.
// Vi phạm ràng buộc khác phải ra 409 CONFLICT chung (không đoán sai nguyên nhân, không lộ tên ràng buộc/SQL).
class LeaveSubmitConstraintTest : LeaveAttackTestBase() {

    @Test
    fun `vi pham rang buoc khac chi muc don cho khong bi bao nham la LEAVE_ALREADY_PENDING, khong de lai don, tep hay audit`() {
        val sessionId = openSession()
        // Ràng buộc CHECK tạm thời khiến mọi INSERT vào leave_requests đều bị Postgres từ chối (không phải chỉ mục uq_leave_one_pending_*)
        jdbc.execute("ALTER TABLE leave_requests ADD CONSTRAINT tmp_chan_moi_don CHECK (false) NOT VALID")
        val replies = try {
            listOf(
                submit(classId, session(sessionId), student, file("a.png", png)).reply(),
                submit(classId, mapOf("reason" to reason, "leaveDate" to LocalDate.now(clock).plusDays(1).toString()), student).reply(),
            )
        } finally {
            jdbc.execute("ALTER TABLE leave_requests DROP CONSTRAINT tmp_chan_moi_don")
        }

        for (r in replies) {
            assertThat(r.status).describedAs("$r").isEqualTo(409)
            assertThat(r.code).describedAs("không được báo nhầm là đơn đang chờ: $r").isEqualTo("CONFLICT")
            assertThat(r.body).doesNotContain("LEAVE_ALREADY_PENDING", "tmp_chan_moi_don", "violates", "leave_requests", "INSERT")
        }
        assertThat(count("SELECT count(*) FROM leave_requests")).isZero()
        assertThat(count("SELECT count(*) FROM leave_request_attachments")).isZero()
        assertThat(filesOnDisk()).describedAs("không để lại tệp mồ côi").isEmpty()
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'LEAVE_REQUESTED'")).isZero()

        // Hết lỗi thì gửi lại được ngay: lần thất bại không để lại trạng thái "đang chờ" ma
        submit(classId, session(sessionId), student, file("a.png", png)).andExpect(status().isCreated)
    }

    @Test
    fun `don dang cho that su van duoc bao la LEAVE_ALREADY_PENDING, dung ma, khong lan voi CONFLICT chung`() {
        val sessionId = openSession()
        createRequest(student, session(sessionId))
        val dup = submit(classId, session(sessionId), student, file("a.png", png)).reply()
        assertThat(dup.status).isEqualTo(409)
        assertThat(dup.code).isEqualTo("LEAVE_ALREADY_PENDING")
        assertThat(count("SELECT count(*) FROM leave_requests")).isEqualTo(1)
        assertThat(filesOnDisk()).isEmpty()
    }
}
