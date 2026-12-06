package vn.edu.actvn.kstudy.api.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doAnswer
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.crypto.CryptoService
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.user.Role
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// T4 (Medium): S4 còn đường khác. changePassword / updateProfile / resetPassword / setEnabled từng ghi đè CẢ DÒNG users từ entity đã đọc từ trước, nên một thao tác
// của admin (vô hiệu hóa, đặt lại mật khẩu) chen vào giữa bị ĐẢO NGƯỢC khi lượt kia ghi, và changePassword còn cấp token mới cho tài khoản vừa bị vô hiệu hóa.
// Ở đây thao tác xen kẽ được dựng TẤT ĐỊNH (giống LoginOverwriteRaceTest): lượt đầu bị giữ cứng bằng spy ở một bước nằm giữa "đọc" và "ghi", trong lúc đó thao tác kia
// chạy xong và commit qua chính endpoint thật (nên đi qua UserService, kể cả cột version), rồi mới thả lượt đầu.
//   Trước khi sửa: lượt đầu ghi đè cả dòng (enabled/password_hash bị đảo ngược), changePassword trả 200 và cấp token cho tài khoản đã bị khóa.
//   Sau khi sửa (@DynamicUpdate + @Version, V5): lượt đến sau gặp xung đột phiên bản, trả 409 UPDATE_CONFLICT, thao tác đã commit được giữ nguyên.
class AccountUpdateRaceTest : IntegrationTest() {
    @MockitoSpyBean lateinit var encoder: PasswordEncoder
    @MockitoSpyBean lateinit var crypto: CryptoService
    @MockitoSpyBean lateinit var tokenService: TokenService

    private val newPassword = "MatKhauMoi-456"

    private class Gate {
        val started = CountDownLatch(1)
        val proceed = CountDownLatch(1)
    }

    private fun userRow(username: String = "sv01") = jdbc.queryForMap(
        "SELECT id, password_hash, must_change_password, enabled, full_name FROM users WHERE username = ?", username,
    )

    private fun activeRefreshTokens(userId: Any) =
        jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id = ? AND revoked_at IS NULL", Long::class.java, userId)!!

    // Chạy `first` trên thread khác (bị giữ cứng ở `gate`), chạy `second` trên thread test sau khi `first` đã tới điểm giữ, rồi thả `first`. Trả về status của `first`.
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

    private fun changePassword(token: String) =
        post("/api/auth/change-password", mapOf("currentPassword" to PASSWORD, "newPassword" to newPassword), token).andReturn().response

    @Test
    fun `admin vo hieu hoa trong luc doi mat khau - tai khoan van bi khoa, khong duoc cap token moi, doi mat khau tra 409`() {
        val user = createUser("sv01", Role.STUDENT, "AT1")
        createUser("admin", Role.ADMIN)
        val svToken = login("sv01")
        val adminToken = login("admin")
        val oldHash = userRow()["password_hash"]
        val gate = Gate()
        holdOnPasswordCheck(gate)

        val statusCode = interleave(gate, { changePassword(svToken).status }) {
            put("/api/admin/users/${user.id}/enabled", mapOf("enabled" to false), adminToken).andReturn().response.also { assertThat(it.status).isEqualTo(200) }
        }

        val row = userRow()
        assertThat(row["enabled"]).describedAs("admin đã vô hiệu hóa: đổi mật khẩu không được bật lại").isEqualTo(false)
        assertThat(row["password_hash"]).describedAs("đổi mật khẩu bị từ chối thì mật khẩu cũ giữ nguyên").isEqualTo(oldHash)
        assertThat(activeRefreshTokens(user.id!!)).describedAs("không được cấp token mới cho tài khoản đã bị vô hiệu hóa (token cũ đã bị admin thu hồi)").isZero()
        assertThat(auditActions()).doesNotContain("PASSWORD_CHANGED")
        assertThat(statusCode).isEqualTo(409)
    }

    @Test
    fun `admin dat lai mat khau trong luc doi mat khau - mat khau tam cua admin con nguyen, doi mat khau tra 409`() {
        val user = createUser("sv01", Role.STUDENT, "AT1")
        createUser("admin", Role.ADMIN)
        val svToken = login("sv01")
        val adminToken = login("admin")
        val gate = Gate()
        holdOnPasswordCheck(gate)
        var temporary = ""

        val statusCode = interleave(gate, { changePassword(svToken).status }) {
            temporary = json(post("/api/admin/users/${user.id}/reset-password", token = adminToken).andExpect(status().isOk), "$.temporaryPassword")
        }

        assertThat(statusCode).isEqualTo(409)
        assertThat(userRow()["must_change_password"]).describedAs("trạng thái do admin đặt (bắt buộc đổi mật khẩu) còn nguyên").isEqualTo(true)
        // Mật khẩu của admin còn hiệu lực; mật khẩu mới mà người dùng định đặt thì KHÔNG
        post("/api/auth/login", mapOf("username" to "sv01", "password" to newPassword)).andExpect(status().isUnauthorized)
        post("/api/auth/login", mapOf("username" to "sv01", "password" to temporary)).andExpect(status().isOk)
        assertThat(auditActions()).doesNotContain("PASSWORD_CHANGED")
    }

    @Test
    fun `admin vo hieu hoa trong luc nguoi dung cap nhat ho so - tai khoan van bi khoa, ho so khong doi, tra 409`() {
        val user = createUser("sv01", Role.STUDENT, "AT1")
        createUser("admin", Role.ADMIN)
        val svToken = login("sv01")
        val adminToken = login("admin")
        val gate = Gate()
        // updateProfile đọc user, rồi tính blind index của email trước khi ghi: giữ cứng ở đó
        doAnswer { invocation ->
            if (invocation.getArgument<String>(0) == "moi@example.com") {
                gate.started.countDown()
                gate.proceed.await(60, TimeUnit.SECONDS)
            }
            invocation.callRealMethod()
        }.`when`(crypto).blindIndex(ArgumentMatchers.anyString())
        val before = userRow()

        val statusCode = interleave(gate, {
            put("/api/me", mapOf("fullName" to "Tên Mới", "email" to "moi@example.com"), svToken).andReturn().response.status
        }) {
            put("/api/admin/users/${user.id}/enabled", mapOf("enabled" to false), adminToken).andExpect(status().isOk)
        }

        val row = userRow()
        assertThat(row["enabled"]).describedAs("admin đã vô hiệu hóa: cập nhật hồ sơ không được bật lại").isEqualTo(false)
        assertThat(row["full_name"]).describedAs("cập nhật bị từ chối thì hồ sơ giữ nguyên").isEqualTo(before["full_name"])
        assertThat(row["password_hash"]).isEqualTo(before["password_hash"])
        assertThat(statusCode).isEqualTo(409)
    }

    // U5 (bước 10): trước đây admin là bên THUA ở kịch bản này (409). Nay UPDATE của admin không kiểm version, chạy ngay và giữ khóa dòng tới hết transaction của nó;
    // lượt đổi mật khẩu của người dùng (ghi có điều kiện version) chờ khóa rồi thấy version đã đổi và nhận 409. Thao tác của admin luôn còn nguyên.
    @Test
    fun `nguoi dung doi mat khau trong luc admin vo hieu hoa dang xu ly - admin thanh cong, doi mat khau cho khoa roi nhan 409, mat khau khong doi`() {
        val user = createUser("sv01", Role.STUDENT, "AT1")
        createUser("admin", Role.ADMIN)
        val svToken = login("sv01")
        val adminToken = login("admin")
        val hashBefore = userRow()["password_hash"]
        val gate = Gate()
        // Admin: đã UPDATE enabled=false (đang giữ khóa dòng), giữ cứng TRƯỚC khi thu hồi token
        val firstCall = java.util.concurrent.atomic.AtomicBoolean(true)
        doAnswer { invocation ->
            // Chỉ lượt gọi ĐẦU TIÊN (của admin) bị giữ
            if (invocation.getArgument<Long>(0) == user.id && firstCall.compareAndSet(true, false)) {
                gate.started.countDown()
                gate.proceed.await(60, TimeUnit.SECONDS)
            }
            invocation.callRealMethod()
        }.`when`(tokenService).revokeAll(ArgumentMatchers.anyLong())

        val userPool = Executors.newSingleThreadExecutor()
        val userCall: java.util.concurrent.Future<Int>
        val adminStatus: Int
        try {
            var pending: java.util.concurrent.Future<Int>? = null
            adminStatus = interleave(gate, { put("/api/admin/users/${user.id}/enabled", mapOf("enabled" to false), adminToken).andReturn().response.status }) {
                // Người dùng bắt đầu đổi mật khẩu khi admin còn giữ khóa dòng: lượt này chờ (không xong trước khi admin commit)
                pending = userPool.submit<Int> { changePassword(svToken).status }
            }
            userCall = pending!!
            val userStatus = userCall.get(60, TimeUnit.SECONDS)
            assertThat(userStatus).describedAs("đổi mật khẩu ghi sau thao tác của admin phải bị từ chối").isEqualTo(409)
        } finally {
            userPool.shutdownNow()
        }

        val row = userRow()
        assertThat(adminStatus).describedAs("admin KHÔNG được thua vì version").isEqualTo(200)
        assertThat(row["enabled"]).describedAs("tài khoản bị vô hiệu hóa, không bị đổi mật khẩu của người dùng ghi đè").isEqualTo(false)
        assertThat(row["password_hash"]).isEqualTo(hashBefore)
        assertThat(auditActions()).doesNotContain("PASSWORD_CHANGED")
        post("/api/auth/login", mapOf("username" to "sv01", "password" to PASSWORD)).andExpect(status().isUnauthorized)
    }
}

// bcrypt của changePassword PHẢI chạy ngoài transaction (giống login, S7): giữ connection DB suốt phần tư giây bcrypt thì pool nhỏ bị cạn. Pool CHỈ 1 connection:
// lượt đổi mật khẩu bị giữ cứng ở bcrypt; nếu nó đang giữ connection duy nhất thì truy vấn thứ hai không có connection và hết hạn chờ.
@TestPropertySource(properties = ["spring.datasource.hikari.maximum-pool-size=1", "spring.datasource.hikari.connection-timeout=3000"])
class ChangePasswordPoolTest : IntegrationTest() {
    @MockitoSpyBean lateinit var encoder: PasswordEncoder

    @Test
    fun `doi mat khau dang chay bcrypt khong giu connection database`() {
        createUser("sv01", Role.STUDENT, "AT1")
        val token = login("sv01")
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
            val running = pool.submit<Int> {
                post("/api/auth/change-password", mapOf("currentPassword" to PASSWORD, "newPassword" to "MatKhauMoi-456"), token).andReturn().response.status
            }
            assertThat(started.await(30, TimeUnit.SECONDS)).isTrue()
            val t0 = System.nanoTime()
            assertThat(jdbc.queryForObject("SELECT 1", Int::class.java)).describedAs("pool chỉ có 1 connection: nếu bcrypt đang giữ nó thì dòng này hết hạn chờ").isEqualTo(1)
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)).isLessThan(2500)
            proceed.countDown()
            assertThat(running.get(60, TimeUnit.SECONDS)).isEqualTo(200)
        } finally {
            proceed.countDown()
            pool.shutdownNow()
        }
    }
}
