package vn.edu.actvn.kstudy.api.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.context.TestPropertySource
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.user.Role
import java.time.Duration

// H1: đăng nhập còn bị giới hạn theo TÊN ĐĂNG NHẬP (chuẩn hóa lowercase + trim), nên đổi IP/giả X-Forwarded-For vẫn bị chặn.
// Giới hạn theo IP (auth-per-minute) để rất cao: chỉ giới hạn theo tên đăng nhập có tác dụng ở đây.
@TestPropertySource(properties = ["app.rate-limit.login-per-username-per-minute=3"])
class LoginUsernameRateLimitTest : IntegrationTest() {

    @Test
    fun `doi IP va XFF van bi chan theo ten dang nhap, ten viet hoa hoac co khoang trang tinh la mot khoa`() {
        createUser("sv01", Role.STUDENT, "AT1")
        createUser("sv02", Role.STUDENT, "AT2")
        fun attempt(username: String, ip: String, password: String = "SaiMatKhau1") =
            postFrom("/api/auth/login", mapOf("username" to username, "password" to password), ip, forwardedFor = "203.0.113.${ip.substringAfterLast('.')}")
                .andReturn().response

        // 3 lần dò từ 3 IP khác nhau, mỗi lần một cách viết tên khác nhau
        assertThat(attempt("sv01", "198.51.100.1").status).isEqualTo(401)
        assertThat(attempt("SV01", "198.51.100.2").status).isEqualTo(401)
        assertThat(attempt(" sv01 ", "198.51.100.3").status).isEqualTo(401)

        // Lần thứ 4 từ IP hoàn toàn mới: bị chặn, kể cả khi mật khẩu ĐÚNG (chặn trước khi kiểm tra mật khẩu)
        val blocked = attempt("Sv01", "198.51.100.4", PASSWORD)
        assertThat(blocked.status).isEqualTo(429)
        assertThat(blocked.getContentAsString(Charsets.UTF_8)).contains("\"code\":\"RATE_LIMITED\"")
        assertThat(blocked.getHeader("Retry-After")!!.toLong()).isBetween(1, 60)
        assertThat(blocked.contentType).startsWith("application/json")

        // Tên đăng nhập khác không bị ảnh hưởng
        assertThat(attempt("sv02", "198.51.100.1", PASSWORD).status).isEqualTo(200)

        // Request bị chặn không tạo audit và không tăng bộ đếm sai: tài khoản chưa bị khóa (mới sai 3 lần < 5)
        assertThat(users.findByUsername("sv01")!!.lockedUntil).isNull()
        assertThat(auditActions().count { it == "LOGIN_FAILED" }).isEqualTo(3)

        // Sang cửa sổ mới thì đăng nhập lại được
        clock.advance(Duration.ofMinutes(2))
        assertThat(attempt("sv01", "198.51.100.5", PASSWORD).status).isEqualTo(200)
    }
}
