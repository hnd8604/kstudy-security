package vn.edu.actvn.kstudy.api.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.user.Role
import java.time.Duration

class AuthSecurityTest : IntegrationTest() {

    @Test
    fun `sai mat khau 5 lan thi tai khoan bi khoa, dung mat khau cung khong vao duoc`() {
        createUser("sv01", Role.STUDENT, "AT1")
        repeat(5) {
            post("/api/auth/login", mapOf("username" to "sv01", "password" to "SaiMatKhau1")).andExpect(status().isUnauthorized)
        }
        // Lần 6 nhập ĐÚNG mật khẩu vẫn bị từ chối vì đang khóa
        post("/api/auth/login", mapOf("username" to "sv01", "password" to PASSWORD)).andExpect(status().isUnauthorized)
        assertThat(users.findByUsername("sv01")!!.lockedUntil).isNotNull()
        assertThat(auditActions()).contains("ACCOUNT_LOCKED")

        // Hết 15 phút khóa thì đăng nhập lại được
        clock.advance(Duration.ofMinutes(16))
        login("sv01")
    }

    @Test
    fun `thong bao loi giong nhau du tai khoan khong ton tai hay sai mat khau`() {
        createUser("sv01", Role.STUDENT, "AT1")
        val unknown = post("/api/auth/login", mapOf("username" to "khongco", "password" to "SaiMatKhau1"))
            .andExpect(status().isUnauthorized).andReturn().response.contentAsString
        val wrong = post("/api/auth/login", mapOf("username" to "sv01", "password" to "SaiMatKhau1"))
            .andExpect(status().isUnauthorized).andReturn().response.contentAsString
        assertThat(unknown).isEqualTo(wrong)
    }

    @Test
    fun `refresh token bi dung lai thi thu hoi toan bo phien`() {
        createUser("sv01", Role.STUDENT, "AT1")
        val first = post("/api/auth/login", mapOf("username" to "sv01", "password" to PASSWORD))
        val oldRefresh: String = json(first, "$.refreshToken")

        val rotated = post("/api/auth/refresh", mapOf("refreshToken" to oldRefresh)).andExpect(status().isOk)
        val newRefresh: String = json(rotated, "$.refreshToken")

        // Kẻ trộm dùng lại token cũ → bị từ chối, và token mới của chủ tài khoản cũng bị thu hồi
        post("/api/auth/refresh", mapOf("refreshToken" to oldRefresh)).andExpect(status().isUnauthorized)
        post("/api/auth/refresh", mapOf("refreshToken" to newRefresh)).andExpect(status().isUnauthorized)
        assertThat(auditActions()).contains("REFRESH_TOKEN_REUSED")
    }

    // W4: khi còn mật khẩu tạm chỉ được ĐỌC hồ sơ, không được sửa
    @Test
    fun `W4 tai khoan mat khau tam doc duoc ho so nhung khong sua duoc`() {
        createUser("sv01", Role.STUDENT, "AT1", mustChangePassword = true)
        val token = login("sv01")
        get("/api/me", token).andExpect(status().isOk)
        put("/api/me", mapOf("fullName" to "Ten Moi"), token).andExpect(status().isForbidden)
            .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"))
    }

    @Test
    fun `tai khoan mat khau tam phai doi mat khau truoc khi dung API khac`() {
        createUser("sv01", Role.STUDENT, "AT1", mustChangePassword = true)
        val token = login("sv01")
        get("/api/classes", token).andExpect(status().isForbidden)
            .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"))

        val changed = post("/api/auth/change-password", mapOf("currentPassword" to PASSWORD, "newPassword" to "MatKhauMoi2026"), token)
            .andExpect(status().isOk)
        get("/api/classes", json(changed, "$.accessToken")).andExpect(status().isOk)
    }

    @Test
    fun `mat khau yeu bi tu choi`() {
        createUser("sv01", Role.STUDENT, "AT1")
        val token = login("sv01")
        post("/api/auth/change-password", mapOf("currentPassword" to PASSWORD, "newPassword" to "12345678"), token)
            .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("WEAK_PASSWORD"))
    }

    @Test
    fun `phan quyen theo vai tro`() {
        createUser("sv01", Role.STUDENT, "AT1")
        get("/api/admin/users").andExpect(status().isUnauthorized)               // chưa đăng nhập
        get("/api/admin/users", login("sv01")).andExpect(status().isForbidden)   // sai vai trò
        get("/api/admin/users", "token.gia.mao").andExpect(status().isUnauthorized)
    }

    @Test
    fun `tu dang ky khong the tu chon vai tro ADMIN (mass assignment)`() {
        post(
            "/api/auth/register",
            mapOf("username" to "hacker", "password" to "Matkhau123", "fullName" to "H", "studentCode" to "AT9", "role" to "ADMIN"),
        ).andExpect(status().isCreated).andExpect(jsonPath("$.role").value("STUDENT"))
    }

    @Test
    fun `email va so dien thoai duoc ma hoa AES-GCM trong database`() {
        createUser("sv01", Role.STUDENT, "AT1")
        put("/api/me", mapOf("fullName" to "Lê Văn An", "email" to "an@example.com", "phone" to "0912345678"), login("sv01"))
            .andExpect(status().isOk).andExpect(jsonPath("$.email").value("an@example.com"))

        val row = jdbc.queryForMap("SELECT email_enc, phone_enc, email_lookup FROM users WHERE username = 'sv01'")
        assertThat(row["email_enc"] as String).startsWith("v1:").doesNotContain("an@example.com")
        assertThat(row["phone_enc"] as String).startsWith("v1:").doesNotContain("0912345678")
        assertThat(row["email_lookup"] as String).hasSize(64)
    }
}
