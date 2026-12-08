package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Duration
import java.time.Instant

// Cửa sổ ngày của đơn xin nghỉ: tối đa 30 ngày trước đến 60 ngày tới, tính theo NGÀY Ở VIỆT NAM (Asia/Ho_Chi_Minh, UTC+7),
// không phải ngày UTC. Đồng hồ test (MutableClock.withZone) giờ tôn trọng múi giờ nên biên nửa đêm kiểm được thật.
class LeaveDateWindowTest : LeaveAttackTestBase() {

    // Đặt đồng hồ rồi đăng nhập lại (token cũ phát hành lúc 02:00Z đã hết hạn)
    private fun at(instant: String): String {
        clock.now = Instant.parse(instant)
        return login("sv01")
    }

    private fun leave(date: String, token: String) = submit(classId, mapOf("reason" to reason, "leaveDate" to date), token)

    private fun ok(date: String, token: String) = leave(date, token).andExpect(status().isCreated)

    private fun rejected(date: String, token: String) =
        leave(date, token).andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_DATE"))

    @Test
    fun `23h59 gio Viet Nam van la ngay 04-12, biên la 30 ngay truoc va 60 ngay toi tinh tu ngay do`() {
        val token = at("2026-12-04T16:59:59Z") // 23:59:59 ngày 04/12 ở Việt Nam, vẫn là 04/12 ở UTC
        ok("2027-02-02", token)       // +60 ngày
        rejected("2027-02-03", token) // +61 ngày
        ok("2026-11-04", token)       // -30 ngày
        rejected("2026-11-03", token) // -31 ngày
        assertThat(count("SELECT count(*) FROM leave_requests")).isEqualTo(2)
    }

    @Test
    fun `0h gio Viet Nam la ngay 05-12 du UTC van la 04-12, cua so truot di dung mot ngay`() {
        val token = at("2026-12-04T17:00:00Z") // 00:00:00 ngày 05/12 ở Việt Nam, nhưng vẫn là 04/12 ở UTC
        ok("2027-02-03", token)       // +60 ngày tính từ 05/12 (nếu tính theo UTC thì đây là +61 và bị từ chối)
        rejected("2027-02-04", token) // +61 ngày
        ok("2026-11-05", token)       // -30 ngày
        rejected("2026-11-04", token) // -31 ngày (nếu tính theo UTC thì đây là -30 và được nhận)
        assertThat(count("SELECT count(*) FROM leave_requests")).isEqualTo(2)
    }

    @Test
    fun `biên qua nam moi theo gio Viet Nam, 31-12 17h UTC da la 01-01 o Viet Nam`() {
        val token = at("2026-12-31T17:00:00Z") // 00:00 ngày 01/01/2027 ở Việt Nam
        ok("2027-03-02", token)        // +60 ngày tính từ 01/01/2027
        rejected("2027-03-03", token)
        ok("2026-12-02", token)        // -30 ngày
        rejected("2026-12-01", token)
    }

    @Test
    fun `don gan phien - phien mo dung 30 ngay truoc thi duoc, cu hon 1 mili giay thi bi tu choi`() {
        val sessionId = openSession()
        fun openedAgo(age: Duration) {
            val opened = clock.instant().minus(age)
            jdbc.update(
                "UPDATE attendance_sessions SET opened_at = ?::timestamptz, expires_at = ?::timestamptz WHERE id = ?",
                opened.toString(), opened.plusSeconds(900).toString(), sessionId,
            )
        }

        openedAgo(Duration.ofDays(30).plusMillis(1))
        submit(classId, session(sessionId), student).andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_DATE"))
        assertThat(count("SELECT count(*) FROM leave_requests")).isZero()
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'LEAVE_REQUESTED'")).isZero()

        openedAgo(Duration.ofDays(30)) // đúng biên: vẫn được
        submit(classId, session(sessionId), student).andExpect(status().isCreated)
        assertThat(count("SELECT count(*) FROM leave_requests")).isEqualTo(1)
    }

    @Test
    fun `phien cua lop khac hoac phien khong ton tai bi 404 du phien cu hay moi, khong lo phien cua lop khac`() {
        val otherSession = openSession(otherClassId, otherTeacher)
        val mine = submit(classId, session(otherSession), student).reply()
        val missing = submit(classId, session(otherSession + 9999), student).reply()
        assertThat(mine.status).isEqualTo(404)
        assertThat(missing.status).isEqualTo(404)
        assertThat(mine.body).describedAs("không phân biệt được phiên tồn tại ở lớp khác với phiên không tồn tại").isEqualTo(missing.body)
        assertThat(count("SELECT count(*) FROM leave_requests")).isZero()
    }
}
