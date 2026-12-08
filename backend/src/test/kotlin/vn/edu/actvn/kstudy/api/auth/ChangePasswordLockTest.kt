package vn.edu.actvn.kstudy.api.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.user.Role
import java.time.Duration

// X2 (bước 12, sửa lần 6): đổi mật khẩu với mật khẩu hiện tại SAI từng không tăng bộ đếm khóa và không audit: kẻ có access token bị lộ đoán mật khẩu hiện tại
// (tới trần theo người dùng, ~150 lần/15 phút) không để lại dấu vết và không bao giờ bị khóa. Nay mỗi lượt sai đi cùng đường với đăng nhập sai
// (AuthService.recordFailedPassword): cộng bộ đếm, khóa theo ngưỡng, ghi đúng một dòng audit.
class ChangePasswordLockTest : IntegrationTest() {

    @Autowired lateinit var transactionTemplate: TransactionTemplate

    private fun wrongChange(token: String, n: Int = 0) =
        post("/api/auth/change-password", mapOf("currentPassword" to "SaiMatKhau-$n", "newPassword" to "MatKhauMoi-Tot-123"), token)

    @Test
    fun `X2 sai mat khau hien tai 5 lan thi tai khoan bi khoa nhu dang nhap, moi lan sai co dung mot dong audit`() {
        createUser("sv01", Role.STUDENT, "AT1")
        val token = login("sv01")

        repeat(4) { n ->
            wrongChange(token, n).andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("WRONG_PASSWORD"))
        }
        assertThat(users.findByUsername("sv01")!!.failedAttempts).describedAs("bộ đếm tăng theo từng lượt sai").isEqualTo(4)
        assertThat(users.findByUsername("sv01")!!.lockedUntil).isNull()

        // Lượt thứ 5 chạm ngưỡng: khóa (như đăng nhập; phản hồi vẫn là 400 WRONG_PASSWORD)
        wrongChange(token, 5).andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("WRONG_PASSWORD"))
        assertThat(users.findByUsername("sv01")!!.lockedUntil).describedAs("5 lượt sai phải khóa tài khoản").isNotNull()

        val actions = auditActions().filter { it == "PASSWORD_CHANGE_FAILED" || it == "ACCOUNT_LOCKED" }
        assertThat(actions).describedAs("mỗi lượt sai đúng một dòng audit (lượt khóa ghi ACCOUNT_LOCKED như đăng nhập)")
            .containsExactly("PASSWORD_CHANGE_FAILED", "PASSWORD_CHANGE_FAILED", "PASSWORD_CHANGE_FAILED", "PASSWORD_CHANGE_FAILED", "ACCOUNT_LOCKED")
        // Không đụng vào đăng nhập
        assertThat(auditActions()).doesNotContain("LOGIN_FAILED")
        // Không log mật khẩu vào audit
        val details = jdbc.queryForList("SELECT details FROM audit_logs", String::class.java).joinToString()
        assertThat(details).doesNotContain("SaiMatKhau", "MatKhauMoi")
    }

    @Test
    fun `X2 khi dang bi khoa, doi mat khau bang mat khau DUNG cung bi tu choi, mat khau khong doi, va co audit`() {
        createUser("sv01", Role.STUDENT, "AT1")
        val token = login("sv01")
        repeat(5) { n -> wrongChange(token, n).andExpect(status().isBadRequest) }
        val hashBefore = users.findByUsername("sv01")!!.passwordHash
        val auditBefore = auditActions().size

        post("/api/auth/change-password", mapOf("currentPassword" to PASSWORD, "newPassword" to "MatKhauMoi-Tot-123"), token)
            .andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"))
        assertThat(users.findByUsername("sv01")!!.passwordHash).describedAs("mật khẩu không đổi trong lúc khóa").isEqualTo(hashBefore)
        assertThat(auditActions().drop(auditBefore)).containsExactly("PASSWORD_CHANGE_FAILED")

        // Hết khóa thì đổi được bằng mật khẩu đúng
        clock.advance(Duration.ofMinutes(16))
        val fresh = login("sv01")
        post("/api/auth/change-password", mapOf("currentPassword" to PASSWORD, "newPassword" to "MatKhauMoi-Tot-123"), fresh).andExpect(status().isOk)
    }

    @Test
    fun `X2 doi mat khau dung van chay binh thuong va ghi PASSWORD_CHANGED`() {
        createUser("sv01", Role.STUDENT, "AT1")
        val token = login("sv01")
        wrongChange(token).andExpect(status().isBadRequest)
        post("/api/auth/change-password", mapOf("currentPassword" to PASSWORD, "newPassword" to "MatKhauMoi-Tot-123"), token).andExpect(status().isOk)
        assertThat(auditActions()).contains("PASSWORD_CHANGE_FAILED", "PASSWORD_CHANGED")
    }

    @Test
    fun `N1 cau ghi doi mat khau khong ghi khi tai khoan dang bi khoa, du version van khop`() {
        // Mô phỏng lượt đồng thời: đọc user (version) TRƯỚC khi lượt sai khác khóa tài khoản; khóa không tăng version nên trước đây câu ghi vẫn khớp
        createUser("sv01", Role.STUDENT, "AT1")
        val before = users.findByUsername("sv01")!!
        jdbc.update("UPDATE users SET locked_until = ?, failed_attempts = 5 WHERE id = ?", java.sql.Timestamp.from(clock.instant().plus(Duration.ofMinutes(15))), before.id)
        assertThat(users.findByUsername("sv01")!!.version).describedAs("khóa không tăng version").isEqualTo(before.version)

        val written = transactionTemplate.execute { users.changePasswordIfUnchanged(before.id!!, before.version, "\$2a\$10\$khongquantrong", clock.instant()) }
        assertThat(written).describedAs("không được đổi mật khẩu khi đang khóa").isNull()
        assertThat(users.findByUsername("sv01")!!.passwordHash).isEqualTo(before.passwordHash)
    }

    @Test
    fun `N2 doi mat khau thanh cong thi xoa bo dem sai`() {
        createUser("sv01", Role.STUDENT, "AT1")
        val token = login("sv01")
        repeat(4) { n -> wrongChange(token, n).andExpect(status().isBadRequest) }
        assertThat(users.findByUsername("sv01")!!.failedAttempts).isEqualTo(4)
        post("/api/auth/change-password", mapOf("currentPassword" to PASSWORD, "newPassword" to "MatKhauMoi-Tot-123"), token).andExpect(status().isOk)
        assertThat(users.findByUsername("sv01")!!.failedAttempts).describedAs("đổi thành công phải xóa bộ đếm sai").isEqualTo(0)
    }
}
