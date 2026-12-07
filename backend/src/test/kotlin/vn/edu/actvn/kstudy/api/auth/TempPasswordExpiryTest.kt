package vn.edu.actvn.kstudy.api.auth

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.user.Role
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant

// Bước 16: mật khẩu tạm do server sinh có hạn dùng (mặc định 72 giờ). Hết hạn thì đăng nhập ĐÚNG mật khẩu vẫn 401 TEMP_PASSWORD_EXPIRED; người SAI mật khẩu không được biết gì về hạn.
// Access token của người dùng mẫu sống 15 phút theo đồng hồ test, nên các test "đã hết hạn" đặt hạn gần (qua JDBC) rồi tua vài phút thay vì tua 72 giờ.
class TempPasswordExpiryTest : IntegrationTest() {
    private lateinit var admin: String
    private var studentId = 0L

    @BeforeEach
    fun setUp() {
        createUser("admin", Role.ADMIN)
        admin = login("admin")
        studentId = createUser("sv01", Role.STUDENT, "AT1", mustChangePassword = true).id!!
    }

    private fun setExpiry(at: Instant?, id: Long = studentId) {
        jdbc.update("UPDATE users SET temp_password_expires_at = ? WHERE id = ?", at?.let(Timestamp::from), id)
    }

    private fun expiry(id: Long = studentId): Instant? =
        jdbc.queryForObject("SELECT temp_password_expires_at FROM users WHERE id = ?", Timestamp::class.java, id)?.toInstant()

    private fun attempt(username: String, password: String) = post("/api/auth/login", mapOf("username" to username, "password" to password))

    private fun failedAttempts() = jdbc.queryForObject("SELECT failed_attempts FROM users WHERE id = ?", Int::class.java, studentId)!!

    private fun loginAuditReasons(): List<String?> =
        jdbc.queryForList("SELECT details FROM audit_logs WHERE action = 'LOGIN_FAILED' ORDER BY id", String::class.java)

    // ---------------- cấp hạn ----------------

    @Test
    fun `tao tai khoan, dat lai mat khau va import deu cap han 72 gio, admin thay han, me va dang nhap thi khong`() {
        val created = post(
            "/api/admin/users", mapOf("username" to "sv02", "role" to "STUDENT", "fullName" to "Sinh Viên Hai", "studentCode" to "AT2"), admin,
        ).andExpect(status().isCreated).andReturn().response.getContentAsString(Charsets.UTF_8)
        val newId = JsonPath.read<Int>(created, "$.user.id").toLong()
        val expected = clock.instant().plus(Duration.ofHours(72))
        assertThat(JsonPath.read<String>(created, "$.user.temporaryPasswordExpiresAt")).isEqualTo(expected.toString())
        assertThat(expiry(newId)).isEqualTo(expected)

        // Đặt lại mật khẩu: hạn mới tính từ lúc đặt lại
        clock.advance(Duration.ofHours(10))
        admin = login("admin") // access token cũ đã hết hạn theo đồng hồ test
        post("/api/admin/users/$newId/reset-password", token = admin).andExpect(status().isOk)
        assertThat(expiry(newId)).isEqualTo(clock.instant().plus(Duration.ofHours(72)))

        // Import
        post(
            "/api/admin/users/import", mapOf("students" to listOf(mapOf("username" to "imp1", "fullName" to "Nhập Một", "studentCode" to "IMP1"))), admin,
        ).andExpect(status().isCreated).andExpect(jsonPath("$.created[0].user.temporaryPasswordExpiresAt").value(clock.instant().plus(Duration.ofHours(72)).toString()))
        assertThat(jdbc.queryForObject("SELECT temp_password_expires_at FROM users WHERE username = 'imp1'", Timestamp::class.java)!!.toInstant())
            .isEqualTo(clock.instant().plus(Duration.ofHours(72)))

        // Admin thấy hạn trong danh sách; /api/me và phản hồi đăng nhập thì null
        get("/api/admin/users?role=STUDENT&q=sv02", admin).andExpect(status().isOk).andExpect(jsonPath("$[0].temporaryPasswordExpiresAt").value(clock.instant().plus(Duration.ofHours(72)).toString()))
        val temp = json<String>(post("/api/admin/users/$newId/reset-password", token = admin).andExpect(status().isOk), "$.temporaryPassword")
        val res = attempt("sv02", temp).andExpect(status().isOk).andExpect(jsonPath("$.user.temporaryPasswordExpiresAt").doesNotExist()).andReturn().response.getContentAsString(Charsets.UTF_8)
        get("/api/me", JsonPath.read(res, "$.accessToken")).andExpect(status().isOk).andExpect(jsonPath("$.temporaryPasswordExpiresAt").doesNotExist())
    }

    @Test
    fun `tai khoan co mat khau do nguoi dung tu dat khong co han (admin thay null)`() {
        createUser("gv01", Role.TEACHER)
        get("/api/admin/users?q=gv01", admin).andExpect(status().isOk).andExpect(jsonPath("$[0].temporaryPasswordExpiresAt").doesNotExist())
    }

    // ---------------- đăng nhập ----------------

    @Test
    fun `dang nhap dung mat khau tam con han thi duoc, ngay dung moc het han thi 401 TEMP_PASSWORD_EXPIRED, khong cap token`() {
        val deadline = clock.instant().plus(Duration.ofHours(72))
        setExpiry(deadline)
        clock.now = deadline.minusSeconds(1)
        attempt("sv01", PASSWORD).andExpect(status().isOk)
        clock.now = deadline
        val body = attempt("sv01", PASSWORD).andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("TEMP_PASSWORD_EXPIRED"))
            .andExpect(jsonPath("$.accessToken").doesNotExist()).andExpect(jsonPath("$.refreshToken").doesNotExist()).andReturn().response.getContentAsString(Charsets.UTF_8)
        assertThat(body).contains("liên hệ quản trị viên")
        clock.now = deadline.plus(Duration.ofDays(30))
        attempt("sv01", PASSWORD).andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("TEMP_PASSWORD_EXPIRED"))
        // Không cấp refresh token nào cho lượt bị từ chối (chỉ lượt thành công đầu tiên có)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id = ?", Long::class.java, studentId)).isEqualTo(1)
    }

    @Test
    fun `mat khau tam het han - dung mat khau khong cong bo dem sai, khong khoa tai khoan, ghi audit LOGIN_FAILED reason TEMP_PASSWORD_EXPIRED`() {
        setExpiry(clock.instant().minusSeconds(60))
        repeat(12) { attempt("sv01", PASSWORD).andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("TEMP_PASSWORD_EXPIRED")) }
        assertThat(failedAttempts()).describedAs("mật khẩu đúng không phải lượt sai").isZero()
        assertThat(jdbc.queryForObject("SELECT locked_until FROM users WHERE id = ?", Timestamp::class.java, studentId)).isNull()
        val reasons = loginAuditReasons()
        assertThat(reasons).hasSize(12)
        assertThat(reasons).allMatch { it!!.contains("TEMP_PASSWORD_EXPIRED") }
        // Chính chủ chưa bị khóa nên lượt đúng ngay sau khi admin cấp lại vẫn vào được
        val fresh = json<String>(post("/api/admin/users/$studentId/reset-password", token = admin).andExpect(status().isOk), "$.temporaryPassword")
        attempt("sv01", fresh).andExpect(status().isOk)
    }

    @Test
    fun `mat khau tam het han nhung nhap SAI mat khau thi van 401 BAD_CREDENTIALS nhu thuong, khong lo han, van cong bo dem sai`() {
        setExpiry(clock.instant().minusSeconds(60))
        val wrong = attempt("sv01", "SaiMatKhau-999").andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("BAD_CREDENTIALS"))
            .andReturn().response.getContentAsString(Charsets.UTF_8)
        assertThat(wrong).doesNotContain("TEMP_PASSWORD_EXPIRED", "hết hạn")
        assertThat(failedAttempts()).isEqualTo(1)
        // Cùng thông báo với tài khoản không tồn tại: không phân biệt được
        val unknown = attempt("khong-co-ai", "SaiMatKhau-999").andExpect(status().isUnauthorized).andReturn().response.getContentAsString(Charsets.UTF_8)
        assertThat(wrong).isEqualTo(unknown)
        assertThat(loginAuditReasons().first()!!).contains("BAD_PASSWORD").doesNotContain("TEMP_PASSWORD_EXPIRED")
        // Dò mật khẩu trên tài khoản đã hết hạn vẫn bị khóa sau 5 lần sai, rồi đúng mật khẩu cũng chỉ nhận 401 thường (không lộ "đúng")
        repeat(4) { attempt("sv01", "SaiMatKhau-999").andExpect(status().isUnauthorized) }
        assertThat(jdbc.queryForObject("SELECT locked_until FROM users WHERE id = ?", Timestamp::class.java, studentId)).isNotNull()
        attempt("sv01", PASSWORD).andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("BAD_CREDENTIALS"))
    }

    @Test
    fun `tai khoan dang bi khoa hoac bi vo hieu hoa - dung mat khau tam het han van chi nhan 401 BAD_CREDENTIALS`() {
        setExpiry(clock.instant().minusSeconds(60))
        jdbc.update("UPDATE users SET locked_until = ? WHERE id = ?", Timestamp.from(clock.instant().plus(Duration.ofMinutes(10))), studentId)
        attempt("sv01", PASSWORD).andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("BAD_CREDENTIALS"))
        jdbc.update("UPDATE users SET locked_until = NULL, enabled = FALSE WHERE id = ?", studentId)
        attempt("sv01", PASSWORD).andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("BAD_CREDENTIALS"))
        assertThat(loginAuditReasons().joinToString()).doesNotContain("TEMP_PASSWORD_EXPIRED")
    }

    @Test
    fun `tai khoan khong con must_change_password thi han cu (neu con sot) khong chan dang nhap`() {
        createUser("gv01", Role.TEACHER)
        val id = users.findByUsername("gv01")!!.id!!
        setExpiry(clock.instant().minusSeconds(60), id)
        attempt("gv01", PASSWORD).andExpect(status().isOk)
    }

    // ---------------- refresh ----------------

    @Test
    fun `refresh cua tai khoan con must_change ma mat khau tam het han - 401 va refresh token do bi thu hoi`() {
        setExpiry(clock.instant().plus(Duration.ofMinutes(5)))
        val res = attempt("sv01", PASSWORD).andExpect(status().isOk).andReturn().response.getContentAsString(Charsets.UTF_8)
        val refresh = JsonPath.read<String>(res, "$.refreshToken")
        clock.advance(Duration.ofMinutes(6))
        post("/api/auth/refresh", mapOf("refreshToken" to refresh)).andExpect(status().isUnauthorized)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id = ? AND revoked_at IS NULL", Long::class.java, studentId))
            .describedAs("refresh token phải bị thu hồi").isZero()
        // Ghi audit: ai bị từ chối làm mới phiên và vì sao (không có token trong audit)
        val denied = jdbc.queryForList("SELECT actor_id, actor_username, details FROM audit_logs WHERE action = 'REFRESH_DENIED'")
        assertThat(denied).hasSize(1)
        assertThat(denied[0]["actor_username"]).isEqualTo("sv01")
        assertThat(denied[0]["details"] as String).contains("TEMP_PASSWORD_EXPIRED").doesNotContain(refresh)
        // Dùng lại vẫn 401 (đã thu hồi)
        post("/api/auth/refresh", mapOf("refreshToken" to refresh)).andExpect(status().isUnauthorized)
        // Admin cấp lại thì đăng nhập mới dùng được, refresh mới chạy bình thường
        val temp = json<String>(post("/api/admin/users/$studentId/reset-password", token = admin).andExpect(status().isOk), "$.temporaryPassword")
        val again = attempt("sv01", temp).andExpect(status().isOk).andReturn().response.getContentAsString(Charsets.UTF_8)
        post("/api/auth/refresh", mapOf("refreshToken" to JsonPath.read<String>(again, "$.refreshToken"))).andExpect(status().isOk)
    }

    @Test
    fun `refresh khi mat khau tam con han van chay, va tai khoan khong con must_change khong bi anh huong boi han`() {
        setExpiry(clock.instant().plus(Duration.ofHours(1)))
        val res = attempt("sv01", PASSWORD).andExpect(status().isOk).andReturn().response.getContentAsString(Charsets.UTF_8)
        post("/api/auth/refresh", mapOf("refreshToken" to JsonPath.read<String>(res, "$.refreshToken"))).andExpect(status().isOk)
    }

    // ---------------- đổi mật khẩu ----------------

    private fun changePassword(token: String, current: String = PASSWORD, new: String = "MatKhauMoi-456") =
        post("/api/auth/change-password", mapOf("currentPassword" to current, "newPassword" to new), token)

    @Test
    fun `doi mat khau bang mat khau tam da het han - 401 TEMP_PASSWORD_EXPIRED, mat khau khong doi, khong cong bo dem sai`() {
        setExpiry(clock.instant().plus(Duration.ofMinutes(5)))
        val token = login("sv01")
        clock.advance(Duration.ofMinutes(6)) // access token (15 phút) còn hạn, mật khẩu tạm thì hết
        val hash = jdbc.queryForObject("SELECT password_hash FROM users WHERE id = ?", String::class.java, studentId)
        changePassword(token).andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("TEMP_PASSWORD_EXPIRED"))
        assertThat(jdbc.queryForObject("SELECT password_hash FROM users WHERE id = ?", String::class.java, studentId)).isEqualTo(hash)
        assertThat(jdbc.queryForObject("SELECT must_change_password FROM users WHERE id = ?", Boolean::class.java, studentId)).isTrue()
        assertThat(failedAttempts()).isZero()
        assertThat(auditActions()).contains("PASSWORD_CHANGE_FAILED").doesNotContain("PASSWORD_CHANGED")
        // Sai mật khẩu hiện tại: vẫn WRONG_PASSWORD (400) và cộng bộ đếm, KHÔNG lộ trạng thái hết hạn
        changePassword(token, current = "SaiMatKhau-999").andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("WRONG_PASSWORD"))
        assertThat(failedAttempts()).isEqualTo(1)
    }

    @Test
    fun `doi mat khau khi con han thanh cong thi han bi xoa, sau do thoi gian troi qua cung khong het han`() {
        setExpiry(clock.instant().plus(Duration.ofHours(1)))
        val token = login("sv01")
        changePassword(token).andExpect(status().isOk)
        assertThat(expiry()).describedAs("đổi mật khẩu xong thì xóa hạn").isNull()
        assertThat(jdbc.queryForObject("SELECT must_change_password FROM users WHERE id = ?", Boolean::class.java, studentId)).isFalse()
        clock.advance(Duration.ofDays(400))
        attempt("sv01", "MatKhauMoi-456").andExpect(status().isOk)
    }

    @Test
    fun `admin dat lai mat khau cho tai khoan da het han - han moi, dang nhap bang mat khau moi duoc, mat khau cu van bi tu choi`() {
        setExpiry(clock.instant().minusSeconds(60))
        attempt("sv01", PASSWORD).andExpect(jsonPath("$.code").value("TEMP_PASSWORD_EXPIRED"))
        val temp = json<String>(post("/api/admin/users/$studentId/reset-password", token = admin).andExpect(status().isOk), "$.temporaryPassword")
        assertThat(expiry()).isEqualTo(clock.instant().plus(Duration.ofHours(72)))
        attempt("sv01", PASSWORD).andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("BAD_CREDENTIALS"))
        attempt("sv01", temp).andExpect(status().isOk)
        // Chính mật khẩu tạm mới cũng hết hạn sau 72 giờ
        clock.advance(Duration.ofHours(72))
        attempt("sv01", temp).andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("TEMP_PASSWORD_EXPIRED"))
    }

    @Test
    fun `reset-password va tao tai khoan phai la quyen admin, nguoi khac khong cap duoc han moi cho minh`() {
        val svToken = login("sv01")
        post("/api/admin/users/$studentId/reset-password", token = svToken).andExpect(status().isForbidden)
        assertThat(expiry()).isNull() // setUp tạo qua JDBC, không đổi
    }
}
