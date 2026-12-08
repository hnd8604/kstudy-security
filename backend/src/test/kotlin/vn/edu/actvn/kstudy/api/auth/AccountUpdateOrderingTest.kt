package vn.edu.actvn.kstudy.api.auth

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doAnswer
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.crypto.CryptoService
import vn.edu.actvn.kstudy.api.user.Role
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// T4, phần bổ sung của bước 9 (AccountUpdateRaceTest đã có bốn kịch bản chính). Ở đây:
//  - hướng còn thiếu: admin đặt lại mật khẩu XEN GIỮA cập nhật hồ sơ của sinh viên (thao tác của admin thắng, hồ sơ nhận 409);
//  - khóa lạc quan KHÔNG gây 409 giả: chuỗi thao tác tuần tự của admin và sinh viên (xong hẳn thao tác này mới tới thao tác kia) luôn thành công;
//  - @DynamicUpdate: bộ đếm đăng nhập sai tăng bằng UPDATE gốc (không tăng version) xen vào lúc cập nhật hồ sơ đang chạy thì KHÔNG bị ghi đè về giá trị cũ;
//  - điều kiện `enabled = TRUE` của changePasswordIfUnchanged: tài khoản bị tắt bằng đường KHÔNG tăng version (SQL trực tiếp) vẫn không đổi được mật khẩu;
//  - thân lỗi 409 UPDATE_CONFLICT đúng hợp đồng (mã + thông báo tiếng Việt, không lộ ngoại lệ Hibernate/JPA).
class AccountUpdateOrderingTest : IntegrationTest() {
    @MockitoSpyBean lateinit var encoder: PasswordEncoder
    @MockitoSpyBean lateinit var crypto: CryptoService

    private val newPassword = "MatKhauMoi-456"

    private class Gate {
        val started = CountDownLatch(1)
        val proceed = CountDownLatch(1)
    }

    private fun row(username: String = "sv01") = jdbc.queryForMap(
        "SELECT id, password_hash, must_change_password, enabled, full_name, failed_attempts, version FROM users WHERE username = ?", username,
    )

    private fun interleave(gate: Gate, first: () -> Int, second: () -> Unit): Int {
        val pool = Executors.newSingleThreadExecutor()
        try {
            val running = pool.submit<Int> { first() }
            assertThat(gate.started.await(30, TimeUnit.SECONDS)).describedAs("lượt đầu phải tới điểm giữ").isTrue()
            second()
            gate.proceed.countDown()
            return running.get(60, TimeUnit.SECONDS)
        } finally {
            gate.proceed.countDown()
            pool.shutdownNow()
        }
    }

    private fun holdOnPasswordCheck(gate: Gate) {
        doAnswer { invocation ->
            if (invocation.getArgument<CharSequence>(0).toString() == PASSWORD) {
                gate.started.countDown()
                gate.proceed.await(60, TimeUnit.SECONDS)
            }
            invocation.callRealMethod()
        }.`when`(encoder).matches(ArgumentMatchers.any(CharSequence::class.java), ArgumentMatchers.anyString())
    }

    private fun holdOnProfileEmail(gate: Gate) {
        doAnswer { invocation ->
            if (invocation.getArgument<String>(0) == "moi@example.com") {
                gate.started.countDown()
                gate.proceed.await(60, TimeUnit.SECONDS)
            }
            invocation.callRealMethod()
        }.`when`(crypto).blindIndex(ArgumentMatchers.anyString())
    }

    private fun updateProfile(token: String) =
        put("/api/me", mapOf("fullName" to "Tên Mới", "email" to "moi@example.com"), token).andReturn().response

    private fun changePassword(token: String, current: String = PASSWORD, new: String = newPassword) =
        post("/api/auth/change-password", mapOf("currentPassword" to current, "newPassword" to new), token).andReturn().response

    @Test
    fun `admin dat lai mat khau trong luc sinh vien cap nhat ho so - mat khau tam cua admin con nguyen, ho so nhan 409`() {
        val user = createUser("sv01", Role.STUDENT, "AT1")
        createUser("admin", Role.ADMIN)
        val svToken = login("sv01")
        val adminToken = login("admin")
        val before = row()
        val gate = Gate()
        holdOnProfileEmail(gate)
        var temporary = ""

        val statusCode = interleave(gate, { updateProfile(svToken).status }) {
            temporary = json(post("/api/admin/users/${user.id}/reset-password", token = adminToken).andExpect(status().isOk), "$.temporaryPassword")
        }

        assertThat(statusCode).describedAs("hồ sơ ghi sau trên dữ liệu đã cũ: phải bị từ chối").isEqualTo(409)
        val after = row()
        assertThat(after["full_name"]).describedAs("hồ sơ không được ghi").isEqualTo(before["full_name"])
        assertThat(after["must_change_password"]).describedAs("trạng thái do admin đặt còn nguyên").isEqualTo(true)
        assertThat(after["password_hash"]).isNotEqualTo(before["password_hash"])
        post("/api/auth/login", mapOf("username" to "sv01", "password" to temporary)).andExpect(status().isOk)
    }

    @Test
    fun `admin sua hai lan lien tiep va xen ke voi sinh vien (moi thao tac xong hang) khong bi 409 gia`() {
        val user = createUser("sv01", Role.STUDENT, "AT1")
        createUser("admin", Role.ADMIN)
        val svToken = login("sv01")
        val adminToken = login("admin")
        val enabledUrl = "/api/admin/users/${user.id}/enabled"

        // Admin hai lần liên tiếp, cùng một thao tác rồi thao tác khác
        put(enabledUrl, mapOf("enabled" to false), adminToken).andExpect(status().isOk)
        put(enabledUrl, mapOf("enabled" to false), adminToken).andExpect(status().isOk)
        put(enabledUrl, mapOf("enabled" to true), adminToken).andExpect(status().isOk)
        put(enabledUrl, mapOf("enabled" to true), adminToken).andExpect(status().isOk)

        // Xen kẽ tuần tự: sinh viên, admin, sinh viên. V7: access token CŨ bị thu hồi ngay khi admin tắt tài khoản (kể cả bật lại sau đó), nên sinh viên đăng nhập lại sau mỗi lượt của admin
        assertThat(updateProfile(svToken).status).describedAs("token cũ bị thu hồi sau khi admin tắt/bật tài khoản").isEqualTo(401)
        val svTokenA = login("sv01")
        assertThat(updateProfile(svTokenA).status).describedAs("hồ sơ sau khi admin bật lại").isEqualTo(200)
        put(enabledUrl, mapOf("enabled" to false), adminToken).andExpect(status().isOk)
        put(enabledUrl, mapOf("enabled" to true), adminToken).andExpect(status().isOk)
        val svTokenB = login("sv01")
        val changed = changePassword(svTokenB)
        assertThat(changed.status).describedAs("đổi mật khẩu sau các thao tác của admin").isEqualTo(200)
        // Đổi mật khẩu thu hồi token cũ (svTokenB) và trả cặp token mới
        assertThat(updateProfile(svTokenB).status).describedAs("token cũ sau khi đổi mật khẩu").isEqualTo(401)
        val svTokenC = JsonPath.read<String>(changed.getContentAsString(Charsets.UTF_8), "$.accessToken")
        put("/api/me", mapOf("fullName" to "Tên Lần Hai", "email" to "hai@example.com"), svTokenC).andExpect(status().isOk)

        // Hai lần đặt lại mật khẩu liên tiếp, rồi sinh viên đăng nhập bằng mật khẩu tạm của lần SAU và đổi mật khẩu
        post("/api/admin/users/${user.id}/reset-password", token = adminToken).andExpect(status().isOk)
        val second = json<String>(post("/api/admin/users/${user.id}/reset-password", token = adminToken).andExpect(status().isOk), "$.temporaryPassword")
        val svToken2 = login("sv01", second)
        assertThat(changePassword(svToken2, current = second, new = "MatKhauCuoi-789").status).isEqualTo(200)
        login("sv01", "MatKhauCuoi-789")
        assertThat(auditActions()).contains("PASSWORD_RESET", "PASSWORD_CHANGED", "USER_STATUS_CHANGED", "PROFILE_UPDATED")
    }

    @Test
    fun `DynamicUpdate - dang nhap sai (UPDATE goc khong tang version) xen vao luc cap nhat ho so thi bo dem khong bi ghi de ve cu`() {
        createUser("sv01", Role.STUDENT, "AT1")
        val svToken = login("sv01")
        val gate = Gate()
        holdOnProfileEmail(gate)

        val statusCode = interleave(gate, { updateProfile(svToken).status }) {
            post("/api/auth/login", mapOf("username" to "sv01", "password" to "SaiMatKhau-000")).andExpect(status().isUnauthorized)
            assertThat(row()["failed_attempts"]).describedAs("lần sai đã được ghi trước khi hồ sơ commit").isEqualTo(1)
        }

        assertThat(statusCode).describedAs("bộ đếm không đổi version nên cập nhật hồ sơ không xung đột").isEqualTo(200)
        assertThat(row()["failed_attempts"]).describedAs("cập nhật hồ sơ chỉ được ghi cột hồ sơ, không được đặt lại bộ đếm sai về 0").isEqualTo(1)
        assertThat(row()["full_name"]).isEqualTo("Tên Mới")
    }

    @Test
    fun `tai khoan bi tat bang duong khong tang version (SQL truc tiep) thi doi mat khau van bi tu choi 409, khong cap token`() {
        val user = createUser("sv01", Role.STUDENT, "AT1")
        val svToken = login("sv01")
        val before = row()
        val gate = Gate()
        holdOnPasswordCheck(gate)

        val statusCode = interleave(gate, { changePassword(svToken).status }) {
            assertThat(jdbc.update("UPDATE users SET enabled = FALSE WHERE id = ?", user.id)).isEqualTo(1)
        }

        assertThat(row()["version"]).describedAs("tắt bằng SQL không tăng version: chỉ điều kiện enabled = TRUE mới chặn được").isEqualTo(before["version"])
        assertThat(statusCode).isEqualTo(409)
        assertThat(row()["password_hash"]).isEqualTo(before["password_hash"])
        assertThat(auditActions()).doesNotContain("PASSWORD_CHANGED")
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id = ? AND revoked_at IS NULL", Long::class.java, user.id)).isEqualTo(1L) // chỉ token lúc đăng nhập
    }

    @Test
    fun `than 409 UPDATE_CONFLICT dung hop dong, ca o phia sinh vien lan phia admin, khong lo ngoai le`() {
        val user = createUser("sv01", Role.STUDENT, "AT1")
        createUser("admin", Role.ADMIN)
        val svToken = login("sv01")
        val adminToken = login("admin")
        val gate = Gate()
        holdOnPasswordCheck(gate)

        var studentBody = ""
        val statusCode = interleave(gate, { changePassword(svToken).also { studentBody = it.getContentAsString(Charsets.UTF_8) }.status }) {
            put("/api/admin/users/${user.id}/enabled", mapOf("enabled" to false), adminToken).andExpect(status().isOk)
        }
        assertThat(statusCode).isEqualTo(409)
        assertConflictBody(studentBody)
    }

    private fun assertConflictBody(body: String) {
        val parsed = JsonPath.read<Map<String, Any?>>(body, "$")
        // ErrorBody có thêm "fields" (null khi không phải lỗi kiểm tra dữ liệu): chỉ chấp nhận ba khóa này
        assertThat(parsed.keys).describedAs(body).isSubsetOf("code", "message", "fields").contains("code", "message")
        assertThat(parsed["fields"]).isNull()
        assertThat(parsed["code"]).isEqualTo("UPDATE_CONFLICT")
        assertThat(parsed["message"] as String).containsPattern("[ảạấầẩẫậắằẳẵặẻẽẹếềểễệỉịỏọốồổỗộớờởỡợủụứừửữựỷỵđ]|tải lại")
        assertThat(body).doesNotContain("Exception", "Optimistic", "hibernate", "org.", "jakarta", "version", "users")
    }

    // U5 (bước 10): admin không còn là bên thua (409) khi người dùng ghi xen vào; thân 409 vẫn là hợp đồng cho BÊN GHI BẰNG ENTITY (đổi mật khẩu/hồ sơ). Hai nửa kiểm:
    //  - admin bị giữ ở bcrypt, sinh viên cập nhật hồ sơ xong hẳn: admin 200 (xem thêm AdminOperationPriorityTest);
    //  - sinh viên bị giữ giữa đọc và ghi hồ sơ, admin đặt lại mật khẩu xong: sinh viên nhận 409 đúng hợp đồng.
    @Test
    fun `admin thang khi sinh vien ghi xen vao, va than 409 cua sinh vien dung hop dong`() {
        val user = createUser("sv01", Role.STUDENT, "AT1")
        createUser("admin", Role.ADMIN)
        val svToken = login("sv01")
        val adminToken = login("admin")

        val adminGate = Gate()
        val firstCall = java.util.concurrent.atomic.AtomicBoolean(true)
        doAnswer { invocation ->
            if (firstCall.compareAndSet(true, false)) {
                adminGate.started.countDown()
                adminGate.proceed.await(60, TimeUnit.SECONDS)
            }
            invocation.callRealMethod()
        }.`when`(encoder).encode(ArgumentMatchers.any(CharSequence::class.java))
        val adminStatus = interleave(adminGate, {
            post("/api/admin/users/${user.id}/reset-password", token = adminToken).andReturn().response.status
        }) {
            // Sinh viên cập nhật hồ sơ xong hẳn (commit, version tăng) trong lúc admin bị giữ ở bcrypt
            assertThat(updateProfileNoHold(svToken)).isEqualTo(200)
        }
        assertThat(adminStatus).describedAs("admin ghi sau nhưng không kiểm version: phải thành công").isEqualTo(200)
        assertThat(row()["must_change_password"]).isEqualTo(true)
        assertThat(row()["full_name"]).isEqualTo("Tên Mới")

        // Chiều ngược lại: sinh viên bị giữ giữa đọc và ghi, admin xong hẳn thao tác => sinh viên nhận 409 với thân đúng hợp đồng.
        // V7: token cũ đã bị thu hồi bởi lần đặt lại mật khẩu ở trên, nên đặt lại thêm một lần để có mật khẩu tạm, đăng nhập rồi ĐỔI mật khẩu tạm (W4: còn mật khẩu tạm
        // thì không được PUT /api/me) và dùng token mới trong phản hồi change-password
        val temporary = json<String>(post("/api/admin/users/${user.id}/reset-password", token = adminToken).andExpect(status().isOk), "$.temporaryPassword")
        val temporaryToken = login("sv01", temporary)
        val svTokenNow = json<String>(
            post("/api/auth/change-password", mapOf("currentPassword" to temporary, "newPassword" to "MatKhauMoi-Tot-123"), temporaryToken).andExpect(status().isOk),
            "$.accessToken",
        )
        val gate = Gate()
        holdOnProfileEmail(gate)
        var studentBody = ""
        val studentStatus = interleave(gate, {
            updateProfile(svTokenNow).also { studentBody = it.getContentAsString(Charsets.UTF_8) }.status
        }) {
            post("/api/admin/users/${user.id}/reset-password", token = adminToken).andExpect(status().isOk)
        }
        assertThat(studentStatus).isEqualTo(409)
        assertConflictBody(studentBody)
    }

    private fun updateProfileNoHold(token: String) =
        put("/api/me", mapOf("fullName" to "Tên Mới", "email" to "khac@example.com"), token).andReturn().response.status
}
