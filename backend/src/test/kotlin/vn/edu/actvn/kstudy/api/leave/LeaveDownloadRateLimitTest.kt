package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.context.TestPropertySource
import java.time.Duration

// M2: tải tệp minh chứng (đọc + giải mã cả tệp trong RAM) có giới hạn riêng theo IP, ngoài giới hạn chung.
// Ngưỡng 3 lần/phút riêng cho lớp này (ApplicationContext riêng). Bộ đếm nằm trong RAM và đồng hồ test bị đóng băng
// nên CHỈ ĐỂ MỘT test trong lớp.
@TestPropertySource(properties = ["app.rate-limit.download-per-minute=3"])
class LeaveDownloadRateLimitTest : LeaveAttackTestBase() {

    @Test
    fun `tai tep vuot 3 lan moi phut thi bi 429 va khong doc tep, cac endpoint khac cung IP van dung duoc, het cua so thi tai lai duoc`() {
        val id = createRequest(student, session(openSession()), file("a.png", png))
        val att = jdbc.queryForObject("SELECT id FROM leave_request_attachments", Long::class.java)!!
        val ip = "198.51.100.40"

        repeat(3) { assertThat(getFrom("/api/leave-requests/$id/attachments/$att", ip, token = student).reply().status).isEqualTo(200) }
        val blocked = getFrom("/api/leave-requests/$id/attachments/$att", ip, forwardedFor = "203.0.113.1", token = student).reply()
        assertThat(blocked.status).isEqualTo(429)
        assertThat(blocked.code).isEqualTo("RATE_LIMITED")
        assertThat(blocked.headers["Retry-After"]!!.toLong()).isBetween(1, 60)
        // Bị chặn trước khi vào service: không có dòng audit tải thứ 4
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'LEAVE_ATTACHMENT_DOWNLOADED'")).isEqualTo(3)

        // Endpoint khác của cùng IP (giới hạn chung rất cao) vẫn dùng được; IP khác vẫn tải được
        assertThat(getFrom("/api/leave-requests/me", ip, token = student).reply().status).isEqualTo(200)
        assertThat(getFrom("/api/leave-requests/$id/attachments/$att", "198.51.100.41", token = student).reply().status).isEqualTo(200)

        clock.advance(Duration.ofMinutes(2))
        val fresh = login("sv01")
        assertThat(getFrom("/api/leave-requests/$id/attachments/$att", ip, token = fresh).reply().status).isEqualTo(200)
    }
}
