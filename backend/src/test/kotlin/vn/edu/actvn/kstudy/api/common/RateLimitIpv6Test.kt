package vn.edu.actvn.kstudy.api.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.context.TestPropertySource
import vn.edu.actvn.kstudy.api.IntegrationTest

// Rate limit theo IP kết nối: người dùng IPv6 thường được cấp cả một dải /64. Nếu khóa đếm là địa chỉ đầy đủ thì
// kẻ tấn công đổi 4 nhóm cuối của địa chỉ để mỗi request một bộ đếm mới, không bao giờ bị chặn.
@TestPropertySource(properties = ["app.rate-limit.auth-per-minute=3"])
class RateLimitIpv6Test : IntegrationTest() {
    private val badLogin = mapOf("username" to "khong-co-ai", "password" to "SaiMatKhau1")

    @Test
    fun `nhieu dia chi IPv6 cung mot dai 64 chia se mot bo dem`() {
        val statuses = (1..8).map { i -> postFrom("/api/auth/login", badLogin, "2001:db8:abcd:12:0:0:0:$i").andReturn().response.status }
        assertThat(statuses.drop(3)).describedAs("từ request thứ 4 phải bị chặn dù địa chỉ khác nhau, nhưng cùng /64").containsOnly(429)
    }

    @Test
    fun `hai dia chi IPv6 o hai dai khac nhau co bo dem rieng (khong chan nham)`() {
        repeat(5) { postFrom("/api/auth/login", badLogin, "2001:db8:aaaa:1::1") }
        assertThat(postFrom("/api/auth/login", badLogin, "2001:db8:aaaa:1::1").andReturn().response.status).isEqualTo(429)
        assertThat(postFrom("/api/auth/login", badLogin, "2001:db8:bbbb:2::1").andReturn().response.status).isEqualTo(401)
    }

    @Test
    fun `IPv4-mapped IPv6 chung bo dem voi IPv4 tuong ung`() {
        // Cùng một máy 203.0.113.7 khi thì xuất hiện là IPv4, khi thì là ::ffff:203.0.113.7 hoặc dạng hex: một bộ đếm
        val addrs = listOf("203.0.113.7", "::ffff:203.0.113.7", "0:0:0:0:0:ffff:cb00:7107", "::FFFF:cb00:7107", "203.0.113.7", "::ffff:203.0.113.7")
        val statuses = addrs.map { postFrom("/api/auth/login", badLogin, it).andReturn().response.status }
        assertThat(statuses.take(3)).containsOnly(401)
        assertThat(statuses.drop(3)).describedAs("từ request thứ 4 phải bị chặn dù viết khác nhau").containsOnly(429)
    }

    @Test
    fun `dia chi IPv4 khac nhau van co bo dem rieng`() {
        repeat(5) { postFrom("/api/auth/login", badLogin, "203.0.113.50") }
        assertThat(postFrom("/api/auth/login", badLogin, "203.0.113.50").andReturn().response.status).isEqualTo(429)
        assertThat(postFrom("/api/auth/login", badLogin, "203.0.113.51").andReturn().response.status).isEqualTo(401)
        assertThat(postFrom("/api/auth/login", badLogin, "::ffff:203.0.113.51").andReturn().response.status).isEqualTo(401)
    }
}
