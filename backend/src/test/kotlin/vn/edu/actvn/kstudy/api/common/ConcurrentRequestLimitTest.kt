package vn.edu.actvn.kstudy.api.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.TestPropertySource
import vn.edu.actvn.kstudy.api.leave.LeaveAttackTestBase
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

// T2: số request đang xử lý ĐỒNG THỜI theo IP kết nối bị giới hạn (app.limits.max-concurrent-requests-per-ip, mặc định 8): vượt thì 429 NGAY, không xếp hàng.
// Test chạy Tomcat THẬT (socket thô): 8 kết nối cùng IP đều đang "treo" ở bước đọc thân (khai Content-Length 20000 nhưng chỉ gửi vài byte), kết nối thứ 9 nhận 429;
// kết nối từ IP khác (127.0.0.2, vẫn là loopback) vẫn được phục vụ; đóng các kết nối treo thì chỗ được nhả.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(
    properties = [
        "app.limits.max-concurrent-requests-per-ip=8",
        "server.tomcat.connection-timeout=30s",
        "app.limits.json-read-timeout=60s",
        "app.rate-limit.general-per-minute=100000",
        "app.rate-limit.auth-per-minute=100000",
    ],
)
class ConcurrentRequestLimitTest : LeaveAttackTestBase() {
    @Value("\${local.server.port}") var port = 0
    @Autowired lateinit var limitFilter: ConcurrentRequestLimitFilter

    // Chờ tới khi số request đang giữ chỗ đúng bằng `expected`. Cần thiết vì: (1) hang() trả về ngay sau khi GHI request, lúc đó máy chủ chưa chắc đã nhận; nếu một
    // probe chen vào chiếm chỗ thứ 8 thì một request treo bị 429 và kết thúc, từ đó probe thấy 401 mãi (test chập chờn); (2) probe/kết nối vừa đóng của test trước
    // giữ chỗ thêm vài mili giây sau khi client đã đọc xong.
    private fun awaitActive(expected: Int) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (limitFilter.activeRequests != expected && System.nanoTime() < deadline) Thread.sleep(25)
        assertThat(limitFilter.activeRequests).describedAs("số request đang giữ chỗ").isEqualTo(expected)
    }

    @BeforeEach
    @AfterEach
    fun awaitServerIdle() = awaitActive(0)

    // Chú ý: KHÔNG viết connect(..., port) bên trong Socket().apply { }: ở đó "port" là Socket.getPort() (0), không phải cổng của server test
    private fun open(from: String? = null): Socket = Socket().also {
        it.tcpNoDelay = true
        it.soTimeout = 6000
        if (from != null) it.bind(InetSocketAddress(from, 0))
        it.connect(InetSocketAddress("127.0.0.1", port), 5000)
    }

    private fun hang(): Socket = open().also {
        it.getOutputStream().write("POST /api/auth/login HTTP/1.1\r\nHost: l\r\nContent-Type: application/json\r\nContent-Length: 20000\r\n\r\n{\"username\":\"".toByteArray())
        it.getOutputStream().flush()
    }

    // Gửi một GET thường (không token: nếu được phục vụ thì 401) và trả dòng trạng thái
    private fun probe(from: String? = null): String = open(from).use {
        it.getOutputStream().write("GET /api/classes HTTP/1.1\r\nHost: l\r\nConnection: close\r\n\r\n".toByteArray())
        it.getOutputStream().flush()
        runCatching { it.getInputStream().readNBytes(12).toString(Charsets.ISO_8859_1) }.getOrDefault("(không phản hồi)")
    }

    // Chờ tới khi probe nhận đúng `expected` (chỗ của kết nối treo được nhận/nhả cần vài chục ms)
    private fun awaitProbe(expected: String, seconds: Long = 10): String {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        var last = ""
        while (System.nanoTime() < deadline) {
            last = probe()
            if (last.startsWith(expected)) return last
            Thread.sleep(200)
        }
        return last
    }

    @Test
    fun `8 request treo cung IP thi request thu 9 nhan 429 ngay, IP khac van duoc phuc vu, dong ket noi treo thi nha cho`() {
        val hanging = List(8) { hang() }
        try {
            awaitActive(8) // cả 8 request treo đã vào được bên trong máy chủ trước khi probe đầu tiên
            val started = System.nanoTime()
            val ninth = awaitProbe("HTTP/1.1 429")
            assertThat(ninth).describedAs("request thứ 9 cùng IP phải bị 429").startsWith("HTTP/1.1 429")
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).describedAs("429 ngay, không xếp hàng chờ").isLessThan(8000)

            // IP khác (127.0.0.2) không bị ảnh hưởng
            assertThat(probe("127.0.0.2")).describedAs("IP khác vẫn được phục vụ (401 vì không có token)").startsWith("HTTP/1.1 401")
        } finally {
            hanging.forEach { runCatching { it.close() } }
        }
        // Client ngắt: luồng đang đọc thân nhận lỗi, chỗ được nhả trong finally
        assertThat(awaitProbe("HTTP/1.1 401")).describedAs("đóng các kết nối treo thì chỗ phải được nhả").startsWith("HTTP/1.1 401")
    }

    @Test
    fun `lan luot nhieu request nhanh khong ro ri cho (moi request xong la nha)`() {
        repeat(40) { assertThat(probe()).startsWith("HTTP/1.1 401") }
        awaitActive(0) // probe cuối vừa đóng có thể còn giữ chỗ vài mili giây
        val hanging = List(8) { hang() }
        try {
            awaitActive(8)
            assertThat(awaitProbe("HTTP/1.1 429")).startsWith("HTTP/1.1 429")
        } finally {
            hanging.forEach { runCatching { it.close() } }
        }
    }
}
