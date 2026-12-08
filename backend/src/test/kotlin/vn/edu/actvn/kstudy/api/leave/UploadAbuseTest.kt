package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doAnswer
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.web.multipart.MultipartFile
import vn.edu.actvn.kstudy.api.common.UploadConcurrencyFilter
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// T3 (Medium): kẻ CHƯA đăng nhập không được giữ chỗ upload. Trước đây UploadConcurrencyFilter áp cho MỌI request multipart nằm sau Spring Security; /api/auth/login là
// permitAll và DispatcherServlet phân tích multipart TRƯỚC controller, nên multipart nhỏ giọt tới /api/auth/login chiếm hết chỗ upload toàn máy chủ (mọi đơn có minh chứng bị 429).
// Sửa: multipart chỉ được nhận ở đúng POST /api/classes/{id}/leave-requests (đường khác bị 415 trước khi phân tích), và thêm trần 1 chỗ/người dùng.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = ["app.storage.max-concurrent-uploads=2", "server.tomcat.connection-timeout=20s"])
class UploadHoldByAnonymousTest : LeaveAttackTestBase() {
    @Value("\${local.server.port}") var port = 0
    @Autowired lateinit var uploadFilter: UploadConcurrencyFilter

    private val boundary = "KstudyBoundaryT3"

    // Mở kết nối thô, gửi header multipart khai thân 100000 byte và vài byte đầu, KHÔNG gửi tiếp. Trả về (socket, dòng trạng thái nếu server trả lời trong 5 giây)
    private fun partialMultipart(path: String, token: String? = null): Pair<Socket, String> {
        val socket = Socket().also { it.tcpNoDelay = true; it.soTimeout = 5000; it.connect(InetSocketAddress("127.0.0.1", port), 5000) }
        val auth = if (token != null) "Authorization: Bearer $token\r\n" else ""
        socket.getOutputStream().write(
            ("POST $path HTTP/1.1\r\nHost: l\r\n$auth" +
                "Content-Type: multipart/form-data; boundary=$boundary\r\nContent-Length: 100000\r\n\r\n--$boundary\r\nContent-Disposition: form-data; name=\"data\"; filename=\"d.json\"\r\n\r\n{\"a\":").toByteArray()
        )
        socket.getOutputStream().flush()
        val line = runCatching {
            val out = ByteArrayOutputStream()
            while (true) {
                val b = socket.getInputStream().read()
                if (b < 0 || b == '\n'.code) break
                out.write(b)
            }
            out.toString(Charsets.ISO_8859_1).trim().ifEmpty { "(đóng kết nối, không có response)" }
        }.getOrElse { "(không có response trong 5 giây)" }
        return socket to line
    }

    @Test
    fun `multipart nho giot toi api auth login (permitAll) khong giu cho upload va bi 415 ngay`() {
        val held = (1..3).map { partialMultipart("/api/auth/login") }
        try {
            held.forEach { (_, line) -> assertThat(line).describedAs("multipart tới đường không nhận multipart phải bị 415 NGAY, không chờ thân").startsWith("HTTP/1.1 415") }
            assertThat(uploadFilter.availablePermits).describedAs("kẻ chưa đăng nhập không được giữ chỗ upload").isEqualTo(2)
        } finally {
            held.forEach { runCatching { it.first.close() } }
        }
    }

    @Test
    fun `multipart toi duong khac co token hop le cung bi 415, va toi duong upload dung nhung khong co token thi 401, deu khong giu cho`() {
        val (s1, other) = partialMultipart("/api/me", student)
        val (s2, anonymous) = partialMultipart("/api/classes/$classId/leave-requests")
        try {
            assertThat(other).startsWith("HTTP/1.1 415")
            assertThat(anonymous).startsWith("HTTP/1.1 401")
            assertThat(uploadFilter.availablePermits).isEqualTo(2)
        } finally {
            runCatching { s1.close() }; runCatching { s2.close() }
        }
    }
}

// Trần 1 chỗ upload MỖI NGƯỜI DÙNG (ngoài trần toàn hệ thống): một sinh viên không chiếm hết chỗ của người khác bằng cách mở nhiều upload song song.
@TestPropertySource(properties = ["app.storage.max-concurrent-uploads=5", "app.storage.max-concurrent-uploads-per-user=1"])
class UploadPerUserLimitTest : LeaveAttackTestBase() {
    @MockitoSpyBean lateinit var storage: AttachmentStorage
    @Autowired lateinit var uploadFilter: UploadConcurrencyFilter

    private fun data(n: Long) = mapOf("reason" to reason, "leaveDate" to LocalDate.now(clock).plusDays(n).toString())

    @Test
    fun `mot nguoi dung mo 2 upload song song thi luot 2 nhan 429, nguoi khac van upload duoc, xong thi upload lai duoc`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        doAnswer { invocation ->
            if (calls.incrementAndGet() == 1) {
                entered.countDown()
                release.await(60, TimeUnit.SECONDS)
            }
            invocation.callRealMethod()
        }.`when`(storage).inspect(ArgumentMatchers.any(MultipartFile::class.java) ?: MockMultipartFile("x", ByteArray(0)))

        val pool = Executors.newSingleThreadExecutor()
        try {
            val first = pool.submit<Reply> { submit(classId, data(1), student, file("a.png", png)).reply() }
            assertThat(entered.await(30, TimeUnit.SECONDS)).describedAs("upload đầu phải vào tới bước kiểm tra tệp").isTrue()

            val second = submit(classId, data(2), student, file("b.png", png)).reply()
            assertThat(second.status).describedAs("cùng một người dùng, lượt 2 song song: ${second}").isEqualTo(429)
            assertThat(second.code).isEqualTo("RATE_LIMITED")
            assertThat(second.headers["Retry-After"]).isNotNull()
            assertThat(uploadFilter.availablePermits).describedAs("lượt 2 bị từ chối không được giữ chỗ toàn hệ thống").isEqualTo(4)

            // Người khác không bị ảnh hưởng (còn chỗ toàn hệ thống, chưa dùng chỗ của họ)
            assertThat(submit(classId, data(3), classmate, file("c.png", png)).reply().status).isEqualTo(201)

            release.countDown()
            assertThat(first.get(60, TimeUnit.SECONDS).status).isEqualTo(201)
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
        assertThat(uploadFilter.availablePermits).describedAs("nhả hết").isEqualTo(5)
        assertThat(submit(classId, data(4), student, file("d.png", png)).reply().status).describedAs("xong lượt 1 thì sinh viên upload lại được").isEqualTo(201)
    }
}
