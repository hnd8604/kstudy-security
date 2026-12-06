package vn.edu.actvn.kstudy.api.common

import jakarta.servlet.FilterChain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.context.TestPropertySource
import vn.edu.actvn.kstudy.api.IntegrationTest

// RequestBodyGuardFilter gọi trực tiếp (bean thật, request/response giả, KHÔNG qua Tomcat và KHÔNG qua Jackson). Lý do tách riêng: ở mức HTTP, lớp phòng thủ thứ hai của
// Jackson (maxDocumentLength = max-body-bytes) cũng cắt thân JSON dài quá trần, nên mutation "bỏ nhánh đếm byte chunked của bộ lọc" hay "bỏ kiểm tra Content-Length multipart"
// vẫn xanh ở mọi test HTTP. Ở đây chain chỉ đọc thô luồng byte nên chỉ bộ lọc mới có thể chặn.
@TestPropertySource(properties = ["app.limits.max-body-bytes=65536"])
class RequestBodyGuardFilterTest : IntegrationTest() {
    @Autowired lateinit var guard: RequestBodyGuardFilter

    // Request "không khai độ dài": có thân nhưng KHÔNG khai Content-Length (-1). Từ U1, header Transfer-Encoding bị bộ lọc từ chối 411 (xem các test 411 bên dưới), nên ở đây
    // KHÔNG đặt header đó: ta kiểm lớp đếm byte của bộ lọc, lớp phòng thủ khi bất kỳ đường nào vẫn đưa vào thân không biết trước độ dài
    private fun chunked(path: String, size: Int, contentType: String = "application/json") = object : MockHttpServletRequest("POST", path) {
        override fun getContentLengthLong(): Long = -1
        override fun getContentLength(): Int = -1
    }.apply {
        this.contentType = contentType
        setContent(ByteArray(size) { 'a'.code.toByte() })
    }

    private class Outcome(val response: MockHttpServletResponse, val chainCalled: Boolean, val bytesRead: Int, val readFailure: Throwable?)

    // Chain đọc hết thân bằng getInputStream (hoặc getReader nếu useReader) và ghi nhận số byte đã đọc, lỗi (nếu có) được ném ra khỏi chain như ứng dụng thật
    private fun run(request: MockHttpServletRequest, useReader: Boolean = false): Outcome {
        val response = MockHttpServletResponse()
        var called = false
        var read = 0
        var failure: Throwable? = null
        val chain = FilterChain { req, _ ->
            called = true
            try {
                if (useReader) {
                    val buffer = CharArray(4096)
                    while (true) { val n = req.reader.read(buffer); if (n < 0) break; read += n }
                } else {
                    val buffer = ByteArray(4096)
                    while (true) { val n = req.inputStream.read(buffer); if (n < 0) break; read += n }
                }
            } catch (e: Throwable) {
                failure = e
                throw e
            }
        }
        guard.doFilter(request, response, chain)
        return Outcome(response, called, read, failure)
    }

    @Test
    fun `than chunked (khong Content-Length) vuot tran bi cat khi doc, bo loc tra 413 BODY_TOO_LARGE kem Connection close`() {
        val o = run(chunked("/api/auth/login", 70_000))
        assertThat(o.readFailure).describedAs("luồng đọc phải ném BodyTooLargeException").isInstanceOf(BodyTooLargeException::class.java)
        assertThat(o.bytesRead).describedAs("chỉ đọc được tới trần, không đọc hết 70000 byte").isLessThanOrEqualTo(65_536)
        assertThat(o.response.status).isEqualTo(413)
        assertThat(o.response.contentAsString).contains("\"code\":\"BODY_TOO_LARGE\"")
        assertThat(o.response.getHeader("Connection")).isEqualTo("close")
    }

    @Test
    fun `than chunked dung bang tran 65536 byte doc het, khong loi`() {
        val o = run(chunked("/api/auth/login", 65_536))
        assertThat(o.readFailure).isNull()
        assertThat(o.bytesRead).isEqualTo(65_536)
        assertThat(o.response.status).isEqualTo(200)
    }

    @Test
    fun `than chunked 65537 byte bi cat, doc bang getReader cung bi cat`() {
        assertThat(run(chunked("/api/auth/login", 65_537)).readFailure).isInstanceOf(BodyTooLargeException::class.java)
        val viaReader = run(chunked("/api/auth/login", 70_000), useReader = true)
        assertThat(viaReader.readFailure).isInstanceOf(BodyTooLargeException::class.java)
        assertThat(viaReader.bytesRead).isLessThanOrEqualTo(65_536)
        assertThat(viaReader.response.status).isEqualTo(413)
    }

    @Test
    fun `khai Content-Length lon hon tran thi 413 ngay, chain khong duoc goi`() {
        val request = MockHttpServletRequest("POST", "/api/auth/login").apply { contentType = "application/json"; setContent(ByteArray(65_537)) }
        val o = run(request)
        assertThat(o.chainCalled).isFalse()
        assertThat(o.response.status).isEqualTo(413)
        assertThat(o.response.contentAsString).contains("BODY_TOO_LARGE")
        assertThat(o.response.getHeader("Connection")).isEqualTo("close")
    }

    @Test
    fun `khai Content-Length dung bang tran thi qua`() {
        val request = MockHttpServletRequest("POST", "/api/auth/login").apply { contentType = "application/json"; setContent(ByteArray(65_536)) }
        val o = run(request)
        assertThat(o.chainCalled).isTrue()
        assertThat(o.bytesRead).isEqualTo(65_536)
        assertThat(o.response.status).isEqualTo(200)
    }

    @Test
    fun `multipart toi duong khong nhan multipart bi 415 ngay, chain khong duoc goi, ke ca khong khai do dai`() {
        val request = chunked("/api/auth/login", 100, "multipart/form-data; boundary=x")
        val o = run(request)
        assertThat(o.chainCalled).isFalse()
        assertThat(o.response.status).isEqualTo(415)
        assertThat(o.response.contentAsString).contains("MULTIPART_NOT_ALLOWED")
    }

    @Test
    fun `Transfer-Encoding chunked bi 411 LENGTH_REQUIRED ngay, chain khong duoc goi, ke ca GET va moi duong dan`() {
        listOf("/api/auth/login" to "POST", "/api/classes" to "POST", "/api/me" to "GET").forEach { (path, method) ->
            val request = MockHttpServletRequest(method, path).apply { contentType = "application/json"; addHeader("Transfer-Encoding", "chunked") }
            val o = run(request)
            assertThat(o.chainCalled).describedAs(path).isFalse()
            assertThat(o.response.status).describedAs(path).isEqualTo(411)
            assertThat(o.response.contentAsString).contains("LENGTH_REQUIRED")
            assertThat(o.response.getHeader("Connection")).isEqualTo("close")
        }
    }

    @Test
    fun `multipart khong phai form-data toi duong nop don bi 415, chain khong duoc goi`() {
        listOf("multipart/mixed; boundary=x", "multipart/related; boundary=x", "multipart/form-datax; boundary=x").forEach { type ->
            val request = MockHttpServletRequest("POST", "/api/classes/12/leave-requests").apply {
                contentType = type
                setContent("--x--\r\n".toByteArray())
            }
            val o = run(request)
            assertThat(o.chainCalled).describedAs(type).isFalse()
            assertThat(o.response.status).describedAs(type).isEqualTo(415)
            assertThat(o.response.contentAsString).contains("MULTIPART_NOT_ALLOWED")
        }
    }

    @Test
    fun `getParts khong bao gio uy quyen cho Tomcat, request khong phai multipart form-data nem ServletException`() {
        val request = MockHttpServletRequest("POST", "/api/auth/login").apply { contentType = "application/json"; setContent(ByteArray(10)) }
        val response = MockHttpServletResponse()
        var failure: Throwable? = null
        guard.doFilter(request, response, FilterChain { req, _ ->
            failure = runCatching { (req as jakarta.servlet.http.HttpServletRequest).parts }.exceptionOrNull()
        })
        assertThat(failure).describedAs("getParts() của request không phải multipart/form-data không được đi tới Tomcat").isInstanceOf(jakarta.servlet.ServletException::class.java)
    }

    @Test
    fun `multipart khai do dai vuot tran 17 MB cua ca request bi 413 FILE_TOO_LARGE ngay, khong doc than`() {
        val request = object : MockHttpServletRequest("POST", "/api/classes/1/leave-requests") {
            override fun getContentLengthLong(): Long = 18_000_000
            override fun getContentLength(): Int = 18_000_000
        }.apply { contentType = "multipart/form-data; boundary=x" }
        val o = run(request)
        assertThat(o.chainCalled).isFalse()
        assertThat(o.response.status).isEqualTo(413)
        assertThat(o.response.contentAsString).contains("FILE_TOO_LARGE")
    }

    @Test
    fun `multipart dung duong dan upload va do dai hop le thi qua, khong bi chan nham`() {
        val request = MockHttpServletRequest("POST", "/api/classes/12/leave-requests").apply {
            contentType = "multipart/form-data; boundary=x"
            setContent("--x--\r\n".toByteArray())
        }
        val o = run(request)
        assertThat(o.chainCalled).isTrue()
        assertThat(o.response.status).isEqualTo(200)
    }

    @Test
    fun `request GET khong co than di qua binh thuong`() {
        val o = run(MockHttpServletRequest("GET", "/api/classes"))
        assertThat(o.chainCalled).isTrue()
        assertThat(o.response.status).isEqualTo(200)
    }
}
