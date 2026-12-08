package vn.edu.actvn.kstudy.api.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.context.TestPropertySource
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.user.Role

// H1: giả header X-Forwarded-For không được đổi khóa đếm của rate limit.
// MockMvc không qua Tomcat/RemoteIpValve, nên request.remoteAddr đặt ở đây chính là "IP kết nối" mà ứng dụng thấy.
// Ngưỡng nhỏ riêng cho lớp này (nên có ApplicationContext riêng). Bộ đếm nằm trong RAM và đồng hồ test bị đóng băng
// nên không tự reset: mỗi test dùng IP riêng và không gọi đăng nhập ở bước chuẩn bị.
@TestPropertySource(properties = ["app.rate-limit.auth-per-minute=3"])
class RateLimitSpoofingTest : IntegrationTest() {

    private val badLogin = mapOf("username" to "khong-co-ai", "password" to "SaiMatKhau1")

    @Test
    fun `doi X-Forwarded-For moi request khong ne duoc rate limit, khoa dem van la IP ket noi`() {
        val attacker = "198.51.100.7"
        // Kẻ tấn công thay X-Forwarded-For mỗi request (nếu filter tin header này thì mỗi request một bộ đếm riêng, không bao giờ bị chặn)
        val statuses = (1..6).map { i -> postFrom("/api/auth/login", badLogin, attacker, forwardedFor = "203.0.113.$i").andReturn().response.status }
        assertThat(statuses.take(3)).describedAs("3 request đầu được phục vụ").containsOnly(401)
        assertThat(statuses.drop(3)).describedAs("từ request thứ 4 bị chặn dù XFF khác nhau").containsOnly(429)

        // Cũng không né được bằng cách nhồi nhiều IP / giá trị lạ vào header
        for (xff in listOf("1.1.1.1, 2.2.2.2", "x".repeat(100), "", "::1", "127.0.0.1")) {
            val r = postFrom("/api/auth/login", badLogin, attacker, forwardedFor = xff).andReturn().response
            assertThat(r.status).describedAs("XFF=${xff.take(20)}").isEqualTo(429)
        }
        val blocked = postFrom("/api/auth/login", badLogin, attacker, forwardedFor = "9.9.9.9").andReturn().response
        assertThat(blocked.getContentAsString(Charsets.UTF_8)).contains("RATE_LIMITED")
        assertThat(blocked.getHeader("Retry-After")!!.toLong()).isBetween(1, 60)
    }

    // Không còn proxy tin cậy: Forwarded (RFC 7239), X-Real-IP và các biến thể cũng bị bỏ qua như X-Forwarded-For
    @Test
    fun `Forwarded va X-Real-IP gia khong ne duoc rate limit va khong chuyen bo dem sang IP khac`() {
        val attacker = "198.51.100.40"
        val statuses = (1..6).map { i ->
            postFrom(
                "/api/auth/login", badLogin, attacker, token = null,
                extraHeaders = mapOf("Forwarded" to "for=203.0.113.$i", "X-Real-IP" to "203.0.113.${100 + i}", "X-Client-IP" to "203.0.113.${200 + i}"),
            ).andReturn().response.status
        }
        assertThat(statuses.take(3)).containsOnly(401)
        assertThat(statuses.drop(3)).containsOnly(429)

        // Nạn nhân (IP kết nối khác) gửi header giả y hệt IP kẻ tấn công: vẫn được phục vụ vì header bị bỏ qua
        val victim = postFrom(
            "/api/auth/login", badLogin, "198.51.100.41", extraHeaders = mapOf("Forwarded" to "for=$attacker", "X-Real-IP" to attacker, "X-Forwarded-For" to attacker),
        ).andReturn().response
        assertThat(victim.status).isEqualTo(401)
    }

    @Test
    fun `nan nhan khong bi chan vi IP khac, du kem X-Forwarded-For trung voi IP cua ke tan cong`() {
        val attacker = "198.51.100.20"
        repeat(5) { postFrom("/api/auth/login", badLogin, attacker, forwardedFor = "198.51.100.99") }
        assertThat(postFrom("/api/auth/login", badLogin, attacker).andReturn().response.status).isEqualTo(429)

        // Người dùng khác (IP kết nối khác) gửi XFF giống hệt IP kẻ tấn công: vẫn được phục vụ, vì XFF bị bỏ qua
        val victim = "198.51.100.21"
        val r = postFrom("/api/auth/login", badLogin, victim, forwardedFor = attacker).andReturn().response
        assertThat(r.status).isEqualTo(401)
    }

    @Test
    fun `nguoi dung that dang nhap duoc khi chua vuot gioi han, va khong anh huong boi IP khac`() {
        createUser("sv01", Role.STUDENT, "AT1")
        val ok = postFrom("/api/auth/login", mapOf("username" to "sv01", "password" to PASSWORD), "198.51.100.30", forwardedFor = "8.8.8.8")
            .andReturn().response
        assertThat(ok.status).isEqualTo(200)
    }
}
