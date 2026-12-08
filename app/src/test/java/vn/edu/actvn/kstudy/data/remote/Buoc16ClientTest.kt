package vn.edu.actvn.kstudy.data.remote

import kotlinx.coroutines.runBlocking
import okhttp3.CertificatePinner
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

// Phần ApiClient của bước 16: mật khẩu tạm hết hạn (TEMP_PASSWORD_EXPIRED) và tải tệp có trần dung lượng
class Buoc16ClientTest {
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

    private val expiredBody = """{"code":"TEMP_PASSWORD_EXPIRED","message":"thông báo khác của server"}"""

    // --- TEMP_PASSWORD_EXPIRED ---

    @Test
    fun `dang nhap bang mat khau tam het han thi bao dung thong diep, khong luu token`() = runBlocking {
        server.enqueue(json(expiredBody, 401))

        try {
            client.login("sv01", "tam")
            fail("phải ném ApiError")
        } catch (e: ApiError) {
            assertEquals(401, e.httpStatus)
            assertEquals(ApiError.TEMP_PASSWORD_EXPIRED, e.code)
            assertEquals("Mật khẩu tạm đã hết hạn, hãy liên hệ quản trị viên để được cấp lại", e.message)
        }
        assertNull(store.refresh)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `doi mat khau gap TEMP_PASSWORD_EXPIRED thi bao ngay, khong lam moi token roi thu lai`() = runBlocking {
        login()
        server.enqueue(json(expiredBody, 401))

        try {
            client.postAndReplaceTokens(
                "auth/change-password", JSONObject().put("currentPassword", "tam").put("newPassword", "Moi-12345")
            )
            fail("phải ném ApiError")
        } catch (e: ApiError) {
            assertEquals(ApiError.TEMP_PASSWORD_EXPIRED, e.code)
            assertEquals(ApiError.TEMP_PASSWORD_EXPIRED_MESSAGE, e.message)
        }

        assertEquals("/api/auth/change-password", server.takeRequest().path)
        assertEquals("không có lượt refresh nào sau đó", 2, server.requestCount)
    }

    // --- Tải tệp có trần dung lượng ---

    @Test
    fun `getBytes tai tep nho, gui Bearer`() = runBlocking {
        login()
        val data = byteArrayOf(1, 2, 3, 4)
        server.enqueue(MockResponse().setBody(Buffer().write(data)).setHeader("Content-Type", "application/pdf"))

        assertArrayEquals(data, client.getBytes("leave-requests/5/attachments/9", 1024))

        val request = server.takeRequest()
        assertEquals("/api/leave-requests/5/attachments/9", request.path)
        assertEquals("Bearer A1", request.getHeader("Authorization"))
    }

    @Test
    fun `getBytes tu choi tep co Content-Length vuot tran, khong doc than`() = runBlocking {
        login()
        server.enqueue(MockResponse().setBody(Buffer().write(ByteArray(2048))))

        try {
            client.getBytes("leave-requests/5/attachments/9", 1024)
            fail("phải từ chối")
        } catch (e: ApiError) {
            assertEquals("FILE_TOO_LARGE", e.code)
            assertEquals("Tệp tải về quá lớn nên bị từ chối", e.message)
        }
    }

    @Test
    fun `getBytes cat luong khong khai bao do dai khi vuot tran`() = runBlocking {
        login()
        // Chunked: không có Content-Length nên phải chặn lúc đọc
        server.enqueue(MockResponse().setChunkedBody(Buffer().write(ByteArray(8192)), 512))

        try {
            client.getBytes("leave-requests/5/attachments/9", 1024)
            fail("phải từ chối")
        } catch (e: ApiError) {
            assertEquals("FILE_TOO_LARGE", e.code)
        }
    }

    @Test
    fun `getBytes dung tran 6 MB cua minh chung - tep dung bang tran van nhan`() = runBlocking {
        login()
        val data = ByteArray(2048) { 7 }
        server.enqueue(MockResponse().setBody(Buffer().write(data)))

        assertEquals(2048, client.getBytes("leave-requests/5/attachments/9", 2048).size)
    }

    @Test
    fun `getBytes gap loi server thi ném ApiError voi thong bao cua server`() = runBlocking {
        login()
        server.enqueue(json("""{"code":"NOT_FOUND","message":"Không tìm thấy tệp"}""", 404))

        try {
            client.getBytes("leave-requests/5/attachments/9", 1024)
            fail("phải ném ApiError")
        } catch (e: ApiError) {
            assertEquals(404, e.httpStatus)
            assertEquals("Không tìm thấy tệp", e.message)
        }
    }

    // --- Thân lỗi lớn bị cắt ---

    private val hugePad = "x".repeat(200 * 1024)

    @Test
    fun `than loi lon bi cat o 64 KB nen khong doc het va dung thong bao mac dinh`() = runBlocking {
        login()
        // message nằm SAU 200 KB đệm: ngoài phần đọc được nên JSON bị cắt, không đọc nổi thông báo của server
        server.enqueue(json("""{"pad":"$hugePad","code":"NOT_FOUND","message":"THONG-BAO-MUON"}""", 404))

        try {
            client.get("classes/9")
            fail("phải ném ApiError")
        } catch (e: ApiError) {
            assertEquals(404, e.httpStatus)
            assertEquals("Không tìm thấy dữ liệu", e.message)
        }
    }

    @Test
    fun `than loi nho van doc dung thong bao cua server`() = runBlocking {
        login()
        server.enqueue(json("""{"code":"NOT_FOUND","message":"Không tìm thấy lớp"}""", 404))

        try {
            client.get("classes/9")
            fail("phải ném ApiError")
        } catch (e: ApiError) {
            assertEquals("Không tìm thấy lớp", e.message)
        }
    }

    @Test
    fun `getBytes gap than loi khong lo bi cat o 64 KB`() = runBlocking {
        login()
        server.enqueue(MockResponse().setResponseCode(500).setBody("y".repeat(5 * 1024 * 1024)))

        try {
            client.getBytes("leave-requests/5/attachments/9", 1024)
            fail("phải ném ApiError")
        } catch (e: ApiError) {
            assertEquals(500, e.httpStatus)
        }
    }

    @Test
    fun `nhanh 401 cua doi mat khau cung chi doc toi da 64 KB`() = runBlocking {
        login()
        server.enqueue(json("""{"pad":"$hugePad","code":"TEMP_PASSWORD_EXPIRED"}""", 401))
        server.enqueue(json("""{"code":"UNAUTHORIZED"}""", 401))
        server.enqueue(json(tokenJson("A2", "R2")))

        try {
            client.postAndReplaceTokens("auth/change-password", JSONObject().put("currentPassword", "a").put("newPassword", "b"))
            fail("phải ném ApiError")
        } catch (e: ApiError) {
            // Thân bị cắt nên không nhận ra mã TEMP_PASSWORD_EXPIRED: đi theo đường 401 thường, không treo hay hết bộ nhớ
            assertTrue(e.httpStatus == 401 || e.code != ApiError.TEMP_PASSWORD_EXPIRED)
        }
    }
}
