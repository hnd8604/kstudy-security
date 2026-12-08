package vn.edu.actvn.kstudy.api.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doAnswer
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.user.Role
import java.sql.Timestamp
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// Nhánh bcrypt ngoài transaction của đăng nhập (xem AuthService.login): lúc bcrypt chạy, admin đặt lại mật khẩu (hạn mới đi cùng mật khẩu mới) hoặc khóa tài khoản.
// Mật khẩu cũ đã hết hạn, nhưng đăng nhập KHÔNG được báo "hết hạn" cho trạng thái đã đổi: phải theo nhánh CHANGED_DURING_LOGIN (401 thường), không cấp token.
class TempPasswordExpiryRaceTest : IntegrationTest() {
    @MockitoSpyBean lateinit var encoder: PasswordEncoder

    private fun <T> holdLogin(whileHeld: () -> Unit, login: () -> T): T {
        val started = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        doAnswer { inv ->
            if (inv.getArgument<CharSequence>(0).toString() == PASSWORD) {
                started.countDown()
                proceed.await(60, TimeUnit.SECONDS)
            }
            inv.callRealMethod()
        }.`when`(encoder).matches(ArgumentMatchers.any(CharSequence::class.java), ArgumentMatchers.anyString())
        val pool = Executors.newSingleThreadExecutor()
        try {
            val running = pool.submit<T> { login() }
            assertThat(started.await(30, TimeUnit.SECONDS)).isTrue()
            whileHeld()
            proceed.countDown()
            return running.get(60, TimeUnit.SECONDS)
        } finally {
            proceed.countDown()
            pool.shutdownNow()
        }
    }

    private fun setup(): Pair<Long, String> {
        createUser("admin", Role.ADMIN)
        val admin = login("admin")
        val id = createUser("sv01", Role.STUDENT, "AT1", mustChangePassword = true).id!!
        jdbc.update("UPDATE users SET temp_password_expires_at = ? WHERE id = ?", Timestamp.from(clock.instant().minusSeconds(60)), id)
        return id to admin
    }

    private fun attempt() = post("/api/auth/login", mapOf("username" to "sv01", "password" to PASSWORD)).andReturn().response

    @Test
    fun `admin dat lai mat khau trong luc bcrypt chay - mat khau cu het han khong bi bao het han, khong cap token, audit CHANGED_DURING_LOGIN`() {
        val (id, admin) = setup()
        val res = holdLogin({ post("/api/admin/users/$id/reset-password", token = admin).andExpect(status().isOk) }) { attempt() }
        assertThat(res.status).isEqualTo(401)
        assertThat(res.getContentAsString(Charsets.UTF_8)).contains("BAD_CREDENTIALS").doesNotContain("TEMP_PASSWORD_EXPIRED")
        val reasons = jdbc.queryForList("SELECT details FROM audit_logs WHERE action = 'LOGIN_FAILED'", String::class.java)
        assertThat(reasons.single()).contains("CHANGED_DURING_LOGIN")
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id = ?", Long::class.java, id)).isZero()
    }

    @Test
    fun `tai khoan bi khoa trong luc bcrypt chay - mat khau tam het han van chi nhan 401 thuong`() {
        val (id, _) = setup()
        val res = holdLogin({
            jdbc.update("UPDATE users SET locked_until = ? WHERE id = ?", Timestamp.from(clock.instant().plus(Duration.ofMinutes(10))), id)
        }) { attempt() }
        assertThat(res.status).isEqualTo(401)
        assertThat(res.getContentAsString(Charsets.UTF_8)).contains("BAD_CREDENTIALS").doesNotContain("TEMP_PASSWORD_EXPIRED")
    }

    @Test
    fun `tai khoan bi vo hieu hoa trong luc bcrypt chay - 401 thuong, audit LOGIN_FAILED reason DISABLED nhu nhanh thuong`() {
        val (id, _) = setup()
        val res = holdLogin({ jdbc.update("UPDATE users SET enabled = FALSE WHERE id = ?", id) }) { attempt() }
        assertThat(res.status).isEqualTo(401)
        assertThat(res.getContentAsString(Charsets.UTF_8)).contains("BAD_CREDENTIALS").doesNotContain("TEMP_PASSWORD_EXPIRED")
        val reasons = jdbc.queryForList("SELECT details FROM audit_logs WHERE action = 'LOGIN_FAILED'", String::class.java)
        assertThat(reasons.single()).contains("DISABLED")
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id = ?", Long::class.java, id)).isZero()
    }

    @Test
    fun `khong co xen ke - cung mat khau het han tra TEMP_PASSWORD_EXPIRED (doi chung cho hai test tren)`() {
        setup()
        post("/api/auth/login", mapOf("username" to "sv01", "password" to PASSWORD)).andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("TEMP_PASSWORD_EXPIRED"))
    }
}
