package vn.edu.actvn.kstudy.api.tls

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import vn.edu.actvn.kstudy.api.common.ConcurrentRequestLimitFilter
import vn.edu.actvn.kstudy.api.common.RawConnection
import java.util.concurrent.TimeUnit

// Việc 2.2, bước 9: trần request đồng thời theo IP và giới hạn thân (bước 8) KHÔNG được chặn healthcheck của Docker trên cổng quản trị (127.0.0.1:8081).
// Healthcheck đi từ cùng IP loopback với mọi client cục bộ, nên nếu ConcurrentRequestLimitFilter/RequestBodyGuardFilter áp lên cổng quản trị thì kẻ làm đầy 8 chỗ
// của IP đó (hoặc một request khai thân lớn) làm healthcheck lỗi và Docker khởi động lại container lành mạnh. Đo THẬT trên HTTPS (cổng chính) + HTTP (cổng quản trị).
// (RateLimitFilter đã có TlsManagementRateLimitTest.)
@TestPropertySource(properties = ["app.limits.max-concurrent-requests-per-ip=8"])
class TlsManagementLimitsTest : TlsTestBase() {
    @Autowired lateinit var limitFilter: ConcurrentRequestLimitFilter

    private fun awaitActive(expected: Int) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (limitFilter.activeRequests != expected && System.nanoTime() < deadline) Thread.sleep(25)
        assertThat(limitFilter.activeRequests).describedAs("số request đang giữ chỗ").isEqualTo(expected)
    }

    private fun mainPort() = RawConnection.openTls(port, TestCertificates.clientContext())

    @Test
    fun `cung IP dang giu du 8 request tren cong chinh thi healthcheck cong quan tri van 200, con cong chinh thu 9 bi 429`() {
        awaitActive(0)
        val hanging = List(8) { mainPort().also { c -> c.postPartial("/api/auth/login", declared = 20_000) } }
        try {
            awaitActive(8)
            // Đối chứng: cổng chính từ chối request thứ 9 của IP này
            mainPort().use { c ->
                c.get("/api/me")
                assertThat(c.readResponse()!!.status).describedAs("cổng chính, request thứ 9").isEqualTo(429)
            }
            // Healthcheck cùng IP (127.0.0.1): luôn 200, lặp lại nhiều lần
            repeat(20) { assertThat(management("/actuator/health").statusCode()).describedAs("lần $it").isEqualTo(200) }
        } finally {
            hanging.forEach { it.close() }
        }
        awaitActive(0)
    }

    // Đo thật: bộ lọc kích thước thân / multipart không áp lên cổng quản trị. Dùng POST (GET khai Content-Length mà không gửi thân thì Tomcat/actuator chờ thân tới hết thời gian,
    // hành vi này không do mã của ta). Nếu bộ lọc áp lên đây thì POST khai 1 MB trả 413 và multipart trả 415; thực tế là 405 / 400 do chính endpoint actuator.
    @Test
    fun `bo loc kich thuoc va multipart khong ap len cong quan tri (khong 413, khong 415), con cong chinh thi co`() {
        RawConnection.open(managementPort).use { c ->
            c.send("POST /actuator/health HTTP/1.1\r\nHost: l\r\nConnection: close\r\nContent-Type: application/json\r\nContent-Length: 1048576\r\n\r\n")
            val r = c.readResponse()
            assertThat(r).describedAs("cổng quản trị phải trả lời").isNotNull()
            assertThat(r!!.status).describedAs("không được là 413 (bộ lọc kích thước): $r").isNotEqualTo(413).isEqualTo(405)
        }
        RawConnection.open(managementPort).use { c ->
            c.send("POST /actuator/health HTTP/1.1\r\nHost: l\r\nConnection: close\r\nContent-Type: multipart/form-data; boundary=x\r\nContent-Length: 100\r\n\r\n--x")
            val r = c.readResponse()
            assertThat(r).isNotNull()
            assertThat(r!!.status).describedAs("không được là 415 (bộ lọc multipart): $r").isNotEqualTo(415)
        }
        mainPort().use { c ->
            c.postPartial("/api/auth/login", declared = 1_048_576)
            assertThat(c.readResponse()!!.status).describedAs("đối chứng: cổng chính chặn thân lớn").isEqualTo(413)
        }
        mainPort().use { c ->
            c.send("POST /api/me HTTP/1.1\r\nHost: l\r\nConnection: close\r\nContent-Type: multipart/form-data; boundary=x\r\nContent-Length: 100\r\n\r\n--x")
            assertThat(c.readResponse()!!.status).describedAs("đối chứng: cổng chính chặn multipart").isEqualTo(415)
        }
        assertThat(management("/actuator/health").statusCode()).isEqualTo(200)
    }
}
