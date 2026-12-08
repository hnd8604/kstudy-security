package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.TestPropertySource
import vn.edu.actvn.kstudy.api.common.ApiException
import vn.edu.actvn.kstudy.api.security.AuthUser
import vn.edu.actvn.kstudy.api.user.Role
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.TimeUnit

// S2: chỗ trong semaphore tải tệp phải được GIỮ cho tới khi GHI XONG response, không nhả ngay lúc trả về byte[]: client đọc chậm (slow-read) giữ mảng
// vài MB và một luồng Tomcat hàng giờ mà semaphore không giới hạn được gì (kẻ tấn công cần ít kết nối đọc chậm hơn số chỗ là chặn được mọi lượt tải).

// Mức dịch vụ (MockMvc): phiếu AttachmentDownload giữ chỗ tới khi close(), close nhiều lần chỉ nhả một lần, đường lỗi nhả ngay.
class LeaveDownloadLeaseTest : LeaveAttackTestBase() {
    @Autowired lateinit var service: LeaveRequestService

    private fun user() = AuthUser(studentId, "sv01", Role.STUDENT)

    @Test
    fun `phieu tai giu cho cho toi khi close, close nhieu lan chi nha mot lan, loi thi nha ngay`() {
        val id = createRequest(student, session(openSession()), file("a.png", png))
        val att = jdbc.queryForObject("SELECT id FROM leave_request_attachments", Long::class.java)!!
        val total = service.availableDownloadPermits
        assertThat(total).isGreaterThanOrEqualTo(2)

        val lease = service.download(id, att, user())
        assertThat(service.availableDownloadPermits).describedAs("chưa close: vẫn giữ chỗ (response chưa ghi xong)").isEqualTo(total - 1)
        assertThat(lease.bytes).isEqualTo(png)
        val second = service.download(id, att, user())
        assertThat(service.availableDownloadPermits).isEqualTo(total - 2)

        lease.close()
        lease.close()
        lease.close()
        assertThat(service.availableDownloadPermits).describedAs("close 3 lần chỉ nhả 1 chỗ").isEqualTo(total - 1)
        second.close()
        assertThat(service.availableDownloadPermits).isEqualTo(total)

        // Đường lỗi TRƯỚC khi bàn giao phiếu (không có quyền, tệp không tồn tại): nhả ngay, không rò chỗ
        repeat(total + 3) {
            assertThatThrownBy { service.download(id, att + 99, user()) }.isInstanceOf(ApiException::class.java)
            assertThatThrownBy { service.download(id + 99, att, user()) }.isInstanceOf(ApiException::class.java)
            assertThatThrownBy { service.download(id, att, AuthUser(classmateId, "sv02", Role.STUDENT)) }.isInstanceOf(ApiException::class.java)
        }
        assertThat(service.availableDownloadPermits).isEqualTo(total)
    }

    @Test
    fun `tai qua controller tra du noi dung va cho da duoc nha sau khi ghi xong`() {
        val id = createRequest(student, session(openSession()), file("a.png", png))
        val att = jdbc.queryForObject("SELECT id FROM leave_request_attachments", Long::class.java)!!
        val total = service.availableDownloadPermits

        repeat(total + 3) {
            val r = get("/api/leave-requests/$id/attachments/$att", student).andReturn().response
            assertThat(r.status).isEqualTo(200)
            assertThat(r.contentAsByteArray).isEqualTo(png)
            assertThat(r.getHeader("Content-Length")).isEqualTo(png.size.toString())
        }
        assertThat(service.availableDownloadPermits).isEqualTo(total)
    }
}

// Mức Tomcat THẬT (RANDOM_PORT): client đọc chậm. Tệp 12 MB lớn hơn bộ đệm gửi của kernel, nên khi client dừng đọc, luồng ghi bị chặn giữa chừng.
// Một chỗ tải duy nhất (max-concurrent-downloads=1) để thấy rõ chỗ có bị giữ hay không.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(
    properties = [
        "app.storage.max-concurrent-downloads=1",
        "app.storage.max-file-bytes=16777216",
        "spring.servlet.multipart.max-file-size=16MB",
        "spring.servlet.multipart.max-request-size=20MB",
        // Trần TỔNG thời gian ghi (spring.mvc.async.request-timeout lấy từ đây) và timeout không tiến triển của Tomcat, ngắn để test nhanh
        "app.storage.download-timeout=4s",
        "server.tomcat.connection-timeout=3s",
    ],
)
class LeaveDownloadSlowReaderTest : LeaveAttackTestBase() {
    @Value("\${local.server.port}") var port = 0
    @Autowired lateinit var service: LeaveRequestService

    private val big = png + ByteArray(12 * 1024 * 1024)

    private fun uploadBigFile(): String {
        val id = createRequest(student, session(openSession()), file("big.png", big))
        val att = jdbc.queryForObject("SELECT id FROM leave_request_attachments", Long::class.java)!!
        return "/api/leave-requests/$id/attachments/$att"
    }

    // Client đọc chậm: bộ đệm nhận nhỏ, gửi yêu cầu, chỉ đọc phần header + vài byte rồi DỪNG ĐỌC (không đóng kết nối)
    private fun slowClient(path: String): Socket {
        val socket = Socket().apply { receiveBufferSize = 2048; soTimeout = 30_000 }
        socket.connect(InetSocketAddress("127.0.0.1", port), 5000)
        socket.getOutputStream().write(
            ("GET $path HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer $student\r\nConnection: close\r\n\r\n").toByteArray(),
        )
        socket.getOutputStream().flush()
        val head = ByteArrayOutputStream()
        val input = socket.getInputStream()
        while (!head.toString(Charsets.ISO_8859_1).contains("\r\n\r\n")) {
            val b = input.read()
            check(b >= 0) { "server đóng kết nối trước khi gửi xong header: $head" }
            head.write(b)
        }
        assertThat(head.toString(Charsets.ISO_8859_1)).startsWith("HTTP/1.1 200")
        input.readNBytes(1000) // vài byte đầu của tệp rồi dừng
        return socket
    }

    private fun awaitPermits(expected: Int, seconds: Long): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (System.nanoTime() < deadline) {
            if (service.availableDownloadPermits == expected) return true
            Thread.sleep(50)
        }
        return service.availableDownloadPermits == expected
    }

    private fun httpGet(path: String): HttpResponse<ByteArray> = HttpClient.newHttpClient().send(
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path")).header("Authorization", "Bearer $student").GET().build(),
        HttpResponse.BodyHandlers.ofByteArray(),
    )

    @Test
    fun `client doc cham giu cho tai cho toi khi ghi xong - luot thu hai 429, client ngat thi cho duoc nha`() {
        val path = uploadBigFile()
        assertThat(service.availableDownloadPermits).isEqualTo(1)

        slowClient(path).use { socket ->
            assertThat(awaitPermits(0, 10)).describedAs("lượt tải đang ghi phải giữ chỗ duy nhất").isTrue()
            // Giữ nguyên trạng thái dừng đọc một lúc: chỗ KHÔNG được nhả (mã cũ nhả ngay lúc trả về mảng byte, trước khi ghi)
            Thread.sleep(1500)
            assertThat(service.availableDownloadPermits).describedAs("response chưa ghi xong thì chưa được nhả chỗ").isZero()

            val rejected = httpGet(path)
            assertThat(rejected.statusCode()).describedAs(String(rejected.body().take(200).toByteArray())).isEqualTo(429)
            assertThat(String(rejected.body(), Charsets.UTF_8)).contains("RATE_LIMITED")
            assertThat(service.availableDownloadPermits).describedAs("lượt bị 429 không được nhả hộ chỗ của lượt đang ghi").isZero()
        }
        // Client ngắt kết nối giữa chừng: lỗi ghi -> finally -> chỗ được nhả
        assertThat(awaitPermits(1, 20)).describedAs("client ngắt thì chỗ phải được nhả").isTrue()

        val ok = httpGet(path)
        assertThat(ok.statusCode()).isEqualTo(200)
        assertThat(ok.body()).describedAs("tải đủ nội dung sau khi chỗ được nhả").isEqualTo(big)
        assertThat(awaitPermits(1, 10)).isTrue()
    }

    @Test
    fun `client doc cham khong ngat - qua han tong thoi gian ghi thi response bi cat va cho duoc nha`() {
        val path = uploadBigFile()
        slowClient(path).use { socket ->
            assertThat(awaitPermits(0, 10)).isTrue()
            // Client vẫn mở kết nối nhưng không đọc: hết hạn ghi (download-timeout 4s + connection-timeout 3s) thì phải thoát
            assertThat(awaitPermits(1, 30)).describedAs("quá hạn ghi: luồng ghi phải thoát và nhả chỗ dù client không ngắt").isTrue()
            // Phản hồi bị cắt: client không bao giờ nhận đủ 12 MB
            var received = 1000L
            val buf = ByteArray(65536)
            val input: InputStream = socket.getInputStream()
            try {
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    received += n
                }
            } catch (e: IOException) {
                // kết nối bị đặt lại: cũng là bị cắt
            }
            assertThat(received).describedAs("response bị cắt giữa chừng").isLessThan(big.size.toLong())
        }
        assertThat(httpGet(path).statusCode()).describedAs("sau đó tải lại bình thường").isEqualTo(200)
    }
}
