package vn.edu.actvn.kstudy.api.common

import org.apache.coyote.http11.AbstractHttp11Protocol
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.tomcat.TomcatWebServer
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.web.server.context.WebServerApplicationContext
import org.springframework.test.context.TestPropertySource
import vn.edu.actvn.kstudy.api.leave.LeaveAttackTestBase
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

// U1 (bước 10): Tomcat đọc bỏ phần thân CHƯA ĐỌC sau khi ứng dụng đã trả lời (Http11Processor.endRequest -> InputFilter.end()), tức SAU khi mọi bộ lọc đã nhả
// permit theo IP, nên request bị từ chối (401/429/413/415) mà thân chưa gửi hết vẫn giữ luồng xử lý:
//  - Content-Length khai lớn rồi im lặng: giữ luồng tới hết connection-timeout (15s ở cấu hình thật);
//  - Transfer-Encoding: chunked kèm chunk-extension (hoặc trailer) nhỏ giọt: các byte đó KHÔNG được tính vào max-swallow-size (chỉ byte dữ liệu mới tính) và mỗi byte
//    làm connection-timeout được tính lại, nên giữ luồng gần như vô hạn, và cũng lách hạn tổng của GuardedServletInputStream (chỉ kiểm khi read trả dữ liệu).
// Test dùng Tomcat THẬT (socket thô, RANDOM_PORT) với threads.max = 6: 6 kết nối như vậy phải KHÔNG chặn nổi một GET thăm dò từ IP khác.
// Mỗi class có IP nguồn riêng (127.0.0.x) nên rate limit theo IP không dẫm lên nhau.
private fun openAttack(port: Int, from: String) = RawConnection.open(port, from = from, soTimeoutMillis = 200)

// GET thăm dò từ IP khác: trả về (mã trạng thái, ms chờ). Không có phản hồi trong waitMillis thì mã = null.
private fun probe(port: Int, from: String, waitMillis: Int): Pair<Int?, Long> {
    val started = System.nanoTime()
    RawConnection.open(port, from = from, soTimeoutMillis = waitMillis).use { c ->
        c.get("/api/classes")
        val status = c.readResponse()?.status
        return status to TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
    }
}

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(
    properties = [
        "server.tomcat.connection-timeout=2s",
        "server.tomcat.threads.max=6",
        "server.tomcat.threads.min-spare=1",
        "app.rate-limit.general-per-minute=100000",
    ],
)
class ChunkedExtensionAfterRejectionTest : LeaveAttackTestBase() {
    @Value("\${local.server.port}") var port = 0

    @Test
    fun `6 ket noi chunked kem chunk-extension nho giot sau khi bi tu choi khong giu duoc luong, GET tham do van duoc tra loi trong vai giay`() {
        val sockets = List(6) {
            openAttack(port, "127.0.0.21").also {
                // Không có token: bị từ chối (401 hoặc 411) NGAY, trước khi đọc thân. Sau đó thân chunked được nhỏ giọt bằng chunk-extension (không phải byte dữ liệu)
                it.send("POST /api/classes HTTP/1.1\r\nHost: l\r\nContent-Type: application/json\r\nTransfer-Encoding: chunked\r\n\r\n5;ext=")
            }
        }
        val stop = AtomicBoolean(false)
        val feeder = Thread {
            while (!stop.get()) {
                sockets.forEach { runCatching { it.send("a") } }
                Thread.sleep(1000)
            }
        }.also { it.isDaemon = true; it.start() }
        try {
            Thread.sleep(3000) // đủ lâu để mọi luồng đã vào bước đọc bỏ thân (nếu có)
            val (status, waited) = probe(port, "127.0.0.29", waitMillis = 4000)
            assertThat(status).describedAs("GET thăm dò phải được trả lời (401); chờ ${waited}ms: 6 luồng đang bị chunk-extension nhỏ giọt giữ?").isEqualTo(401)
            assertThat(waited).isLessThan(2500)
        } finally {
            stop.set(true)
            feeder.join(3000)
            sockets.forEach { it.close() }
        }
    }
}

// Đo (bước 10): với max-swallow-size = 0 (cấu hình thật) Tomcat đã tự bỏ đọc khi Content-Length > 0 nên nửa "Content-Length rồi im" của U1 KHÔNG tái hiện (GET thăm dò
// được trả lời sau 8 ms trước khi sửa). Test giữ làm hồi quy. Lớp thứ hai bên dưới đặt max-swallow-size LỚN (2 MB, gần mặc định của Tomcat): trước khi có Valve, GET thăm dò
// không được trả lời trong 3000 ms (6 luồng bị giữ tới connection-timeout); có Valve thì Tomcat không đọc bỏ nữa dù max-swallow-size lớn.
abstract class SilentBodyAfter429Base : LeaveAttackTestBase() {
    @Value("\${local.server.port}") var port = 0
    abstract val attackIp: String
    abstract val probeIp: String

    @Test
    fun `6 ket noi khai Content-Length roi im lang sau khi bi 429 khong giu duoc luong, GET tham do duoc tra loi ngay`() {
        // Lượt mồi dùng hết trần 1 lượt/phút của IP tấn công
        RawConnection.open(port, from = attackIp).use { c -> c.get("/api/classes"); assertThat(c.readResponse()!!.status).isEqualTo(401) }
        val sockets = List(6) {
            openAttack(port, attackIp).also {
                it.send("POST /api/classes HTTP/1.1\r\nHost: l\r\nContent-Type: application/json\r\nContent-Length: 50000\r\n\r\n{\"a\":\"")
            }
        }
        try {
            sockets.forEach {
                val r = it.readResponse()
                assertThat(r?.status).describedAs("kết nối tấn công phải nhận 429 ngay: $r").isEqualTo(429)
            }
            Thread.sleep(500) // luồng đã trả lời xong: nếu vẫn đang đọc bỏ thân thì đang chờ byte (im lặng) tới hết connection-timeout (6s)
            val (status, waited) = probe(port, probeIp, waitMillis = 3000)
            assertThat(status).describedAs("GET thăm dò phải được trả lời trong vài giây (chờ ${waited}ms): 6 luồng đang đọc bỏ thân im lặng?").isEqualTo(401)
            assertThat(waited).isLessThan(2000)
            // Server phải ĐÓNG các kết nối đã bị từ chối thay vì chờ thân (không còn đọc bỏ)
            sockets.forEach { assertThat(it.millisUntilClosed(2500)).describedAs("server phải đóng kết nối đã bị 429 khi thân chưa gửi hết").isNotNull() }
        } finally {
            sockets.forEach { it.close() }
        }
    }
}

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(
    properties = [
        // connection-timeout DÀI hơn mức chờ của GET thăm dò: nếu luồng bị giữ tới hết connection-timeout thì GET thăm dò không được trả lời kịp
        "server.tomcat.connection-timeout=6s",
        "server.tomcat.threads.max=6",
        "server.tomcat.threads.min-spare=1",
        // Trần chung 1 lượt/phút/IP (cho test): sau lượt mồi, các kết nối tấn công đều nhận 429 ngay, trước khi ứng dụng đọc thân
        "app.rate-limit.general-per-minute=1",
    ],
)
class SilentBodyAfter429Test : SilentBodyAfter429Base() {
    override val attackIp = "127.0.0.22"
    override val probeIp = "127.0.0.30"
}

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(
    properties = [
        "server.tomcat.connection-timeout=6s",
        "server.tomcat.max-swallow-size=2MB",
        "server.tomcat.threads.max=6",
        "server.tomcat.threads.min-spare=1",
        "app.rate-limit.general-per-minute=1",
    ],
)
class SilentBodyAfter429LargeSwallowTest : SilentBodyAfter429Base() {
    override val attackIp = "127.0.0.27"
    override val probeIp = "127.0.0.31"
}

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = ["server.tomcat.connection-timeout=20s"])
class ChunkedRequestRejectedTest : LeaveAttackTestBase() {
    @Value("\${local.server.port}") var port = 0
    @Autowired lateinit var context: WebServerApplicationContext

    private val chunkedLoginBody = "1d\r\n{\"username\":\"x\",\"password\":\"y\"}\r\n0\r\n\r\n"

    @Test
    fun `request co Transfer-Encoding chunked bi tu choi 411 LENGTH_REQUIRED kem Connection close, khong doc than, khong ghi audit`() {
        val before = count("SELECT count(*) FROM audit_logs")
        RawConnection.open(port, from = "127.0.0.23").use { c ->
            c.send("POST /api/auth/login HTTP/1.1\r\nHost: l\r\nContent-Type: application/json\r\nTransfer-Encoding: chunked\r\n\r\n$chunkedLoginBody")
            val r = c.readResponse()!!
            assertThat(r.status).describedAs(r.toString()).isEqualTo(411)
            assertThat(r.body).contains("\"code\":\"LENGTH_REQUIRED\"")
            assertThat(r.header("Connection")).isEqualTo("close")
            assertThat(c.millisUntilClosed(3000)).describedAs("kết nối phải được đóng").isNotNull()
        }
        assertThat(count("SELECT count(*) FROM audit_logs")).describedAs("411 không đi qua đăng nhập nên không ghi LOGIN_FAILED").isEqualTo(before)
    }

    @Test
    fun `chunked bi 411 truoc ca buoc xac thuc (khong token cung nhan 411, khong phai 401) o moi duong dan`() {
        listOf("/api/classes", "/api/me", "/api/auth/refresh", "/api/admin/users").forEach { path ->
            RawConnection.open(port, from = "127.0.0.24").use { c ->
                c.send("POST $path HTTP/1.1\r\nHost: l\r\nContent-Type: application/json\r\nTransfer-Encoding: chunked\r\n\r\n$chunkedLoginBody")
                assertThat(c.readResponse()!!.status).describedAs(path).isEqualTo(411)
            }
        }
    }

    @Test
    fun `thân JSON co Content-Length van dung binh thuong, ket noi dung lai duoc cho request tiep theo`() {
        RawConnection.open(port, from = "127.0.0.25").use { c ->
            // Thân đã được controller đọc hết (sai mật khẩu -> 401 từ AuthService): Tomcat không có gì để đọc bỏ nên không cần đóng kết nối
            c.post("/api/auth/login", "{\"username\":\"khong-ton-tai\",\"password\":\"Sai-Mat-Khau-1\"}")
            val first = c.readResponse()!!
            assertThat(first.status).describedAs(first.toString()).isEqualTo(401)
            c.post("/api/auth/login", "{\"username\":\"khong-ton-tai\",\"password\":\"Sai-Mat-Khau-2\"}")
            val second = c.readResponse()
            assertThat(second?.status).describedAs("kết nối keep-alive phải dùng lại được sau request đã đọc hết thân").isEqualTo(401)
        }
    }

    @Test
    fun `connector gioi han maxExtensionSize va maxTrailerSize nho (lop phong thu thu hai)`() {
        val tomcat = (context.webServer as TomcatWebServer).tomcat
        val protocol = tomcat.connector.protocolHandler as AbstractHttp11Protocol<*>
        assertThat(protocol.maxExtensionSize).describedAs("mặc định của Tomcat là 8192").isLessThanOrEqualTo(256)
        assertThat(protocol.maxTrailerSize).describedAs("mặc định của Tomcat là 8192").isLessThanOrEqualTo(256)
    }

    // drainSmallLeftover (RequestBodyGuardFilter) từng đọc nốt phần thân thừa nhỏ để response chunked không bị cụt khi max-swallow-size = 0 đóng kết nối sớm. Từ U1, Valve
    // (DisableSwallowOnUnreadBodyValve) chạy SAU khi ứng dụng ghi xong response nên Tomcat vẫn ghi trọn response rồi đóng kết nối: hàm đó đã bị xóa. Test này chứng minh
    // điều đó: thân JSON/multipart còn thừa 0..30000 byte sau phần ứng dụng đọc vẫn nhận được response ĐẦY ĐỦ (đủ dấu } cuối của thân JSON).
    @Test
    fun `than JSON con thua 0 den 30000 byte sau khi ung dung doc xong van nhan duoc phan hoi day du`() {
        listOf(0, 2, 100, 8192, 30_000).forEach { extra ->
            RawConnection.open(port, from = "127.0.0.26").use { c ->
                val json = "{\"username\":\"khong-ton-tai\",\"password\":\"Sai-Mat-Khau-1\"}"
                c.post("/api/auth/login", json + " ".repeat(extra))
                val r = c.readResponse()
                assertThat(r?.status).describedAs("thừa $extra byte: $r").isEqualTo(401)
                assertThat(r!!.body).describedAs("thừa $extra byte: thân response phải trọn vẹn").endsWith("}")
                assertThat(JsonPathHelper.code(r.body)).isEqualTo("BAD_CREDENTIALS")
            }
        }
    }

    @Test
    fun `request bi tu choi khi than da gui du van nhan duoc phan hoi day du, khong bi cut`() {
        // Gửi ĐỦ thân (Content-Length khớp) tới endpoint cần token: 401 trả lời trọn vẹn (đọc được cả thân JSON nếu có), rồi server có thể đóng kết nối
        RawConnection.open(port, from = "127.0.0.26").use { c ->
            c.post("/api/classes", "{\"name\":\"x\"}")
            val r = c.readResponse()
            assertThat(r?.status).isEqualTo(401)
        }
    }
}

private object JsonPathHelper {
    fun code(body: String): String? = runCatching { com.jayway.jsonpath.JsonPath.read<String>(body, "$.code") }.getOrNull()
}
