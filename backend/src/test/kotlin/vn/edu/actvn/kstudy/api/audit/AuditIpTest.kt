package vn.edu.actvn.kstudy.api.audit

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import vn.edu.actvn.kstudy.api.IntegrationTest

// H1: audit chỉ ghi IP nếu là địa chỉ IP hợp lệ; giá trị lạ (ví dụ nếu sau này ai đó bật tin header proxy mà X-Forwarded-For bị giả) thì ghi null,
// và ghi audit không bao giờ thất bại vì cột ip (VARCHAR(45)).
class AuditIpTest : IntegrationTest() {
    @Autowired lateinit var auditService: AuditService

    private val badLogin = mapOf("username" to "khong-co-ai", "password" to "SaiMatKhau1")

    private fun lastIp(): String? = jdbc.queryForList("SELECT ip FROM audit_logs ORDER BY id DESC LIMIT 1", String::class.java).single()

    @Test
    fun `IP hop le duoc ghi nguyen van, IP la thi ghi null va van co dong audit`() {
        val cases = mapOf(
            "203.0.113.9" to "203.0.113.9",
            "2001:db8::1" to "2001:db8::1",
            "0000:0000:0000:0000:0000:ffff:255.255.255.255" to "0000:0000:0000:0000:0000:ffff:255.255.255.255", // đúng 45 ký tự
            "x".repeat(100) to null,                  // dài hơn VARCHAR(45): trước đây làm INSERT lỗi và mất cả dòng audit
            "evil.example.com" to null,               // tên miền: không ghi, và không bao giờ tra DNS
            "1.2.3.4, 5.6.7.8" to null,
            "<script>alert(1)</script>" to null,
            "'; DROP TABLE audit_logs; --" to null,
            "999.1.1.1" to null,
            "fe80::1%eth0" to null,
        )
        cases.forEach { (remote, expected) ->
            val before = count()
            val status = postFrom("/api/auth/login", badLogin, remote, forwardedFor = remote).andReturn().response.status
            assertThat(status).describedAs(remote.take(30)).isEqualTo(401)
            assertThat(count()).describedAs("phải có thêm một dòng audit cho ${remote.take(30)}").isEqualTo(before + 1)
            assertThat(lastIp()).describedAs(remote.take(30)).isEqualTo(expected)
        }
        // Hash chain vẫn nguyên vẹn (ip nằm trong nội dung băm, null hay không đều tính nhất quán)
        assertThat(auditService.verifyChain().valid).isTrue()
    }

    private fun count() = jdbc.queryForObject("SELECT count(*) FROM audit_logs", Long::class.java)!!
}
