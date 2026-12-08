package vn.edu.actvn.kstudy.api.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.annotation.Order
import org.springframework.test.context.TestPropertySource
import vn.edu.actvn.kstudy.api.leave.LeaveAttackTestBase
import java.util.concurrent.TimeUnit

// Thứ tự các bộ lọc (Việc 2.1, bước 9; bước 10 thêm UserRateLimitFilter). Thực tế trong mã: RateLimitFilter (HIGHEST+10) -> ConcurrentRequestLimitFilter (HIGHEST+20)
// -> RequestBodyGuardFilter (HIGHEST+30) -> Spring Security (-100) -> UserRateLimitFilter (-50, U4: cần AuthUser nên phải sau Security) -> UploadConcurrencyFilter (0).
// Phía ngoài cùng còn có Valve của Tomcat (DisableSwallowOnUnreadBodyValve, U1) bọc cả chuỗi bộ lọc. Hệ quả cần giữ:
//  - request CHƯA đăng nhập vượt kích thước nhận 413, không phải 401 (bộ lọc kích thước đứng trước Security);
//  - IP đã bị 429 (tần suất hoặc đồng thời) KHÔNG bị đọc thân: 429 trả ngay dù khai Content-Length 1 MB, và không bị đổi thành 413;
//  - 413/415/408/429 không đi qua đăng nhập nên không ghi audit thừa (không LOGIN_FAILED nào cho request chưa tới AuthService).
// Chạy Tomcat THẬT (socket thô) vì MockMvc không có tầng kết nối/đọc thân.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(
    properties = [
        "app.limits.max-concurrent-requests-per-ip=8",
        "app.limits.json-read-timeout=2s",
        "server.tomcat.connection-timeout=20s",
        // Hạn mức chung thật là 120; hạ xuống 4 để test chạm trần nhanh. Mỗi test dùng IP nguồn riêng nên không dẫm lên nhau (đồng hồ test đứng yên, cửa sổ không tự reset)
        "app.rate-limit.general-per-minute=4",
    ],
)
class FilterOrderTest : LeaveAttackTestBase() {
    @Value("\${local.server.port}") var port = 0
    @Autowired lateinit var limitFilter: ConcurrentRequestLimitFilter

    private fun awaitActive(expected: Int) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (limitFilter.activeRequests != expected && System.nanoTime() < deadline) Thread.sleep(25)
        assertThat(limitFilter.activeRequests).describedAs("số request đang giữ chỗ").isEqualTo(expected)
    }

    @BeforeEach
    @AfterEach
    fun awaitIdle() = awaitActive(0)

    private fun auditCount() = count("SELECT count(*) FROM audit_logs")

    @Test
    fun `thu tu @Order - tan suat, dong thoi, kich thuoc than, roi moi toi Spring Security va bo loc upload`() {
        fun order(type: Class<*>) = type.getAnnotation(Order::class.java).value
        val rate = order(RateLimitFilter::class.java)
        val concurrent = order(ConcurrentRequestLimitFilter::class.java)
        val guard = order(RequestBodyGuardFilter::class.java)
        val upload = order(UploadConcurrencyFilter::class.java)
        val perUser = order(UserRateLimitFilter::class.java)
        assertThat(rate).isLessThan(concurrent)
        assertThat(concurrent).isLessThan(guard)
        assertThat(guard).describedAs("bộ lọc kích thước phải đứng TRƯỚC Spring Security (nếu không, request chưa đăng nhập nhận 401 sau khi tốn tài nguyên đọc thân)")
            .isLessThan(SecurityFilterProperties.DEFAULT_FILTER_ORDER)
        assertThat(upload).describedAs("UploadConcurrencyFilter phải SAU Spring Security (cần AuthUser)").isGreaterThan(SecurityFilterProperties.DEFAULT_FILTER_ORDER)
        assertThat(perUser).describedAs("UserRateLimitFilter phải SAU Spring Security (khóa đếm là AuthUser.id; request chưa xác thực không tới đây)")
            .isGreaterThan(SecurityFilterProperties.DEFAULT_FILTER_ORDER)
        assertThat(perUser).describedAs("giới hạn theo người dùng đứng trước bộ lọc upload (429 rẻ trước khi giữ chỗ upload)").isLessThan(upload)
    }

    @Test
    fun `chua dang nhap ma khai than 1 MB toi endpoint can dang nhap thi nhan 413 chu khong phai 401, khong ghi audit`() {
        val before = auditCount()
        RawConnection.open(port, from = "127.0.0.11").use { c ->
            c.postPartial("/api/classes", declared = 1_048_576, sent = "{\"name\":\"")
            val r = c.readResponse()!!
            assertThat(r.status).describedAs(r.toString()).isEqualTo(413)
            assertThat(r.header("Connection")).isEqualTo("close")
            assertThat(r.body).contains("\"code\":\"BODY_TOO_LARGE\"")
        }
        assertThat(auditCount()).describedAs("413 không đi qua đăng nhập nên không ghi audit").isEqualTo(before)
    }

    @Test
    fun `multipart toi api auth login nhan 415 truoc Security (khong 401), khong doc than, khong ghi audit`() {
        val before = auditCount()
        RawConnection.open(port, from = "127.0.0.12").use { c ->
            c.send(
                "POST /api/auth/login HTTP/1.1\r\nHost: l\r\nContent-Type: multipart/form-data; boundary=xyz\r\nContent-Length: 5000\r\n\r\n--xyz\r\nContent-Disposition: form-data; name=\"a\"\r\n\r\n"
            )
            val r = c.readResponse()!!
            assertThat(r.status).describedAs(r.toString()).isEqualTo(415)
            assertThat(r.body).contains("\"code\":\"MULTIPART_NOT_ALLOWED\"")
            assertThat(r.header("Connection")).isEqualTo("close")
        }
        assertThat(auditCount()).isEqualTo(before)
    }

    @Test
    fun `IP da bi 429 theo tan suat khong bi doc than - 429 tra ngay du khai 1 MB va ket noi duoc dong nhanh`() {
        val before = auditCount()
        val ip = "127.0.0.13"
        repeat(4) { // đủ hạn mức chung (4/phút)
            RawConnection.open(port, from = ip).use { c ->
                c.get("/api/classes")
                assertThat(c.readResponse()!!.status).isEqualTo(401)
            }
        }
        RawConnection.open(port, from = ip).use { c ->
            val started = System.nanoTime()
            c.postPartial("/api/classes", declared = 1_048_576, sent = "{\"name\":\"")
            val r = c.readResponse()!!
            assertThat(r.status).describedAs("tần suất đứng TRƯỚC bộ lọc kích thước: 429, không phải 413. $r").isEqualTo(429)
            assertThat(r.body).contains("\"code\":\"RATE_LIMITED\"")
            assertThat(r.header("Retry-After")).isNotNull()
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).describedAs("trả ngay, không chờ thân").isLessThan(3000)
            // Thân khai 1 MB chưa gửi: server đóng kết nối thay vì đọc bỏ (max-swallow-size = 0)
            assertThat(c.millisUntilClosed(5000)).describedAs("kết nối phải được đóng, không bị giữ để đọc bỏ thân").isNotNull()
        }
        assertThat(auditCount()).describedAs("429 không ghi audit").isEqualTo(before)
    }

    @Test
    fun `IP dang giu du 8 request thi request thu 9 khai 1 MB nhan 429 (khong 413), khong doc than, nha cho roi moi nhan 413`() {
        val ip = "127.0.0.14"
        val hanging = List(8) { RawConnection.open(port, from = ip).also { it.postPartial("/api/auth/login", declared = 20_000) } }
        try {
            awaitActive(8)
            RawConnection.open(port, from = ip).use { c ->
                val started = System.nanoTime()
                c.postPartial("/api/classes", declared = 1_048_576, sent = "{\"name\":\"")
                val r = c.readResponse()!!
                assertThat(r.status).describedAs("đồng thời đứng TRƯỚC bộ lọc kích thước: 429, không phải 413. $r").isEqualTo(429)
                assertThat(r.header("Retry-After")).isEqualTo("1")
                assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).isLessThan(3000)
            }
        } finally {
            hanging.forEach { it.close() }
        }
        awaitActive(0)
        RawConnection.open(port, from = "127.0.0.15").use { c ->
            c.postPartial("/api/classes", declared = 1_048_576, sent = "{\"name\":\"")
            assertThat(c.readResponse()!!.status).describedAs("không còn bị chặn bởi đồng thời: tới được bộ lọc kích thước").isEqualTo(413)
        }
    }

    @Test
    fun `than gui qua cham bi 408 truoc dang nhap, khong ghi audit, dong ket noi`() {
        val before = auditCount()
        RawConnection.open(port, from = "127.0.0.16").use { c ->
            c.postPartial("/api/auth/login", declared = 200)
            // 1 byte mỗi 400 ms, tổng 3,2 giây > json-read-timeout 2s
            val sender = Thread {
                runCatching { repeat(8) { c.send("a"); Thread.sleep(400) } }
            }.also { it.isDaemon = true; it.start() }
            val r = c.readResponse()
            sender.join(6000)
            assertThat(r).describedAs("phải nhận được 408 trước khi bị đóng").isNotNull()
            assertThat(r!!.status).describedAs(r.toString()).isEqualTo(408)
            assertThat(r.body).contains("\"code\":\"REQUEST_TIMEOUT\"")
            assertThat(r.header("Connection")).isEqualTo("close")
        }
        assertThat(auditCount()).describedAs("408 không ghi audit LOGIN_FAILED").isEqualTo(before)
    }

    @Test
    fun `request hop le o IP khac van duoc phuc vu khi mot IP bi 429`() {
        val ip = "127.0.0.17"
        repeat(4) { RawConnection.open(port, from = ip).use { c -> c.get("/api/classes"); c.readResponse() } }
        RawConnection.open(port, from = ip).use { c -> c.get("/api/classes"); assertThat(c.readResponse()!!.status).isEqualTo(429) }
        RawConnection.open(port, from = "127.0.0.18").use { c -> c.get("/api/classes"); assertThat(c.readResponse()!!.status).isEqualTo(401) }
    }
}
