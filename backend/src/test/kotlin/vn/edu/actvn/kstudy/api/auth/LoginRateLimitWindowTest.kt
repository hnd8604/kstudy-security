package vn.edu.actvn.kstudy.api.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.context.TestPropertySource
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.user.Role
import java.time.Duration

// H1 (bổ sung cho LoginUsernameRateLimitTest): giới hạn đăng nhập theo tên đăng nhập chỉ chặn trong CỬA SỔ 1 PHÚT,
// không thể dùng để khóa người khác lâu hơn; tên đăng nhập kỳ quặc không làm lỗi 500.
// Ngưỡng 3 lần/phút/tên đăng nhập; giới hạn theo IP để rất cao (xem application-test.yml).
@TestPropertySource(properties = ["app.rate-limit.login-per-username-per-minute=3"])
class LoginRateLimitWindowTest : IntegrationTest() {

    private class Reply(val status: Int, val body: String)

    private fun login(username: String, password: String, ip: String): Reply {
        val r = postFrom("/api/auth/login", mapOf("username" to username, "password" to password), ip).andReturn().response
        return Reply(r.status, r.getContentAsString(Charsets.UTF_8))
    }

    // Bộ đếm nằm trong RAM, dùng chung cho cả lớp test, còn đồng hồ test được đặt lại về START (cùng một cửa sổ) trước mỗi test:
    // vì vậy mỗi test dùng tên đăng nhập RIÊNG, nếu không các test sẽ làm cạn bộ đếm của nhau.
    @Test
    fun `ke tan cong dap tan ca phut cung chi chan nan nhan trong phut do, sang cua so sau dang nhap dung duoc ngay`() {
        createUser("nan01", Role.STUDENT, "AT01")

        // Cửa sổ 1: 60 lần dò từ 60 IP khác nhau. 3 lần đầu qua giới hạn (401), phần còn lại bị chặn.
        val window1 = (1..60).map { login("nan01", "SaiMatKhau1", "198.51.100.$it") }
        assertThat(window1.take(3).map { it.status }).containsOnly(401)
        assertThat(window1.drop(3).map { it.status }).containsOnly(429)
        // Trong cùng cửa sổ, ngay cả mật khẩu đúng cũng bị chặn (đó là cái giá của giới hạn theo tên)
        assertThat(login("nan01", PASSWORD, "203.0.113.1").status).isEqualTo(429)
        // Request bị chặn không chạm vào tài khoản: chỉ 3 lần sai được tính, tài khoản chưa khóa
        val user = users.findByUsername("nan01")!!
        assertThat(user.failedAttempts).isEqualTo(3)
        assertThat(user.lockedUntil).isNull()

        // Sang cửa sổ kế tiếp (không cần chờ thêm): bộ đếm bắt đầu lại từ 0 dù cửa sổ trước bị dội 60 request
        clock.advance(Duration.ofSeconds(61))
        assertThat(login("nan01", PASSWORD, "203.0.113.2").status).isEqualTo(200)
        assertThat(users.findByUsername("nan01")!!.failedAttempts).isEqualTo(0)

        // Kẻ tấn công dội tiếp cửa sổ 2, nạn nhân bị chặn trong cửa sổ đó...
        repeat(10) { login("nan01", "SaiMatKhau1", "198.51.100.${100 + it}") }
        assertThat(login("nan01", PASSWORD, "203.0.113.3").status).isEqualTo(429)
        // ...nhưng chỉ trong cửa sổ đó: tới cửa sổ 3 lại vào được
        clock.advance(Duration.ofSeconds(61))
        assertThat(login("nan01", PASSWORD, "203.0.113.4").status).isEqualTo(200)
    }

    @Test
    fun `chan theo ten khong anh huong ten khac, ke ca ten gan giong (khac ky tu cuoi, khac dau cach giua)`() {
        createUser("ten01", Role.STUDENT, "AT1")
        createUser("ten010", Role.STUDENT, "AT2")
        createUser("ten1", Role.STUDENT, "AT3")
        repeat(6) { login("ten01", "SaiMatKhau1", "198.51.100.$it") }
        assertThat(login("ten01", PASSWORD, "198.51.100.50").status).isEqualTo(429)

        assertThat(login("ten010", PASSWORD, "198.51.100.50").status).isEqualTo(200)
        assertThat(login("ten1", PASSWORD, "198.51.100.50").status).isEqualTo(200)
        // Khoảng trắng GIỮA tên không bị coi là cùng khóa: đây là tên khác (không tồn tại), không bị 429 của sv01
        assertThat(login("ten 01", "SaiMatKhau1", "198.51.100.51").status).isEqualTo(401)
    }

    @Test
    fun `ten dang nhap la (rong, ky tu dieu khien, Unicode, SQL, qua dai) chi ra 400 hoac 401, khong 500, JSON dung dinh dang`() {
        createUser("bin01", Role.STUDENT, "AT1")
        val usernames = listOf(
            "", " ", "\t\n", "a\r\nX-Injected: 1", "bin01" + Char(0x200B), Char(0x202E) + "10nib", "ｂｉｎ０１", "İ".repeat(50), "😀".repeat(25),
            "'; DROP TABLE users; --", "bin01' OR '1'='1", "%00", "a".repeat(50), "a".repeat(51), "a".repeat(10_000),
        )
        usernames.forEachIndexed { i, name ->
            val r = login(name, "SaiMatKhau1", "198.51.100.${i + 1}")
            assertThat(r.status).describedAs("username#$i (${name.take(20).replace("\n", "\\n")}) -> ${r.status} ${r.body.take(120)}").isIn(400, 401)
            assertThat(r.body).describedAs("username#$i").contains("\"code\"").doesNotContain("Exception", "hibernate", "SELECT")
        }
        // Tên dài quá 50 ký tự bị chặn ở bước kiểm tra đầu vào (400), không bao giờ đi tới bộ đếm: khóa trong RAM luôn ngắn
        assertThat(login("a".repeat(10_000), "x", "198.51.100.200").status).isEqualTo(400)
        // Không request nào ở trên làm hỏng đăng nhập bình thường
        assertThat(login("bin01", PASSWORD, "198.51.100.201").status).isEqualTo(200)
        assertThat(count("SELECT count(*) FROM users")).isEqualTo(1)
    }

    // Trước đây: tên đăng nhập có ký tự NUL (gửi được qua JSON "\u0000") làm Postgres từ chối tham số truy vấn, lỗi bị dịch thành 409 và
    // dòng audit bị rollback. Nay LoginRequest.username chặn ký tự điều khiển/vô hình bằng @Pattern: trả 400 VALIDATION_FAILED.
    // Không ghi audit LOGIN_FAILED cho trường hợp này, có chủ ý: đây không phải lần đoán mật khẩu của một tài khoản (không tên đăng nhập
    // hợp lệ nào chứa ký tự điều khiển, đăng ký chỉ cho [a-z0-9._]), nó bị từ chối ở bước kiểm tra đầu vào như tên rỗng hay dài quá 50
    // ký tự (cũng 400, không audit). Ghi audit ở đây chỉ cho kẻ gửi rác tự do làm phình bảng audit. Lỗi dữ liệu mà lọt xuống DB (ở
    // endpoint khác) được GlobalExceptionHandler đổi SQLState 22021 thành 400 INVALID_INPUT thay vì 409.
    @Test
    fun `ten dang nhap chua ky tu NUL hoac dieu khien bi 400, khong 409 khong 500, khong lam hong tai khoan`() {
        createUser("nul01", Role.STUDENT, "AT1")
        val names = listOf("\u0000", "nul01\u0000", "\u0000nul01", "nul01\u0007", "nul\u001F01", "nul01\u007F", "nul01\u0085", "nul01\u200B", "\u202Enul01")
        val results = names.mapIndexed { i, name ->
            val r = login(name, "SaiMatKhau1", "198.51.100.${i + 1}")
            r.status to r.body
        }
        assertThat(results.map { it.first }).describedAs("kết quả: $results").containsOnly(400)
        assertThat(results.map { it.second }).allSatisfy { assertThat(it).contains("VALIDATION_FAILED").doesNotContain("nul01") }
        // Không chạm tới tài khoản: không tính lần sai, không khóa
        assertThat(users.findByUsername("nul01")!!.failedAttempts).isZero()
        assertThat(login("nul01", PASSWORD, "198.51.100.100").status).isEqualTo(200)
    }

    private fun count(sql: String) = jdbc.queryForObject(sql, Long::class.java)!!
}
