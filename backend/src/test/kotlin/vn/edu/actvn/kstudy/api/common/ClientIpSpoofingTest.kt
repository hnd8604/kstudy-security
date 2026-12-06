package vn.edu.actvn.kstudy.api.common

import vn.edu.actvn.kstudy.api.attendance.SessionAutoCloser
import vn.edu.actvn.kstudy.api.SharedPostgres
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.junit.jupiter.api.BeforeEach
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.TestPropertySource
import vn.edu.actvn.kstudy.api.TestClockConfig
import vn.edu.actvn.kstudy.api.TestcontainersConfiguration
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

// H1 (nay là toàn bộ cơ chế IP client): KHÔNG còn proxy tin cậy (đã bỏ Nginx), nên client gửi X-Forwarded-For / Forwarded / X-Real-IP giả KHÔNG đổi được
// IP dùng cho rate limit và audit. Chạy trên Tomcat THẬT (RANDOM_PORT, không phải MockMvc): MockMvc không qua RemoteIpValve/ForwardedHeaderFilter nên
// không chứng minh được gì về cấu hình server.forward-headers-strategy / server.tomcat.remoteip.*. Request đến từ 127.0.0.1 (loopback).
abstract class ClientIpTestBase {
    // Container Postgres dùng chung (SharedPostgres): dọn dữ liệu của lớp chạy trước. Tắt bộ tự đóng phiên chạy theo lịch (mỗi phút) của context đang được cache,
    // vì nó sẽ chạy trên DB dùng chung với các lớp khác (IntegrationTest cũng làm như vậy, xem ghi chú ở đó).
    @MockitoBean lateinit var sessionAutoCloser: SessionAutoCloser

    @BeforeEach
    fun resetSharedDatabase() = SharedPostgres.truncateAll()

    @Value("\${local.server.port}") var port = 0
    @Autowired lateinit var jdbc: JdbcTemplate

    // Gửi đăng nhập sai kèm các header về IP, trả về (HTTP status, IP đã ghi vào dòng audit LOGIN_FAILED vừa tạo)
    fun loginFailedWith(headers: Map<String, String>): Pair<Int, String?> {
        val before = jdbc.queryForObject("SELECT count(*) FROM audit_logs", Long::class.java)!!
        val status = login(headers)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs", Long::class.java)).describedAs("phải có đúng một dòng audit mới").isEqualTo(before + 1)
        return status to jdbc.queryForList("SELECT ip FROM audit_logs ORDER BY id DESC LIMIT 1", String::class.java).single()
    }

    fun login(headers: Map<String, String>): Int {
        val builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/auth/login")).header("Content-Type", "application/json")
        headers.forEach { (name, value) -> builder.header(name, value) }
        val request = builder.POST(HttpRequest.BodyPublishers.ofString("""{"username":"khong-co-ai","password":"SaiMatKhau1"}""")).build()
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString()).statusCode()
    }
}

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class, TestClockConfig::class)
class ClientIpSpoofingAuditTest : ClientIpTestBase() {
    @Autowired lateinit var env: Environment

    @Test
    fun `cau hinh khong tin header IP nao va khong co remoteip cua Tomcat`() {
        assertThat(env.getProperty("server.forward-headers-strategy")).isEqualTo("none")
        listOf("internal-proxies", "remote-ip-header", "protocol-header", "port-header", "trusted-proxies").forEach {
            assertThat(env.getProperty("server.tomcat.remoteip.$it")).describedAs("server.tomcat.remoteip.$it").isNull()
        }
    }

    @Test
    fun `X-Forwarded-For, Forwarded va X-Real-IP gia khong doi IP ghi vao audit, luon la IP ket noi that`() {
        val spoofs = listOf(
            mapOf("X-Forwarded-For" to "203.0.113.50"),
            mapOf("X-Forwarded-For" to "10.1.2.3, 127.0.0.1"),
            mapOf("X-Forwarded-For" to "2001:db8::7"),
            mapOf("X-Forwarded-For" to "x".repeat(100)),
            mapOf("X-Forwarded-For" to "evil.example.com"),
            mapOf("Forwarded" to "for=203.0.113.51;proto=https"),
            mapOf("Forwarded" to "for=\"[2001:db8::9]\", for=198.51.100.7"),
            mapOf("X-Real-IP" to "203.0.113.52"),
            mapOf("X-Forwarded-Host" to "evil.example.com", "X-Forwarded-Proto" to "https", "X-Forwarded-Port" to "1"),
            mapOf("X-Forwarded-For" to "203.0.113.53", "Forwarded" to "for=203.0.113.54", "X-Real-IP" to "203.0.113.55", "X-Client-IP" to "203.0.113.56"),
        )
        for (headers in spoofs) {
            val (status, ip) = loginFailedWith(headers)
            assertThat(status).describedAs(headers.toString().take(80)).isEqualTo(401)
            assertThat(ip).describedAs("IP trong audit khi gửi ${headers.toString().take(80)}").isEqualTo("127.0.0.1")
        }
    }
}

// Rate limit theo IP kết nối: đổi header IP mỗi request không né được giới hạn (trước đây chỉ có MockMvc, không qua Tomcat).
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class, TestClockConfig::class)
@TestPropertySource(properties = ["app.rate-limit.auth-per-minute=3"])
class ClientIpSpoofingRateLimitTest : ClientIpTestBase() {

    @Test
    fun `doi X-Forwarded-For, Forwarded va X-Real-IP moi request van bi gioi han theo IP ket noi`() {
        val statuses = (1..8).map { i ->
            login(
                mapOf(
                    "X-Forwarded-For" to "203.0.113.$i", "Forwarded" to "for=198.51.100.$i", "X-Real-IP" to "192.0.2.$i",
                ),
            )
        }
        assertThat(statuses.take(3)).describedAs("3 request đầu được phục vụ").containsOnly(401)
        assertThat(statuses.drop(3)).describedAs("từ request thứ 4 bị chặn dù mỗi request một IP giả khác nhau").containsOnly(429)
    }
}
