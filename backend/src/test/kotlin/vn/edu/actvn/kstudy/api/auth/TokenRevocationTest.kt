package vn.edu.actvn.kstudy.api.auth

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.config.AppProperties
import vn.edu.actvn.kstudy.api.user.Role
import java.util.UUID

// V7: access token (JWT, sống 15 phút) không được còn dùng được sau khi tài khoản bị vô hiệu hóa, đặt lại mật khẩu, đổi vai trò hay người dùng đổi mật khẩu.
// Cột users.token_version (V6) tăng ở các thao tác đó; token mang claim "tv" và bị 401 TOKEN_REVOKED nếu lệch. Sửa hồ sơ (PUT /api/me) KHÔNG tăng nó.
// application-test.yml đặt app.jwt.revocation-cache-ttl = 0 nên hiệu lực thấy ngay (cache có test riêng).
class TokenRevocationTest : IntegrationTest() {
    @Autowired lateinit var jwtEncoder: JwtEncoder
    @Autowired lateinit var props: AppProperties

    private fun ResultActions.expectRevoked() {
        andExpect(status().isUnauthorized)
        val body = andReturn().response.getContentAsString(Charsets.UTF_8)
        assertThat(JsonPath.read<String>(body, "$.code")).isEqualTo("TOKEN_REVOKED")
        assertThat(JsonPath.read<String>(body, "$.message")).isNotBlank()
        assertThat(body).describedAs("thân lỗi theo ErrorBody: không có khóa fields").doesNotContain("fields")
        assertThat(andReturn().response.getHeader("WWW-Authenticate")).startsWith("Bearer")
    }

    @Test
    fun `admin vo hieu hoa tai khoan thi access token cu bi 401 TOKEN_REVOKED ngay, bat lai khong hoi sinh token cu`() {
        val sv = createUser("sv01", Role.STUDENT, "TR1")
        createUser("admin", Role.ADMIN)
        val svToken = login("sv01")
        val adminToken = login("admin")
        get("/api/me", svToken).andExpect(status().isOk)

        put("/api/admin/users/${sv.id}/enabled", mapOf("enabled" to false), adminToken).andExpect(status().isOk)
        get("/api/me", svToken).expectRevoked()

        // Bật lại: token CŨ vẫn chết (version đã tăng và không bao giờ giảm); đăng nhập lại mới có token dùng được
        put("/api/admin/users/${sv.id}/enabled", mapOf("enabled" to true), adminToken).andExpect(status().isOk)
        get("/api/me", svToken).expectRevoked()
        get("/api/me", login("sv01")).andExpect(status().isOk)
    }

    @Test
    fun `admin dat lai mat khau thi access token cu bi 401, token cap sau khi dang nhap bang mat khau tam dung duoc`() {
        val sv = createUser("sv01", Role.STUDENT, "TR2")
        createUser("admin", Role.ADMIN)
        val svToken = login("sv01")
        val adminToken = login("admin")

        val temporary = json<String>(post("/api/admin/users/${sv.id}/reset-password", token = adminToken).andExpect(status().isOk), "$.temporaryPassword")
        get("/api/me", svToken).expectRevoked()

        // Mật khẩu tạm buộc đổi mật khẩu (cờ mcp): token mới vẫn hợp lệ về phiên bản, chỉ bị PasswordChangeRequiredFilter chặn endpoint khác (403), /api/me thì được
        val fresh = login("sv01", temporary)
        get("/api/me", fresh).andExpect(status().isOk)
    }

    @Test
    fun `doi vai tro thi access token cu bi 401 (khong con quyen cu), ke ca khi doi truc tiep bang SQL`() {
        val user = createUser("gv01", Role.TEACHER)
        val token = login("gv01")
        get("/api/me", token).andExpect(status().isOk)

        jdbc.update("UPDATE users SET role = 'STUDENT' WHERE id = ?", user.id)
        get("/api/me", token).expectRevoked()
    }

    @Test
    fun `nguoi dung sua ho so (PUT api me) KHONG lam token bi thu hoi`() {
        createUser("sv01", Role.STUDENT, "TR3")
        val token = login("sv01")
        val before = jdbc.queryForObject("SELECT token_version FROM users WHERE username = 'sv01'", Long::class.java)

        put("/api/me", mapOf("fullName" to "Tên Mới", "email" to "moi@example.com"), token).andExpect(status().isOk)
        put("/api/me", mapOf("fullName" to "Tên Lần Hai", "email" to "hai@example.com"), token).andExpect(status().isOk)

        get("/api/me", token).andExpect(status().isOk)
        assertThat(jdbc.queryForObject("SELECT token_version FROM users WHERE username = 'sv01'", Long::class.java)).isEqualTo(before)
        assertThat(jdbc.queryForObject("SELECT version FROM users WHERE username = 'sv01'", Long::class.java)).describedAs("version (khóa lạc quan) vẫn tăng").isGreaterThan(0)
    }

    @Test
    fun `nguoi dung doi mat khau thi token cu bi 401, token moi tu phan hoi dung duoc`() {
        createUser("sv01", Role.STUDENT, "TR4")
        val oldToken = login("sv01")

        val reply = post(
            "/api/auth/change-password", mapOf("currentPassword" to PASSWORD, "newPassword" to "MatKhauMoi-456"), oldToken,
        ).andExpect(status().isOk)
        val newToken = json<String>(reply, "$.accessToken")

        get("/api/me", oldToken).expectRevoked()
        get("/api/me", newToken).andExpect(status().isOk)
    }

    @Test
    fun `dang nhap sau do khong lam token dang dung bi thu hoi (dang nhap khong tang version)`() {
        createUser("sv01", Role.STUDENT, "TR5")
        val first = login("sv01")
        val second = login("sv01")
        get("/api/me", first).andExpect(status().isOk)
        get("/api/me", second).andExpect(status().isOk)
    }

    @Test
    fun `token khong co claim tv (token cu truoc V7) bi tu choi`() {
        val user = createUser("sv01", Role.STUDENT, "TR6")
        val now = clock.instant()
        val claims = JwtClaimsSet.builder()
            .issuer(props.jwt.issuer).subject(user.id.toString()).issuedAt(now).expiresAt(now.plus(props.jwt.accessTtl))
            .id(UUID.randomUUID().toString()).claim("role", "STUDENT").claim("usr", "sv01").claim("mcp", false)
            .build()
        val legacy = jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).tokenValue

        get("/api/me", legacy).expectRevoked()
    }

    @Test
    fun `token khop phien ban nhung nguoi dung da bi xoa khoi he thong thi bi tu choi`() {
        val user = createUser("sv01", Role.STUDENT, "TR7")
        val token = login("sv01")
        jdbc.update("DELETE FROM users WHERE id = ?", user.id)
        get("/api/me", token).expectRevoked()
    }

    @Test
    fun `refresh token cua tai khoan bi vo hieu hoa hoac doi mat khau da bi thu hoi san (khong cap lai token)`() {
        val sv = createUser("sv01", Role.STUDENT, "TR8")
        createUser("admin", Role.ADMIN)
        val adminToken = login("admin")
        val refresh = json<String>(post("/api/auth/login", mapOf("username" to "sv01", "password" to PASSWORD)).andExpect(status().isOk), "$.refreshToken")

        put("/api/admin/users/${sv.id}/enabled", mapOf("enabled" to false), adminToken).andExpect(status().isOk)
        post("/api/auth/refresh", mapOf("refreshToken" to refresh)).andExpect(status().isUnauthorized)

        put("/api/admin/users/${sv.id}/enabled", mapOf("enabled" to true), adminToken).andExpect(status().isOk)
        val refresh2 = json<String>(post("/api/auth/login", mapOf("username" to "sv01", "password" to PASSWORD)).andExpect(status().isOk), "$.refreshToken")
        val temporary = json<String>(post("/api/admin/users/${sv.id}/reset-password", token = adminToken).andExpect(status().isOk), "$.temporaryPassword")
        assertThat(temporary).isNotBlank()
        post("/api/auth/refresh", mapOf("refreshToken" to refresh2)).andExpect(status().isUnauthorized)
    }

    @Test
    fun `token thu hoi nhan 401 chu khong phai 403 PASSWORD_CHANGE_REQUIRED (thu hoi dung truoc bo loc buoc doi mat khau)`() {
        val sv = createUser("sv01", Role.STUDENT, "TR9", mustChangePassword = true)
        createUser("admin", Role.ADMIN)
        val adminToken = login("admin")
        val token = login("sv01")
        get("/api/classes", token).andExpect(status().isForbidden)

        put("/api/admin/users/${sv.id}/enabled", mapOf("enabled" to false), adminToken).andExpect(status().isOk)
        get("/api/classes", token).expectRevoked()
    }
}
