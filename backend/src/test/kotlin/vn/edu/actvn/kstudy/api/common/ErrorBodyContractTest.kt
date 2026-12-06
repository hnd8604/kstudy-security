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
import java.util.concurrent.TimeUnit

// Việc 2.3, bước 9: các mã lỗi MỚI của bước 8 (408, 413, 415, 429 từ ba bộ lọc khác nhau) phải trả đúng thân lỗi JSON theo docs/api-contract.md
// ({"code": "...", "message": "..."} với thông báo tiếng Việt) và KHÔNG lộ stack trace, tên lớp, tên gói hay đường dẫn tệp. Các bộ lọc tự ghi response bằng tay (không qua
// GlobalExceptionHandler) nên dễ lệch định dạng so với phần còn lại của API: test này đo cả bốn nguồn 429, hai nguồn 413, 415, 408 trên Tomcat THẬT.
// 409 UPDATE_CONFLICT có test riêng (AccountUpdateOrderingTest) vì cần dựng xen kẽ tất định.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(
    properties = [
        "app.limits.max-concurrent-requests-per-ip=8",
        "app.limits.json-read-timeout=2s",
        "server.tomcat.connection-timeout=20s",
        "app.rate-limit.general-per-minute=3",
        "app.storage.max-concurrent-uploads=2",
        "app.storage.max-concurrent-uploads-per-user=1",
        "app.storage.max-file-bytes=5242880",
    ],
)
class ErrorBodyContractTest : LeaveAttackTestBase() {
    @Value("\${local.server.port}") var port = 0
    @Autowired lateinit var limitFilter: ConcurrentRequestLimitFilter
    @Autowired lateinit var uploadFilter: UploadConcurrencyFilter

    private fun awaitActive(expected: Int) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (limitFilter.activeRequests != expected && System.nanoTime() < deadline) Thread.sleep(25)
        assertThat(limitFilter.activeRequests).isEqualTo(expected)
    }

    @BeforeEach
    @AfterEach
    fun awaitIdle() = awaitActive(0)

    private val leaks = listOf(
        "Exception", "stackTrace", "stacktrace", "\tat ", "at vn.", "at org.", "at java.", "at jakarta.", "org.springframework", "org.apache", "java.lang", "java.io",
        "jakarta.", "tools.jackson", "com.fasterxml", "hibernate", "postgres", ".kt:", ".java:", "GlobalExceptionHandler", "RequestBodyGuardFilter",
    )

    // Thân lỗi đúng hợp đồng: JSON có đúng `code` và `message` (không có trường lạ như trace/exception/path), thông báo tiếng Việt có dấu, không lộ nội bộ
    private fun assertCleanError(r: RawResponse, status: Int, code: String) {
        assertThat(r.status).describedAs(r.toString()).isEqualTo(status)
        assertThat(r.header("Content-Type")).describedAs("Content-Type của $r").startsWith("application/json")
        val parsed = JsonPath.read<Map<String, Any?>>(r.body, "$")
        // Hợp đồng (docs/api-contract.md): chỉ code + message; "fields" CHỈ có ở VALIDATION_FAILED (bước 10: không còn "fields": null ở mọi lỗi khác)
        assertThat(parsed.keys).describedAs("trường của thân lỗi ${r.body}").containsExactlyInAnyOrder("code", "message")
        assertThat(r.body).describedAs("không có khóa fields (kể cả null)").doesNotContain("\"fields\"")
        assertThat(parsed["code"]).isEqualTo(code)
        val message = parsed["message"] as String
        assertThat(message).describedAs("thông báo phải bằng tiếng Việt có dấu").containsPattern("[àáảãạăằắẳẵặâầấẩẫậèéẻẽẹêềếểễệìíỉĩịòóỏõọôồốổỗộơờớởỡợùúủũụưừứửữựỳýỷỹỵđ]")
        assertThat(r.body).describedAs("không được lộ chi tiết nội bộ").doesNotContain(*leaks.toTypedArray())
        assertThat(r.headers.keys.map { it.lowercase() }).doesNotContain("x-powered-by", "x-application-context")
    }

    @Test
    fun `400 VALIDATION_FAILED co fields la doi tuong ten truong va ly do, cac loi khac khong co fields`() {
        RawConnection.open(port, from = "127.0.0.27").use { c ->
            c.post("/api/auth/login", """{"username":"","password":""}""")
            val r = c.readResponse()!!
            assertThat(r.status).describedAs(r.toString()).isEqualTo(400)
            val parsed = JsonPath.read<Map<String, Any?>>(r.body, "$")
            assertThat(parsed["code"]).isEqualTo("VALIDATION_FAILED")
            assertThat(parsed.keys).containsExactlyInAnyOrder("code", "message", "fields")
            assertThat(parsed["fields"] as Map<*, *>).isNotEmpty
        }
        RawConnection.open(port, from = "127.0.0.28").use { c ->
            c.post("/api/auth/login", """{"username":"khong-co-ai","password":"SaiMatKhau-1"}""")
            val r = c.readResponse()!!
            assertThat(r.status).isEqualTo(401)
            assertThat(r.body).describedAs("401 do ứng dụng trả cũng không có fields: ${r.body}").doesNotContain("\"fields\"")
        }
    }

    @Test
    fun `413 BODY_TOO_LARGE tu bo loc kich thuoc (Content-Length) - dung hop dong, kem Connection close`() {
        RawConnection.open(port, from = "127.0.0.21").use { c ->
            c.postPartial("/api/auth/login", declared = 1_048_576)
            val r = c.readResponse()!!
            assertCleanError(r, 413, "BODY_TOO_LARGE")
            assertThat(r.header("Connection")).isEqualTo("close")
        }
    }

    @Test
    fun `413 BODY_TOO_LARGE tu Jackson (chuoi 20000 ky tu) - cung dinh dang, khong lo ten lop Jackson`() {
        RawConnection.open(port, from = "127.0.0.22").use { c ->
            c.post("/api/auth/login", """{"username":"${"a".repeat(20_000)}","password":"x"}""")
            val r = c.readResponse()!!
            assertCleanError(r, 413, "BODY_TOO_LARGE")
            assertThat(r.header("Connection")).isEqualTo("close")
        }
    }

    @Test
    fun `413 FILE_TOO_LARGE khi tep vuot gioi han - dung hop dong`() {
        val boundary = "KstudyErr413"
        val big = png + ByteArray(5 * 1024 * 1024 + 1 - png.size) { 7 }
        val body = multipartBody(boundary, """{"reason":"Em ốm","leaveDate":"${java.time.LocalDate.now(clock).plusDays(1)}"}""", "a.png", "image/png", big)
        RawConnection.open(port, from = "127.0.0.23", soTimeoutMillis = 20_000).use { c ->
            c.send(
                "POST /api/classes/$classId/leave-requests HTTP/1.1\r\nHost: l\r\nAuthorization: Bearer $student\r\nContent-Type: multipart/form-data; boundary=$boundary\r\nContent-Length: ${body.size}\r\n\r\n"
            )
            runCatching { c.send(body) } // server có thể đóng sớm khi đã từ chối
            val r = c.readResponse()!!
            assertCleanError(r, 413, "FILE_TOO_LARGE")
        }
    }

    @Test
    fun `415 MULTIPART_NOT_ALLOWED - dung hop dong, kem Connection close`() {
        RawConnection.open(port, from = "127.0.0.24").use { c ->
            c.send("POST /api/me HTTP/1.1\r\nHost: l\r\nContent-Type: multipart/form-data; boundary=x\r\nContent-Length: 100\r\n\r\n--x")
            val r = c.readResponse()!!
            assertCleanError(r, 415, "MULTIPART_NOT_ALLOWED")
            assertThat(r.header("Connection")).isEqualTo("close")
        }
    }

    @Test
    fun `408 REQUEST_TIMEOUT khi gui than qua cham - dung hop dong, kem Connection close`() {
        RawConnection.open(port, from = "127.0.0.25").use { c ->
            c.postPartial("/api/auth/login", declared = 200)
            val sender = Thread { runCatching { repeat(8) { c.send("a"); Thread.sleep(400) } } }.also { it.isDaemon = true; it.start() }
            val r = c.readResponse()!!
            sender.join(6000)
            assertCleanError(r, 408, "REQUEST_TIMEOUT")
            assertThat(r.header("Connection")).isEqualTo("close")
        }
    }

    @Test
    fun `429 RATE_LIMITED tu RateLimitFilter - dung hop dong va co Retry-After la so giay trong 1 phut`() {
        val ip = "127.0.0.26"
        repeat(3) { RawConnection.open(port, from = ip).use { c -> c.get("/api/classes"); assertThat(c.readResponse()!!.status).isEqualTo(401) } }
        RawConnection.open(port, from = ip).use { c ->
            c.get("/api/classes")
            val r = c.readResponse()!!
            assertCleanError(r, 429, "RATE_LIMITED")
            assertThat(r.header("Retry-After")!!.toInt()).isBetween(1, 60)
        }
    }

    @Test
    fun `429 RATE_LIMITED tu ConcurrentRequestLimitFilter - dung hop dong va Retry-After 1`() {
        val ip = "127.0.0.27"
        val hanging = List(8) { RawConnection.open(port, from = ip).also { it.postPartial("/api/auth/login", declared = 20_000) } }
        try {
            awaitActive(8)
            RawConnection.open(port, from = ip).use { c ->
                c.get("/api/me")
                val r = c.readResponse()!!
                assertCleanError(r, 429, "RATE_LIMITED")
                assertThat(r.header("Retry-After")).isEqualTo("1")
            }
        } finally {
            hanging.forEach { it.close() }
        }
    }

    @Test
    fun `429 RATE_LIMITED tu UploadConcurrencyFilter (1 upload moi nguoi) - dung hop dong va Retry-After 3`() {
        val boundary = "KstudyErr429"
        val held = RawConnection.open(port, from = "127.0.0.28")
        try {
            held.send(
                "POST /api/classes/$classId/leave-requests HTTP/1.1\r\nHost: l\r\nAuthorization: Bearer $student\r\nContent-Type: multipart/form-data; boundary=$boundary\r\nContent-Length: 100000\r\n\r\n" +
                    "--$boundary\r\nContent-Disposition: form-data; name=\"data\"; filename=\"d.json\"\r\nContent-Type: application/json\r\n\r\n{\"reason\":\""
            )
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (uploadFilter.availablePermits != 1 && System.nanoTime() < deadline) Thread.sleep(25)
            assertThat(uploadFilter.availablePermits).describedAs("upload treo phải đang giữ 1/2 chỗ").isEqualTo(1)

            RawConnection.open(port, from = "127.0.0.29").use { c ->
                val body = multipartBody(boundary, """{"reason":"Em ốm","leaveDate":"${java.time.LocalDate.now(clock).plusDays(2)}"}""", "a.png", "image/png", png)
                c.send(
                    "POST /api/classes/$classId/leave-requests HTTP/1.1\r\nHost: l\r\nAuthorization: Bearer $student\r\nContent-Type: multipart/form-data; boundary=$boundary\r\nContent-Length: ${body.size}\r\n\r\n"
                )
                c.send(body)
                val r = c.readResponse()!!
                assertCleanError(r, 429, "RATE_LIMITED")
                assertThat(r.header("Retry-After")).isEqualTo("3")
            }
        } finally {
            held.close()
        }
    }

    private fun multipartBody(boundary: String, dataJson: String, fileName: String, fileType: String, fileBytes: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write("--$boundary\r\nContent-Disposition: form-data; name=\"data\"; filename=\"d.json\"\r\nContent-Type: application/json\r\n\r\n$dataJson".toByteArray())
        out.write("\r\n--$boundary\r\nContent-Disposition: form-data; name=\"files\"; filename=\"$fileName\"\r\nContent-Type: $fileType\r\n\r\n".toByteArray())
        out.write(fileBytes)
        out.write("\r\n--$boundary--\r\n".toByteArray())
        return out.toByteArray()
    }
}
