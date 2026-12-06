package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Duration

// Giới hạn chung của các endpoint đơn xin nghỉ (nhóm "general", theo IP). Dùng ngưỡng nhỏ riêng cho lớp này, nên lớp này
// có ApplicationContext riêng. CHỈ ĐỂ MỘT test: bộ đếm nằm trong RAM và đồng hồ test bị đóng băng nên không tự reset giữa các test.
@TestPropertySource(properties = ["app.rate-limit.general-per-minute=30"])
class LeaveRateLimitTest : LeaveAttackTestBase() {

    @Test
    fun `vuot gioi han yeu cau thi bi 429 o moi endpoint don xin nghi, khong tao don, het cua so thi dung lai duoc`() {
        // 2 yêu cầu "general" đầu tiên: mở phiên + gửi đơn
        val sessionId = openSession()
        val id = createRequest(student, session(sessionId))
        val used = 2

        var ok = 0
        var first429: Reply? = null
        while (first429 == null) {
            val r = get("/api/leave-requests/me", student).reply()
            if (r.status == 429) first429 = r else ok++
            assertThat(ok).describedAs("không bao giờ chặn").isLessThanOrEqualTo(30)
        }
        // Đúng ngưỡng: 30 yêu cầu đầu được phục vụ, yêu cầu thứ 31 bị chặn
        assertThat(ok + used).isEqualTo(30)
        assertThat(first429.code).isEqualTo("RATE_LIMITED")
        assertThat(first429.headers["Retry-After"]!!.toLong()).isBetween(1, 60)
        assertThat(first429.headers["Content-Type"]).startsWith("application/json")

        // Bị chặn trước khi vào bất kỳ logic nào: gửi đơn, duyệt, tải tệp đều 429 và không đổi gì
        val before = count("SELECT count(*) FROM leave_requests")
        val auditBefore = auditActions()
        val date = java.time.LocalDate.now(clock).plusDays(3).toString()
        assertThat(submit(classId, mapOf("reason" to reason, "leaveDate" to date), classmate).reply().status).isEqualTo(429)
        assertThat(post("/api/leave-requests/$id/approve", token = teacher).reply().status).isEqualTo(429)
        assertThat(post("/api/leave-requests/$id/reject", mapOf("note" to "x"), teacher).reply().status).isEqualTo(429)
        assertThat(get("/api/leave-requests/$id", teacher).reply().status).isEqualTo(429)
        assertThat(get("/api/leave-requests/$id/attachments/1", student).reply().status).isEqualTo(429)
        assertThat(count("SELECT count(*) FROM leave_requests")).isEqualTo(before)
        assertThat(requestStatus(id)).isEqualTo("PENDING")
        assertThat(auditActions()).isEqualTo(auditBefore)

        // Sang cửa sổ mới (đồng hồ test tua): dùng lại được. Đăng nhập lại vì token cũ đã hết hạn theo đồng hồ này.
        clock.advance(Duration.ofMinutes(2))
        val fresh = login("gv01")
        post("/api/leave-requests/$id/approve", token = fresh).andExpect(status().isOk)
    }
}
