package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.TestPropertySource
import vn.edu.actvn.kstudy.api.common.RawConnection
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

// U3 (bước 10): RequestBodyGuardFilter chỉ kiểm tiền tố "multipart/", còn GuardedRequest.getParts() chỉ tự phân tích (có hạn thời gian) khi loại là multipart/form-data;
// với multipart/mixed (spring.servlet.multipart.strict-servlet-compliance = false) nó gọi super.getParts() nên Tomcat đọc thẳng luồng kết nối, KHÔNG qua bộ đếm byte và hạn
// tổng 90 giây: một sinh viên đã đăng nhập gửi multipart/mixed nhỏ giọt giữ một luồng và một chỗ upload (toàn hệ thống chỉ có 2) lâu hơn hạn, và hai tài khoản làm mọi đơn nghỉ bị 429.
// Sửa: chỉ nhận ĐÚNG multipart/form-data, loại khác 415 ngay (không đọc thân); getParts() không bao giờ gọi super.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(
    properties = [
        "server.tomcat.connection-timeout=2s",
        "app.storage.max-concurrent-uploads=2",
        "app.limits.multipart-read-timeout=3s",
    ],
)
class MultipartMixedRejectedTest : LeaveAttackTestBase() {
    @Value("\${local.server.port}") var port = 0

    private val boundary = "KstudyMixed7MA4YWx"

    private fun body(): String =
        "--$boundary\r\nContent-Disposition: form-data; name=\"data\"\r\nContent-Type: application/json\r\n\r\n" +
            "{\"reason\":\"Em bị sốt\",\"leaveDate\":\"2026-12-05\"}\r\n--$boundary--\r\n"

    private fun sendTyped(contentType: String, token: String = student): RawConnection {
        val c = RawConnection.open(port, from = "127.0.0.41")
        val payload = body()
        c.send(
            "POST /api/classes/$classId/leave-requests HTTP/1.1\r\nHost: l\r\nAuthorization: Bearer $token\r\n" +
                "Content-Type: $contentType\r\nContent-Length: ${payload.toByteArray().size}\r\n\r\n$payload"
        )
        return c
    }

    @Test
    fun `chi multipart form-data duoc nhan, moi loai multipart khac toi duong nop don bi 415 MULTIPART_NOT_ALLOWED`() {
        val rejected = listOf(
            "multipart/mixed; boundary=$boundary", "MULTIPART/Mixed; boundary=$boundary", "multipart/related; boundary=$boundary",
            "multipart/alternative; boundary=$boundary", "multipart/byteranges; boundary=$boundary", "multipart/form-datax; boundary=$boundary",
            "multipart/; boundary=$boundary", "multipart/mixed",
        )
        rejected.forEach { type ->
            sendTyped(type).use { c ->
                val r = c.readResponse()
                assertThat(r?.status).describedAs("Content-Type: $type -> $r").isEqualTo(415)
                assertThat(r!!.body).contains("\"code\":\"MULTIPART_NOT_ALLOWED\"")
                assertThat(r.header("Connection")).isEqualTo("close")
            }
        }
        assertThat(count("SELECT count(*) FROM leave_requests")).describedAs("không có đơn nào được tạo từ multipart/mixed").isEqualTo(0)
        assertThat(filesOnDisk()).isEmpty()
    }

    @Test
    fun `multipart form-data hop le (ke ca ghi hoa va khoang trang truoc dau cham phay) van duoc nhan`() {
        listOf("multipart/form-data; boundary=$boundary", "Multipart/Form-Data; boundary=$boundary", "multipart/form-data ; boundary=$boundary").forEach { type ->
            sendTyped(type).use { c ->
                val r = c.readResponse()
                assertThat(r?.status).describedAs("Content-Type: $type -> $r").isEqualTo(201)
            }
            // mỗi sinh viên tối đa 1 đơn chờ cho cùng ngày: dọn để vòng sau không bị 409
            jdbc.execute("TRUNCATE leave_request_attachments, leave_requests RESTART IDENTITY CASCADE")
        }
    }

    @Test
    fun `multipart mixed nho giot khong giu duoc luong va cho upload, bi 415 va dong ngay thay vi den han`() {
        val c = RawConnection.open(port, from = "127.0.0.42", soTimeoutMillis = 100)
        c.use {
            // Header khai thân lớn rồi nhỏ giọt: trước khi sửa Tomcat đọc thẳng luồng gốc (không hạn tổng), kết nối sống tới hết Content-Length hoặc hết thời gian của kẻ gửi
            it.send(
                "POST /api/classes/$classId/leave-requests HTTP/1.1\r\nHost: l\r\nAuthorization: Bearer $student\r\n" +
                    "Content-Type: multipart/mixed; boundary=$boundary\r\nContent-Length: 1000000\r\n\r\n--$boundary\r\nContent-Disposition: form-data; name=\"data\"\r\n\r\n"
            )
            val start = System.nanoTime()
            var closedAfter: Long? = null
            var received = StringBuilder()
            val input = it.socket.getInputStream()
            while (TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 12_000 && closedAfter == null) {
                runCatching { it.send("a") }.onFailure { closedAfter = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) }
                val next = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) + 1000
                while (TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < next && closedAfter == null) {
                    try {
                        val b = input.read()
                        if (b < 0) closedAfter = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) else received.append(b.toChar())
                    } catch (e: SocketTimeoutException) {
                        // chưa có gì
                    } catch (e: java.io.IOException) {
                        closedAfter = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                    }
                }
            }
            assertThat(received.toString()).describedAs("phải nhận 415 trước khi bị đóng").startsWith("HTTP/1.1 415")
            assertThat(closedAfter).describedAs("server phải đóng kết nối ngay (415), không giữ tới hết 12 giây").isNotNull()
            assertThat(closedAfter!!).isLessThanOrEqualTo(3_000)
        }
    }
}
