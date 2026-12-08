package vn.edu.actvn.kstudy.api.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.config.AppProperties
import vn.edu.actvn.kstudy.api.crypto.CryptoService
import vn.edu.actvn.kstudy.api.crypto.Hashing
import vn.edu.actvn.kstudy.api.user.Role

// S9: tên đăng nhập KHÔNG tồn tại không được ghi nguyên văn vào audit log (người dùng hay gõ nhầm MẬT KHẨU vào ô tên đăng nhập; audit đọc được bởi
// admin, lưu lâu dài, không xóa được). Chỉ ghi HMAC rút gọn: đối chiếu được "cùng một tên bị dò nhiều lần" mà không đọc ngược được tên.
class LoginUnknownUserAuditTest : IntegrationTest() {
    @Autowired lateinit var crypto: CryptoService

    private val typedPassword = "Mat-Khau-Go-Nham-9xYz"

    private fun attempt(username: String, password: String = "SaiMatKhau1") =
        post("/api/auth/login", mapOf("username" to username, "password" to password)).andReturn().response.status

    private fun failedRows() =
        jdbc.queryForList("SELECT actor_id, actor_username, details FROM audit_logs WHERE action = 'LOGIN_FAILED' ORDER BY id")

    @Test
    fun `ten khong ton tai khong duoc ghi nguyen van vao audit, chi ghi HMAC rut gon`() {
        assertThat(attempt(typedPassword)).isEqualTo(401)

        val row = failedRows().single()
        assertThat(row["actor_id"]).isNull()
        assertThat(row["actor_username"] as String).startsWith("unknown:").hasSize("unknown:".length + 16).matches("unknown:[0-9a-f]{16}")
        assertThat(row["details"] as String).contains("UNKNOWN_USER")
        val everything = jdbc.queryForList("SELECT coalesce(actor_username,'') || details || coalesce(target_type,'') FROM audit_logs", String::class.java).joinToString("\n")
        assertThat(everything).describedAs("tên (có thể là mật khẩu) không được nằm trong audit").doesNotContainIgnoringCase(typedPassword)
        assertThat(everything).doesNotContainIgnoringCase("SaiMatKhau1")
    }

    @Test
    fun `cung mot ten ra cung nhan (ke ca khac hoa thuong va khoang trang), ten khac ra nhan khac`() {
        attempt("Nguoi-La-1"); attempt("  nguoi-la-1 "); attempt("NGUOI-LA-1"); attempt("nguoi-la-2")
        val labels = failedRows().map { it["actor_username"] as String }
        assertThat(labels[0]).isEqualTo(labels[1]).isEqualTo(labels[2])
        assertThat(labels[3]).isNotEqualTo(labels[0])
    }

    @Test
    fun `tai khoan co that sai mat khau van ghi ten that (de dieu tra), khong bi HMAC hoa`() {
        createUser("sv01", Role.STUDENT, "AT1")
        assertThat(attempt("sv01")).isEqualTo(401)
        val row = failedRows().single()
        assertThat(row["actor_username"]).isEqualTo("sv01")
        assertThat(row["actor_id"]).isNotNull()
    }

    // Nhãn phải có KHÓA: nếu chỉ là SHA-256 trần thì ai đọc được audit (admin, người có bản sao lưu DB) tra từ điển mật khẩu/tên phổ biến là đảo ngược được.
    // Kẻ tấn công BIẾT thuật toán và tiền tố nhưng không có khóa HMAC của server: thử mọi cách băm SHA-256 trần quanh tên thật đều không ra nhãn.
    @Test
    fun `nhan unknown khong dao nguoc duoc bang bang tra SHA-256 tran, vi dung khoa HMAC cua server`() {
        val guessedByAttacker = "MatKhau-Go-Nham-2026"
        attempt(guessedByAttacker)
        val label = (failedRows().single()["actor_username"] as String).removePrefix("unknown:")

        val candidates = listOf(
            guessedByAttacker, guessedByAttacker.lowercase(), "login-audit:" + guessedByAttacker.lowercase(), "login-audit:$guessedByAttacker",
            "unknown:" + guessedByAttacker.lowercase(), "login-rate-limit:" + guessedByAttacker.lowercase(),
        )
        candidates.forEach {
            assertThat(Hashing.sha256Hex(it)).describedAs("SHA-256 trần của '$it'").doesNotStartWith(label)
        }
        // Đối chứng: nhãn ĐÚNG là HMAC có khóa của chính tên đã chuẩn hóa (cùng khóa server thì tái tạo được, đủ để đối chiếu "cùng một tên bị dò nhiều lần")
        assertThat(label).isEqualTo(crypto.blindIndex("login-audit:" + guessedByAttacker.lowercase()).take(16))
    }

    @Test
    fun `khoa HMAC khac cho nhan khac, tuc nhan phu thuoc khoa bi mat chu khong chi phu thuoc ten`() {
        attempt("Nguoi-Dung-La")
        val label = failedRows().single()["actor_username"] as String
        val otherKey = java.util.Base64.getEncoder().encodeToString(ByteArray(32) { (it + 7).toByte() })
        val aes = "dGVzdC1hZXMta2V5LWZvci1nY20tMzItYnl0ZXMtISE="
        val other = CryptoService(AppProperties(jwt = AppProperties.Jwt("x"), crypto = AppProperties.Crypto(aes, otherKey), qr = AppProperties.Qr("x")))
        val labelWithOtherKey = "unknown:" + other.blindIndex("login-audit:nguoi-dung-la").take(16)
        assertThat(labelWithOtherKey).describedAs("cùng tên, khác khóa HMAC phải ra nhãn khác").isNotEqualTo(label)
        assertThat(label).isEqualTo("unknown:" + crypto.blindIndex("login-audit:nguoi-dung-la").take(16))
    }

    @Test
    fun `nhan khong chua do dai hay noi dung cua ten, ten dai 50 ky tu van ra nhan do dai co dinh`() {
        attempt("x".repeat(50)); attempt("y")
        val labels = failedRows().map { it["actor_username"] as String }
        assertThat(labels).allMatch { it.matches(Regex("unknown:[0-9a-f]{16}")) }
        assertThat(labels.distinct()).hasSize(2)
    }
}
