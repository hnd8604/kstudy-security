package vn.edu.actvn.kstudy.data.remote

import kotlinx.coroutines.runBlocking
import okhttp3.CertificatePinner
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

// DELETE, multipart và trường `fields` của lỗi: các phần ApiClient thêm cho bước chuyển nốt app sang API
class ApiClientExtrasTest {
    private val tls = TestTls()
    private val server = MockWebServer()
    private val store = MemoryTokenStore()
    private lateinit var client: ApiClient

    @Before
    fun setUp() {
        tls.startHttps(server)
        val url = server.url("/api/").toString()
        client = ApiClient(SecureHttp.build(tls.caPem, url, listOf(CertificatePinner.pin(tls.serverCert.certificate))), url, store)
    }

    @After
    fun tearDown() = server.shutdown()

    private fun json(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setBody(body)

    private fun login() = runBlocking {
        server.enqueue(json(tokenJson("A1", "R1")))
        client.login("sv01", "mat-khau")
        server.takeRequest()
    }

    @Test
    fun `GET gap ket noi bi dong thi thu lai dung mot lan`() = runBlocking {
        login()
        server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(json("""[{"id":1}]"""))
        assertEquals("""[{"id":1}]""", client.get("classes"))
        assertEquals(3, server.requestCount) // login + lần hỏng + lần thử lại
    }

    @Test
    fun `POST gap ket noi bi dong thi KHONG tu gui lai`() = runBlocking {
        login()
        server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(json("{}"))
        try {
            client.post("sessions/1/close")
            fail("phải báo lỗi mạng")
        } catch (e: ApiError) {
            assertEquals(ApiError.NETWORK, e.code)
        }
        assertEquals(2, server.requestCount) // login + đúng một lần POST, không gửi trùng
    }

    @Test
    fun `GET het thoi gian cho thi KHONG thu lai`() = runBlocking {
        val url = server.url("/api/").toString()
        val http = SecureHttp.build(tls.caPem, url, listOf(CertificatePinner.pin(tls.serverCert.certificate)))
            .newBuilder().readTimeout(300, java.util.concurrent.TimeUnit.MILLISECONDS).build()
        client = ApiClient(http, url, store)
        login()
        server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE))
        server.enqueue(json("[]"))
        try {
            client.get("classes")
            fail("phải báo lỗi hết thời gian chờ")
        } catch (e: ApiError) {
            assertEquals(ApiError.NETWORK, e.code)
        }
        assertEquals(2, server.requestCount) // login + đúng một lần GET
    }

    @Test
    fun `pool bo ket noi ranh truoc khi server cat keep-alive`() {
        assertTrue(SecureHttp.IDLE_CONNECTION_SECONDS < 10)
    }

    @Test
    fun `delete gui DELETE kem Bearer va chap nhan 204 khong co than`() = runBlocking {
        login()
        server.enqueue(MockResponse().setResponseCode(204))

        assertEquals("", client.delete("notifications/5"))

        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/notifications/5", request.path)
        assertEquals("Bearer A1", request.getHeader("Authorization"))
    }

    @Test
    fun `delete gap 401 thi lam moi token mot lan roi gui lai`() = runBlocking {
        login()
        server.enqueue(json("""{"code":"TOKEN_REVOKED","message":"x"}""", 401))
        server.enqueue(json(tokenJson("A2", "R2")))
        server.enqueue(MockResponse().setResponseCode(204))

        client.delete("notifications")

        assertEquals("DELETE", server.takeRequest().method)
        assertEquals("/api/auth/refresh", server.takeRequest().path)
        val retried = server.takeRequest()
        assertEquals("DELETE", retried.method)
        assertEquals("Bearer A2", retried.getHeader("Authorization"))
    }

    @Test
    fun `post khong than van co Content-Length vi server tu choi chunked`() = runBlocking {
        login()
        server.enqueue(json("{}"))

        client.post("admin/users/1/reset-password")

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("0", request.getHeader("Content-Length"))
        assertNull(request.getHeader("Transfer-Encoding"))
    }

    @Test
    fun `postMultipart gui phan data JSON va cac tep, co Content-Length`() = runBlocking {
        login()
        server.enqueue(json("""{"id":9}"""))

        client.postMultipart(
            "classes/3/leave-requests",
            JSONObject().put("reason", "Em bị sốt"),
            listOf(FilePart("giay-kham.pdf", "application/pdf", "PDFDATA".toByteArray()))
        )

        val request = server.takeRequest()
        assertEquals("/api/classes/3/leave-requests", request.path)
        assertTrue(request.getHeader("Content-Type")!!.startsWith("multipart/form-data"))
        assertNotNull(request.getHeader("Content-Length"))
        assertNull(request.getHeader("Transfer-Encoding"))
        val body = request.body.readUtf8()
        assertTrue(body.contains("name=\"data\""))
        assertTrue(body.contains("application/json"))
        assertTrue(body.contains("Em bị sốt"))
        assertTrue(body.contains("name=\"files\"; filename=\"giay-kham.pdf\""))
        assertTrue(body.contains("PDFDATA"))
    }

    @Test
    fun `loi 409 mang theo fields tu server`() = runBlocking {
        login()
        server.enqueue(
            json(
                """{"code":"IMPORT_CONFLICT","message":"Trùng dữ liệu","fields":{"students[3].username":"Đã tồn tại","students[0].email":"Trùng email"}}""",
                409
            )
        )

        try {
            client.post("admin/users/import", JSONObject().put("students", org.json.JSONArray()))
            fail("phải ném ApiError")
        } catch (e: ApiError) {
            assertEquals(409, e.httpStatus)
            assertEquals("IMPORT_CONFLICT", e.code)
            assertEquals("Đã tồn tại", e.fields["students[3].username"])
            assertEquals("Trùng email", e.fields["students[0].email"])
        }
    }

    @Test
    fun `loi khong co fields thi fields rong`() = runBlocking {
        login()
        server.enqueue(json("""{"code":"NOT_FOUND","message":"Không tìm thấy"}""", 404))

        try {
            client.get("classes/99/attendance")
            fail("phải ném ApiError")
        } catch (e: ApiError) {
            assertTrue(e.fields.isEmpty())
        }
    }
}
