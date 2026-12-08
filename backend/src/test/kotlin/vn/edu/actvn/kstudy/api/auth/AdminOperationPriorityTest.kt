package vn.edu.actvn.kstudy.api.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doAnswer
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.user.Role
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

// U5 (bước 10): thao tác của ADMIN (đặt lại mật khẩu, bật/tắt tài khoản) không được "thua" vì khóa lạc quan theo version. Trước đây resetPassword đọc entity, chạy bcrypt
// TRONG transaction (cả phần tư giây) rồi mới ghi với "WHERE version = <đã đọc>": một sinh viên spam PUT /api/me (mỗi lần tăng version) làm admin gần như luôn nhận 409.
// Và vì @DynamicUpdate chỉ ghi cột ĐỔI so với bản đã đọc, failed_attempts/locked_until không được ghi nếu entity đọc lúc 0/null: tài khoản bị khóa (hoặc bộ đếm tăng)
// TRONG lúc bcrypt chạy vẫn bị khóa sau khi admin "đặt lại". Sau khi sửa: bcrypt chạy trước transaction, UPDATE có điều kiện chỉ theo id (không kiểm version, có tăng
// version) và gán tường minh mọi cột. Sinh viên (bên ghi bằng entity) mới là bên nhận 409 khi bị admin xen vào, như đã quy định ở T4.
class AdminOperationPriorityTest : IntegrationTest() {
    @MockitoSpyBean lateinit var encoder: PasswordEncoder

    private class Gate {
        val started = CountDownLatch(1)
        val proceed = CountDownLatch(1)
    }

    // Giữ cứng lượt đặt lại mật khẩu của admin ở bước bcrypt (PasswordEncoder.encode chỉ được gọi ở đường này trong các test dưới đây)
    private fun holdAdminOnEncode(gate: Gate) {
        val first = AtomicBoolean(true)
        doAnswer { invocation ->
            if (first.compareAndSet(true, false)) {
                gate.started.countDown()
                gate.proceed.await(60, TimeUnit.SECONDS)
            }
            invocation.callRealMethod()
        }.`when`(encoder).encode(ArgumentMatchers.any(CharSequence::class.java))
    }

    private fun <T> interleave(gate: Gate, first: () -> T, second: () -> Unit): T {
        val pool = Executors.newSingleThreadExecutor()
        try {
            val running = pool.submit<T> { first() }
            assertThat(gate.started.await(30, TimeUnit.SECONDS)).describedAs("lượt của admin phải tới điểm giữ").isTrue()
            second()
            gate.proceed.countDown()
            return running.get(60, TimeUnit.SECONDS)
        } finally {
            gate.proceed.countDown()
            pool.shutdownNow()
        }
    }

    private fun row(username: String = "sv01") = jdbc.queryForMap(
        "SELECT id, password_hash, must_change_password, enabled, full_name, failed_attempts, locked_until, version FROM users WHERE username = ?", username,
    )

    private fun updateProfile(token: String, name: String = "Tên Mới", email: String = "moi@example.com") =
        put("/api/me", mapOf("fullName" to name, "email" to email), token).andReturn().response.status

    @Test
    fun `sinh vien cap nhat ho so xong hang trong luc admin dang bam bcrypt thi admin van thanh cong, mat khau tam co hieu luc, ho so sau do khong dao nguoc`() {
        val user = createUser("sv01", Role.STUDENT, "AT1")
        createUser("admin", Role.ADMIN)
        val svToken = login("sv01")
        val adminToken = login("admin")
        val before = row()
        val gate = Gate()
        holdAdminOnEncode(gate)

        val reply = interleave(gate, { post("/api/admin/users/${user.id}/reset-password", token = adminToken).andReturn().response }) {
            // Sinh viên sửa hồ sơ xong hẳn (commit, version tăng) trong lúc admin bị giữ
            assertThat(updateProfile(svToken)).isEqualTo(200)
        }

        assertThat(reply.status).describedAs("admin KHÔNG được thua vì version: ${reply.getContentAsString(Charsets.UTF_8)}").isEqualTo(200)
        val temporary = com.jayway.jsonpath.JsonPath.read<String>(reply.getContentAsString(Charsets.UTF_8), "$.temporaryPassword")
        val after = row()
        assertThat(after["password_hash"]).isNotEqualTo(before["password_hash"])
        assertThat(after["must_change_password"]).isEqualTo(true)
        assertThat(after["full_name"]).describedAs("hồ sơ sinh viên vừa sửa không bị mất").isEqualTo("Tên Mới")
        val svTokenAfterReset = login("sv01", temporary)

        // Sinh viên cố cập nhật hồ sơ SAU đó: token cũ đã bị thu hồi (V7); token cấp sau lần đăng nhập bằng mật khẩu tạm mang cờ phải đổi mật khẩu nên
        // PUT /api/me bị chặn 403 (W4). Dù thế nào, mật khẩu tạm của admin không bị đảo ngược và hồ sơ giữ nguyên.
        val hashAfterAdmin = row()["password_hash"]
        assertThat(updateProfile(svToken, "Tên Lần Hai", "hai@example.com")).describedAs("token cũ bị thu hồi").isEqualTo(401)
        assertThat(updateProfile(svTokenAfterReset, "Tên Lần Hai", "hai@example.com")).describedAs("mật khẩu tạm chỉ được đọc hồ sơ").isEqualTo(403)
        assertThat(row()["full_name"]).isEqualTo("Tên Mới")
        assertThat(row()["password_hash"]).describedAs("cập nhật hồ sơ không đảo ngược thao tác của admin").isEqualTo(hashAfterAdmin)
        assertThat(row()["must_change_password"]).isEqualTo(true)
        post("/api/auth/login", mapOf("username" to "sv01", "password" to temporary)).andExpect(status().isOk)
        assertThat(auditActions()).contains("PASSWORD_RESET")
    }

    @Test
    fun `tai khoan bi khoa trong luc admin dang bam bcrypt van duoc mo khoa khi dat lai mat khau (cot khoa duoc ghi tuong minh)`() {
        val user = createUser("sv01", Role.STUDENT, "AT1")
        createUser("admin", Role.ADMIN)
        val adminToken = login("admin")
        val gate = Gate()
        holdAdminOnEncode(gate)

        val reply = interleave(gate, { post("/api/admin/users/${user.id}/reset-password", token = adminToken).andReturn().response }) {
            // Trong lúc admin còn đang bcrypt: 5 lần sai làm tài khoản bị KHÓA (UPDATE gốc, không tăng version nên admin không bị xung đột phiên bản)
            repeat(5) { post("/api/auth/login", mapOf("username" to "sv01", "password" to "SaiMatKhau-000")).andExpect(status().isUnauthorized) }
            assertThat(row()["locked_until"]).describedAs("tài khoản đã bị khóa trước khi admin ghi").isNotNull()
        }

        assertThat(reply.status).describedAs(reply.getContentAsString(Charsets.UTF_8)).isEqualTo(200)
        val temporary = com.jayway.jsonpath.JsonPath.read<String>(reply.getContentAsString(Charsets.UTF_8), "$.temporaryPassword")
        val after = row()
        assertThat(after["locked_until"]).describedAs("đặt lại mật khẩu phải mở khóa dù khóa xảy ra SAU lúc admin đọc").isNull()
        assertThat(after["failed_attempts"]).isEqualTo(0)
        post("/api/auth/login", mapOf("username" to "sv01", "password" to temporary)).andExpect(status().isOk)
    }

    @Test
    fun `bo dem dang nhap sai tang trong luc admin dang bam bcrypt thi sau khi dat lai ve 0`() {
        val user = createUser("sv01", Role.STUDENT, "AT1")
        createUser("admin", Role.ADMIN)
        val adminToken = login("admin")
        val gate = Gate()
        holdAdminOnEncode(gate)

        val status = interleave(gate, { post("/api/admin/users/${user.id}/reset-password", token = adminToken).andReturn().response.status }) {
            repeat(3) { post("/api/auth/login", mapOf("username" to "sv01", "password" to "SaiMatKhau-000")).andExpect(status().isUnauthorized) }
            assertThat(row()["failed_attempts"]).isEqualTo(3)
        }

        assertThat(status).isEqualTo(200)
        assertThat(row()["failed_attempts"]).describedAs("bộ đếm sai phải được đặt lại về 0 dù tăng SAU lúc admin đọc").isEqualTo(0)
    }

    @Test
    fun `admin bat tat tai khoan trong luc sinh vien spam cap nhat ho so thi moi lan deu 200`() {
        val user = createUser("sv01", Role.STUDENT, "AT1")
        createUser("admin", Role.ADMIN)
        val svToken = login("sv01")
        val adminToken = login("admin")
        val stop = AtomicBoolean(false)
        val spamCount = AtomicInteger()
        val pool = Executors.newFixedThreadPool(4)
        try {
            repeat(4) { n ->
                pool.submit {
                    var i = 0
                    while (!stop.get()) {
                        // 200 hoặc 409 (bị admin xen vào) đều hợp lệ với sinh viên; điều cần kiểm là phía admin
                        updateProfile(svToken, "Tên $n-$i", "spam$n-$i@example.com")
                        spamCount.incrementAndGet()
                        i++
                    }
                }
            }
            val statuses = (1..16).map { round ->
                put("/api/admin/users/${user.id}/enabled", mapOf("enabled" to (round % 2 == 0)), adminToken).andReturn().response.status
            }
            assertThat(statuses).describedAs("admin phải luôn thành công (spam sinh viên: ${spamCount.get()} lượt)").containsOnly(200)
        } finally {
            stop.set(true)
            pool.shutdown()
            pool.awaitTermination(30, TimeUnit.SECONDS)
        }
        assertThat(row()["enabled"]).isEqualTo(true) // vòng cuối (16) bật lại
    }

    @Test
    fun `admin dat lai mat khau nhieu lan trong luc sinh vien spam cap nhat ho so thi moi lan deu 200 va mat khau moi nhat co hieu luc`() {
        val user = createUser("sv01", Role.STUDENT, "AT1")
        createUser("admin", Role.ADMIN)
        val svToken = login("sv01")
        val adminToken = login("admin")
        val stop = AtomicBoolean(false)
        val pool = Executors.newFixedThreadPool(4)
        var last = ""
        try {
            repeat(4) { n ->
                pool.submit {
                    var i = 0
                    while (!stop.get()) {
                        updateProfile(svToken, "Tên $n-$i", "spam$n-$i@example.com")
                        i++
                    }
                }
            }
            repeat(6) {
                val r = post("/api/admin/users/${user.id}/reset-password", token = adminToken).andReturn().response
                assertThat(r.status).describedAs("lần $it: ${r.getContentAsString(Charsets.UTF_8)}").isEqualTo(200)
                last = com.jayway.jsonpath.JsonPath.read(r.getContentAsString(Charsets.UTF_8), "$.temporaryPassword")
            }
        } finally {
            stop.set(true)
            pool.shutdown()
            pool.awaitTermination(30, TimeUnit.SECONDS)
        }
        post("/api/auth/login", mapOf("username" to "sv01", "password" to last)).andExpect(status().isOk)
    }

    @Test
    fun `dat lai mat khau cho id khong ton tai tra 404 va khong chay bcrypt`() {
        createUser("admin", Role.ADMIN)
        val adminToken = login("admin")
        post("/api/admin/users/99999/reset-password", token = adminToken).andExpect(status().isNotFound)
        put("/api/admin/users/99999/enabled", mapOf("enabled" to false), adminToken).andExpect(status().isNotFound)
        org.mockito.Mockito.verify(encoder, org.mockito.Mockito.never()).encode(ArgumentMatchers.any(CharSequence::class.java))
    }
}
