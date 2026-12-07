package vn.edu.actvn.kstudy.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.CertificatePinner
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

// Quy tắc token theo api-contract: không gửi Authorization tới login/refresh/logout, làm mới tuần tự, 401 thì refresh một lần
class ApiClientTest {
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

    @Test
    fun `dang nhap khong gui Authorization, luu refresh token, request sau mang Bearer`() = runBlocking {
        server.enqueue(json(tokenJson("A1", "R1")))
        server.enqueue(json("[]"))
        client.login("sv01", "mat-khau")
        client.get("classes")

        val login = server.takeRequest()
        assertNull(login.getHeader("Authorization"))
        assertEquals("sv01", JSONObject(login.body.readUtf8()).getString("username"))
        assertEquals("R1", store.refresh)
        assertEquals("Bearer A1", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `401 thi lam moi mot lan roi gui lai voi token moi`() = runBlocking {
        store.refresh = "R1"
        server.enqueue(json(tokenJson("A1", "R2")))          // refresh vì chưa có access token
        server.enqueue(json("""{"code":"TOKEN_REVOKED","message":"x"}""", 401))
        server.enqueue(json(tokenJson("A2", "R3")))          // refresh sau 401
        server.enqueue(json("""{"ok":true}"""))

        assertEquals("""{"ok":true}""", client.get("me"))
        val first = server.takeRequest()
        assertEquals("/api/auth/refresh", first.path)
        assertNull("không gửi Authorization tới refresh", first.getHeader("Authorization"))
        assertEquals("R1", JSONObject(first.body.readUtf8()).getString("refreshToken"))
        assertEquals("Bearer A1", server.takeRequest().getHeader("Authorization"))
        assertEquals("R2", JSONObject(server.takeRequest().body.readUtf8()).getString("refreshToken"))
        assertEquals("Bearer A2", server.takeRequest().getHeader("Authorization"))
        assertEquals("R3", store.refresh)
    }

    @Test
    fun `nhieu request cung gap 401 chi lam moi token MOT lan`() = runBlocking {
        store.refresh = "R1"
        val refreshes = AtomicInteger()
        val refreshBodies = Collections.synchronizedList(mutableListOf<String>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/auth/refresh" -> {
                    val n = refreshes.incrementAndGet()
                    refreshBodies += JSONObject(request.body.readUtf8()).getString("refreshToken")
                    Thread.sleep(100) // để các request khác kịp chen vào
                    json(tokenJson("A$n", "R${n + 1}"))
                }
                else -> if (request.getHeader("Authorization") == "Bearer A1") json("{}") else json("{}", 401)
            }
        }
        (1..5).map { async(Dispatchers.IO) { client.get("me") } }.awaitAll()
        assertEquals("hai refresh song song sẽ bị server coi là dùng lại token", 1, refreshes.get())
        assertEquals(listOf("R1"), refreshBodies)
    }

    @Test
    fun `refresh token het han thi xoa token va bao dang nhap lai`() = runBlocking {
        store.refresh = "R1"
        server.enqueue(json("""{"code":"INVALID_REFRESH_TOKEN","message":"x"}""", 401))
        try {
            client.get("me")
            fail("phải ném SESSION_EXPIRED")
        } catch (e: ApiError) {
            assertEquals(ApiError.SESSION_EXPIRED, e.code)
        }
        assertNull(store.refresh)
        assertTrue(store.cleared > 0)
    }

    @Test
    fun `429 doc Retry-After, loi khac giu thong bao tieng Viet cua server`() = runBlocking {
        server.enqueue(json("""{"code":"RATE_LIMITED","message":"Quá nhiều"}""", 429).setHeader("Retry-After", "17"))
        server.enqueue(json("""{"code":"BAD_CREDENTIALS","message":"Sai tên đăng nhập hoặc mật khẩu"}""", 401))
        try {
            client.login("sv01", "x")
            fail()
        } catch (e: ApiError) {
            assertEquals("RATE_LIMITED", e.code)
            assertEquals(17L, e.retryAfterSeconds)
            assertTrue(e.message.contains("17 giây"))
        }
        try {
            client.login("sv01", "x")
            fail()
        } catch (e: ApiError) {
            assertEquals("BAD_CREDENTIALS", e.code)
            assertEquals("Sai tên đăng nhập hoặc mật khẩu", e.message)
        }
        assertNull("đăng nhập sai không được lưu token", store.refresh)
    }

    @Test
    fun `dang xuat xoa token tren may truoc va gui refresh token khong kem Authorization`() = runBlocking {
        server.enqueue(json(tokenJson("A1", "R1")))
        server.enqueue(MockResponse().setResponseCode(204))
        client.login("sv01", "x")
        client.logout()
        server.takeRequest()
        val logout = server.takeRequest()
        assertEquals("/api/auth/logout", logout.path)
        assertNull(logout.getHeader("Authorization"))
        assertEquals("R1", JSONObject(logout.body.readUtf8()).getString("refreshToken"))
        assertNull(store.refresh)
        assertTrue(!client.hasSession())
    }

    @Test
    fun `dang xuat giua luc refresh dang chay thi khong giu token moi va thu hoi no`() = runBlocking {
        store.refresh = "R1"
        val logoutTokens = Collections.synchronizedList(mutableListOf<String>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/auth/refresh" -> {
                    Thread.sleep(400) // người dùng bấm đăng xuất trong lúc chờ
                    json(tokenJson("A2", "R2"))
                }
                "/api/auth/logout" -> {
                    logoutTokens += JSONObject(request.body.readUtf8()).getString("refreshToken")
                    MockResponse().setResponseCode(204)
                }
                else -> json("{}")
            }
        }
        val call = async(Dispatchers.IO) { runCatching { client.get("me") } }
        delay(150)
        assertEquals("R1", client.forgetLocalSession())
        assertTrue("request đang chờ phải thất bại, không dùng phiên đã đăng xuất", call.await().isFailure)
        assertNull("không được ghi lại token mới sau khi đã đăng xuất", store.refresh)
        assertTrue(!client.hasSession())
        assertEquals("refresh token mới phải bị thu hồi trên server", listOf("R2"), logoutTokens)
    }

    @Test
    fun `dang nhap tai khoan khac ngay sau dang xuat khong bi luot thu hoi chay nen xoa nham`() = runBlocking {
        server.enqueue(json(tokenJson("A1", "R1")))
        server.enqueue(json(tokenJson("B1", "S1")))
        server.enqueue(MockResponse().setResponseCode(204))
        client.login("gv01", "x")
        val old = client.forgetLocalSession()!!
        client.login("sv01", "y")
        client.revokeRefreshToken(old) // lượt thu hồi nền chạy SAU lần đăng nhập mới
        assertEquals("S1", store.refresh)
        assertTrue(client.hasSession())
        server.takeRequest(); server.takeRequest()
        assertEquals("R1", JSONObject(server.takeRequest().body.readUtf8()).getString("refreshToken"))
    }

    @Test
    fun `request cua phien cu khong bao gio duoc gui lai bang token cua tai khoan moi`() = runBlocking {
        val meAuthorizations = Collections.synchronizedList(mutableListOf<String?>())
        val refreshes = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/auth/login" -> {
                    val user = JSONObject(request.body.readUtf8()).getString("username")
                    if (user == "gv01") json(tokenJson("A1", "R1")) else json(tokenJson("B1", "S1"))
                }
                "/api/auth/refresh" -> {
                    refreshes.incrementAndGet()
                    json(tokenJson("B2", "S2"))
                }
                "/api/auth/logout" -> MockResponse().setResponseCode(204)
                else -> {
                    meAuthorizations += request.getHeader("Authorization")
                    Thread.sleep(400) // A đăng xuất, B đăng nhập trong lúc chờ
                    json("{}", 401)
                }
            }
        }
        client.login("gv01", "x")
        val call = async(Dispatchers.IO) { runCatching { client.put("sessions/1/records/2", JSONObject().put("status", "ABSENT")) } }
        delay(150)
        client.forgetLocalSession()
        client.login("sv01", "y")
        val result = call.await()
        assertTrue(result.isFailure)
        assertEquals(ApiError.SESSION_EXPIRED, (result.exceptionOrNull() as ApiError).code)
        assertEquals("thao tác của A chỉ được gửi một lần, bằng token của A", listOf<String?>("Bearer A1"), meAuthorizations)
        assertEquals(0, refreshes.get())
        assertEquals("phiên của B còn nguyên", "S1", store.refresh)
    }

    @Test
    fun `doi mat khau luu cap token moi, access token het han thi lam moi roi thu lai`() = runBlocking {
        server.enqueue(json(tokenJson("A1", "R1")))
        server.enqueue(json("""{"code":"UNAUTHORIZED"}""", 401))
        server.enqueue(json(tokenJson("A2", "R2")))   // refresh
        server.enqueue(json(tokenJson("A3", "R3")))   // change-password thành công
        client.login("sv01", "cu")
        client.postAndReplaceTokens("auth/change-password", JSONObject().put("currentPassword", "cu").put("newPassword", "moi"))
        server.takeRequest()
        assertEquals("Bearer A1", server.takeRequest().getHeader("Authorization"))
        assertEquals("/api/auth/refresh", server.takeRequest().path)
        assertEquals("Bearer A2", server.takeRequest().getHeader("Authorization"))
        assertEquals("R3", store.refresh)
    }

    @Test
    fun `than JSON co Content-Length, khong dung chunked`() = runBlocking {
        server.enqueue(json(tokenJson("A1", "R1")))
        client.login("sv01", "x")
        val request = server.takeRequest()
        assertNull(request.getHeader("Transfer-Encoding"))
        assertEquals(request.bodySize.toString(), request.getHeader("Content-Length"))
    }
}
