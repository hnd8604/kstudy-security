package vn.edu.actvn.kstudy.api.common

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.TestPropertySource
import vn.edu.actvn.kstudy.api.leave.LeaveAttackTestBase
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.concurrent.TimeUnit

// Việc 2.4, bước 9: các giới hạn mới (T1-T3) không được chặn NHẦM request hợp lệ. Mọi test chạy Tomcat THẬT (bộ phân tích multipart tự viết của RequestBodyGuardFilter
// và bộ đếm byte chỉ lộ ra ở đó). Biên: tệp đúng giới hạn tối đa +/- 1 byte, multipart nhiều trường văn bản, tên tệp Unicode, JSON đúng 64 KB (Content-Length và chunked),
// request hợp lệ thứ 8 của một IP, thứ 9 bị 429, xong thì 200 trở lại.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(
    properties = [
        "app.limits.max-concurrent-requests-per-ip=8",
        "server.tomcat.connection-timeout=20s",
        "app.storage.max-file-bytes=5242880",
    ],
)
class ValidTrafficNotBlockedTest : LeaveAttackTestBase() {
    @Value("\${local.server.port}") var port = 0
    @Autowired lateinit var limitFilter: ConcurrentRequestLimitFilter

    private val boundary = "KstudyValidB0undary"
    private var nextDay = 1L

    private fun awaitActive(expected: Int) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (limitFilter.activeRequests != expected && System.nanoTime() < deadline) Thread.sleep(25)
        assertThat(limitFilter.activeRequests).isEqualTo(expected)
    }

    @BeforeEach
    @AfterEach
    fun awaitIdle() = awaitActive(0)

    private fun dataJson() = """{"reason":"Em bị ốm, có giấy bệnh viện","leaveDate":"${LocalDate.now(clock).plusDays(nextDay++)}"}"""

    private class Part(val name: String, val filename: String?, val contentType: String?, val bytes: ByteArray)

    private fun text(name: String, value: String) = Part(name, null, null, value.toByteArray())

    private fun build(parts: List<Part>): ByteArray {
        val out = ByteArrayOutputStream()
        parts.forEach {
            out.write("--$boundary\r\nContent-Disposition: form-data; name=\"${it.name}\"".toByteArray())
            if (it.filename != null) out.write("; filename=\"${it.filename}\"".toByteArray())
            out.write("\r\n".toByteArray())
            if (it.contentType != null) out.write("Content-Type: ${it.contentType}\r\n".toByteArray())
            out.write("\r\n".toByteArray())
            out.write(it.bytes)
            out.write("\r\n".toByteArray())
        }
        out.write("--$boundary--\r\n".toByteArray())
        return out.toByteArray()
    }

    private fun upload(parts: List<Part>, from: String): RawResponse {
        val body = build(parts)
        RawConnection.open(port, from = from, soTimeoutMillis = 30_000).use { c ->
            c.send(
                "POST /api/classes/$classId/leave-requests HTTP/1.1\r\nHost: l\r\nAuthorization: Bearer $student\r\nConnection: close\r\n" +
                    "Content-Type: multipart/form-data; boundary=$boundary\r\nContent-Length: ${body.size}\r\n\r\n"
            )
            runCatching { c.send(body) } // nếu bị từ chối sớm, server đóng trước khi gửi hết: vẫn đọc response
            return c.readResponse() ?: error("không nhận được response")
        }
    }

    private fun dataPart() = Part("data", "d.json", "application/json", dataJson().toByteArray())

    private fun png(size: Int) = png + ByteArray(size - png.size) { 7 }

    @Test
    fun `tep dung bang gioi han toi da 5 MB duoc nhan (201), them mot byte thi 413 FILE_TOO_LARGE`() {
        val max = 5 * 1024 * 1024
        val ok = upload(listOf(dataPart(), Part("files", "max.png", "image/png", png(max))), "127.0.0.31")
        assertThat(ok.status).describedAs(ok.toString()).isEqualTo(201)
        val oneByteLess = upload(listOf(dataPart(), Part("files", "min1.png", "image/png", png(max - 1))), "127.0.0.31")
        assertThat(oneByteLess.status).describedAs(oneByteLess.toString()).isEqualTo(201)
        val over = upload(listOf(dataPart(), Part("files", "over.png", "image/png", png(max + 1))), "127.0.0.31")
        assertThat(over.status).describedAs(over.toString()).isEqualTo(413)
        assertThat(JsonPath.read<String>(over.body, "$.code")).isEqualTo("FILE_TOO_LARGE")
    }

    @Test
    fun `multipart co nhieu truong van ban la va 3 tep van duoc nhan, truong la bi bo qua`() {
        val parts = listOf(dataPart(), text("ghichu", "thừa"), text("x1", "1"), text("x2", "2"), text("x3", "3"), text("x4", "4"), text("x5", "5"),
            Part("files", "a.png", "image/png", png(2000)), Part("files", "b.pdf", "application/pdf", pdf), Part("files", "c.jpg", "image/jpeg", jpeg))
        assertThat(parts).hasSize(10) // đúng trần số phần (MAX_PARTS = 10)
        val r = upload(parts, "127.0.0.32")
        assertThat(r.status).describedAs(r.toString()).isEqualTo(201)
        assertThat(JsonPath.read<Int>(r.body, "$.attachments.length()")).isEqualTo(3)
    }

    @Test
    fun `11 phan thi bi tu choi bang 4xx co ma loi (khong 500, khong lo ngoai le)`() {
        val parts = listOf(dataPart()) + (1..10).map { text("x$it", "$it") }
        val r = upload(parts, "127.0.0.33")
        assertThat(r.status).describedAs(r.toString()).isBetween(400, 499)
        assertThat(r.body).doesNotContain("Exception", "org.apache", "FileUpload")
        assertThat(JsonPath.read<String>(r.body, "$.code")).isNotBlank()
        assertThat(count("SELECT count(*) FROM leave_requests")).isZero()
    }

    @Test
    fun `ten tep Unicode (tieng Viet, CJK, ky hieu) duoc nhan, chu giu nguyen, ky hieu bi lam sach`() {
        val name = "đơn xin nghỉ 日本語 ✓.png"
        val r = upload(listOf(dataPart(), Part("files", name, "image/png", png(3000))), "127.0.0.34")
        assertThat(r.status).describedAs(r.toString()).isEqualTo(201)
        // Chữ Unicode (tiếng Việt, CJK) giữ nguyên; ký tự ký hiệu (✓) bị làm sạch theo AttachmentStorage.sanitizeName rồi cắt ở cuối tên
        assertThat(JsonPath.read<String>(r.body, "$.attachments[0].fileName")).isEqualTo("đơn xin nghỉ 日本語.png")
        assertThat(JsonPath.read<String>(r.body, "$.attachments[0].contentType")).isEqualTo("image/png")
    }

    // Thân JSON đúng 64 KB: phần đệm là khoảng trắng trong mảng `pad` (không chuỗi nào dài quá giới hạn Jackson)
    private fun exactLoginJson(length: Int): String {
        val head = """{"username":"sv01","password":"$PASSWORD","pad":["""
        val filler = " ".repeat(length - head.length - 2)
        return (head + filler + "]}").also { assertThat(it.toByteArray().size).isEqualTo(length) }
    }

    private fun chunkedLogin(json: String): RawResponse =
        RawConnection.open(port, from = "127.0.0.35", soTimeoutMillis = 15_000).use { c ->
            c.send("POST /api/auth/login HTTP/1.1\r\nHost: l\r\nConnection: close\r\nContent-Type: application/json\r\nTransfer-Encoding: chunked\r\n\r\n")
            val bytes = json.toByteArray()
            var offset = 0
            runCatching {
                while (offset < bytes.size) {
                    val n = minOf(8192, bytes.size - offset)
                    c.send("%x\r\n".format(n))
                    c.send(bytes.copyOfRange(offset, offset + n))
                    c.send("\r\n")
                    offset += n
                }
                c.send("0\r\n\r\n")
            }
            c.readResponse() ?: error("không nhận được response")
        }

    private fun contentLengthLogin(json: String): RawResponse =
        RawConnection.open(port, from = "127.0.0.36", soTimeoutMillis = 15_000).use { c ->
            c.post("/api/auth/login", json, extraHeaders = "Connection: close\r\n")
            c.readResponse() ?: error("không nhận được response")
        }

    @Test
    fun `JSON dung 65536 byte qua duoc voi Content-Length, 65537 byte thi 413, chunked bi 411 o moi kich thuoc`() {
        assertThat(contentLengthLogin(exactLoginJson(65_536)).status).describedAs("Content-Length = 65536").isEqualTo(200)
        assertThat(contentLengthLogin(exactLoginJson(65_537)).status).describedAs("Content-Length = 65537").isEqualTo(413)
        // U1 (bước 10): Transfer-Encoding: chunked không còn được nhận (OkHttp luôn gửi Content-Length cho JSON), nên cả thân đúng trần lẫn quá trần đều 411
        assertThat(chunkedLogin(exactLoginJson(65_536)).status).describedAs("chunked, đúng 65536 byte").isEqualTo(411)
        assertThat(chunkedLogin(exactLoginJson(65_537)).status).describedAs("chunked, 65537 byte").isEqualTo(411)
    }

    private fun login(from: String): RawResponse =
        RawConnection.open(port, from = from).use { c ->
            c.post("/api/auth/login", """{"username":"sv01","password":"$PASSWORD"}""", extraHeaders = "Connection: close\r\n")
            c.readResponse() ?: error("không nhận được response")
        }

    @Test
    fun `request hop le thu 8 cua mot IP van qua, thu 9 bi 429, tra cho thi lai 200`() {
        val ip = "127.0.0.37"
        val hanging = ArrayList<RawConnection>()
        try {
            repeat(7) { hanging += RawConnection.open(port, from = ip).also { it.postPartial("/api/auth/login", declared = 20_000) } }
            awaitActive(7)
            val eighth = login(ip)
            assertThat(eighth.status).describedAs("request thứ 8: $eighth").isEqualTo(200)

            hanging += RawConnection.open(port, from = ip).also { it.postPartial("/api/auth/login", declared = 20_000) }
            awaitActive(8)
            val ninth = login(ip)
            assertThat(ninth.status).describedAs("request thứ 9: $ninth").isEqualTo(429)
            assertThat(JsonPath.read<String>(ninth.body, "$.code")).isEqualTo("RATE_LIMITED")
        } finally {
            hanging.forEach { it.close() }
        }
        awaitActive(0)
        assertThat(login(ip).status).describedAs("nhả hết thì trở lại 200").isEqualTo(200)
    }

    // Thân JSON còn thừa ít byte sau phần ứng dụng đọc. drainSmallLeftover đã bị xóa ở bước 10 (đo: bỏ nó không làm response cụt hay mất kết nối; xem BodyAfterRejectionTest),
    // test này giữ vai trò lưới hồi quy cho triệu chứng đó (response cụt, kết nối không dùng lại được) nếu Tomcat đổi cách xử lý.
    @Test
    fun `than hop le con du it byte chua doc (khoang trang cuoi) van nhan tron response va dung lai duoc ket noi`() {
        val json = """{"username":"sv01","password":"$PASSWORD"}""" + " ".repeat(10_000)
        RawConnection.open(port, from = "127.0.0.38", soTimeoutMillis = 15_000).use { c ->
            c.post("/api/auth/login", json)
            val first = c.readResponse()
            assertThat(first).describedAs("phải nhận được response").isNotNull()
            assertThat(first!!.status).describedAs(first.toString()).isEqualTo(200)
            assertThat(JsonPath.read<String>(first.body, "$.accessToken")).describedAs("thân response phải đủ, không bị cụt").isNotBlank()
            // Kết nối còn dùng lại được (không bị đóng giữa chừng)
            c.get("/api/me", close = true)
            assertThat(c.readResponse()?.status).describedAs("request thứ hai trên cùng kết nối").isEqualTo(401)
        }
    }
}
