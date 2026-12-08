package vn.edu.actvn.kstudy.api.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doAnswer
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.user.Role
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// S4: đăng nhập ĐÚNG không được ghi đè cả dòng users từ entity đọc trước bcrypt (đảo ngược thao tác đặt lại mật khẩu / vô hiệu hóa của admin
// chạy đồng thời). bcrypt mất cả phần tư giây giữa lúc đọc user và lúc ghi kết quả, đủ để admin xen vào. Ở đây bcrypt bị giữ cứng bằng spy
// (xác định, không dựa vào may rủi), admin sửa dòng users bằng JDBC (đã commit) rồi mới thả bcrypt cho đăng nhập chạy tiếp.
//   Trước khi sửa: đăng nhập được 200 và dòng users bị ghi đè về mật khẩu cũ / enabled = true (admin bị đảo ngược).
//   Sau khi sửa: chỉ UPDATE có điều kiện cho hai cột bộ đếm; điều kiện sai nên đăng nhập bị từ chối 401, dòng của admin còn nguyên.
class LoginOverwriteRaceTest : IntegrationTest() {
    @MockitoSpyBean lateinit var encoder: PasswordEncoder

    private val adminHash: String by lazy { BCryptPasswordEncoder(4).encode("Admin-Dat-Lai-123")!! }

    // failed_attempts > 0: lúc đăng nhập đúng, entity bị sửa (bộ đếm về 0) nên Hibernate ghi CẢ DÒNG; nếu bộ đếm đã là 0 thì entity không "dirty",
    // không có UPDATE nào và lỗi không lộ ra (đúng với tình huống thật: người dùng vừa gõ sai mật khẩu vài lần rồi gõ đúng)
    private fun createStudentWithFailedAttempts() {
        createUser("sv01", Role.STUDENT, "AT1")
        jdbc.update("UPDATE users SET failed_attempts = 2 WHERE username = 'sv01'")
    }

    private fun userRow() = jdbc.queryForMap(
        "SELECT password_hash, must_change_password, enabled, failed_attempts, locked_until FROM users WHERE username = 'sv01'",
    )

    // Đăng nhập đúng mật khẩu, bị giữ ở bcrypt; trong lúc đó chạy adminChange (SQL đã commit), rồi thả. Trả về HTTP status của lượt đăng nhập.
    private fun loginWhileAdminChanges(adminChange: () -> Unit): Int {
        val started = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        doAnswer { invocation ->
            if (invocation.getArgument<CharSequence>(0).toString() == PASSWORD) {
                started.countDown()
                proceed.await(60, TimeUnit.SECONDS)
            }
            invocation.callRealMethod()
        }.`when`(encoder).matches(ArgumentMatchers.any(CharSequence::class.java), ArgumentMatchers.anyString())

        val pool = Executors.newSingleThreadExecutor()
        try {
            val login = pool.submit<Int> { post("/api/auth/login", mapOf("username" to "sv01", "password" to PASSWORD)).andReturn().response.status }
            assertThat(started.await(30, TimeUnit.SECONDS)).describedAs("đăng nhập phải vào tới bước bcrypt").isTrue()
            adminChange()
            proceed.countDown()
            return login.get(60, TimeUnit.SECONDS)
        } finally {
            proceed.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun `admin dat lai mat khau trong luc dang nhap chay bcrypt - dang nhap bi tu choi va mat khau moi cua admin con nguyen`() {
        createStudentWithFailedAttempts()

        val statusCode = loginWhileAdminChanges {
            jdbc.update("UPDATE users SET password_hash = ?, must_change_password = TRUE WHERE username = 'sv01'", adminHash)
        }

        val row = userRow()
        assertThat(row["password_hash"]).describedAs("mật khẩu admin vừa đặt phải còn nguyên, không bị ghi đè về mật khẩu cũ").isEqualTo(adminHash)
        assertThat(row["must_change_password"]).isEqualTo(true)
        assertThat(statusCode).describedAs("đăng nhập bằng mật khẩu CŨ sau khi admin đã đặt lại không được cấp token").isEqualTo(401)
        assertThat(auditActions()).doesNotContain("LOGIN_SUCCESS")
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens", Long::class.java)).isZero()
    }

    @Test
    fun `admin vo hieu hoa tai khoan trong luc dang nhap chay bcrypt - tai khoan van bi vo hieu hoa, khong duoc cap token`() {
        createStudentWithFailedAttempts()

        val statusCode = loginWhileAdminChanges { jdbc.update("UPDATE users SET enabled = FALSE WHERE username = 'sv01'") }

        assertThat(userRow()["enabled"]).describedAs("admin đã vô hiệu hóa: đăng nhập không được bật lại").isEqualTo(false)
        assertThat(statusCode).isEqualTo(401)
        assertThat(auditActions()).doesNotContain("LOGIN_SUCCESS")
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens", Long::class.java)).isZero()
    }

    @Test
    fun `dang nhap dung binh thuong van dat lai bo dem sai va mo khoa, khong dung toi cot khac`() {
        createUser("sv01", Role.STUDENT, "AT1", mustChangePassword = true)
        jdbc.update("UPDATE users SET failed_attempts = 3 WHERE username = 'sv01'")
        val before = userRow()

        post("/api/auth/login", mapOf("username" to "sv01", "password" to PASSWORD)).andExpect(status().isOk)

        val after = userRow()
        assertThat(after["failed_attempts"]).isEqualTo(0)
        assertThat(after["locked_until"]).isNull()
        assertThat(after["password_hash"]).isEqualTo(before["password_hash"])
        assertThat(after["must_change_password"]).isEqualTo(true)
        assertThat(after["enabled"]).isEqualTo(true)
        assertThat(auditActions()).contains("LOGIN_SUCCESS")
    }
}
