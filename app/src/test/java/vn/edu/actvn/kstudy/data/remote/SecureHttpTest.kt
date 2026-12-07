package vn.edu.actvn.kstudy.data.remote

import kotlinx.coroutines.runBlocking
import okhttp3.CertificatePinner
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

// SSL Pinning + chỉ tin CA riêng: kiểm trên máy chủ HTTPS thật (MockWebServer)
class SecureHttpTest {
    private val tls = TestTls()
    private val server = MockWebServer()

    @Before
    fun setUp() = tls.startHttps(server)

    @After
    fun tearDown() = server.shutdown()

    private fun baseUrl() = server.url("/api/").toString()
    private fun pin(cert: HeldCertificate) = CertificatePinner.pin(cert.certificate)

    private fun loginWith(pins: List<String>, caPem: ByteArray = tls.caPem): ApiClient {
        val client = ApiClient(SecureHttp.build(caPem, baseUrl(), pins), baseUrl(), MemoryTokenStore())
        runBlocking { client.login("sv01", "mat-khau") }
        return client
    }

    private fun expectApiError(code: String, block: () -> Unit) {
        try {
            block()
            fail("phải ném ApiError $code")
        } catch (e: ApiError) {
            assertEquals(code, e.code)
        }
    }

    @Test
    fun `dung pin khoa server thi ket noi duoc`() {
        server.enqueue(MockResponse().setBody(tokenJson("a1", "r1")))
        loginWith(listOf(pin(tls.serverCert)))
        assertEquals("/api/auth/login", server.takeRequest().path)
    }

    @Test
    fun `pin CA du phong cung ket noi duoc khi thay chung chi server`() {
        server.enqueue(MockResponse().setBody(tokenJson("a1", "r1")))
        val otherServerPin = "sha256/" + "A".repeat(43) + "="
        loginWith(listOf(otherServerPin, pin(tls.ca)))
    }

    @Test
    fun `sai pin thi tu choi truoc khi gui du lieu`() {
        server.enqueue(MockResponse().setBody(tokenJson("a1", "r1")))
        val wrong = "sha256/" + "B".repeat(43) + "="
        expectApiError(ApiError.INSECURE_CONNECTION) { loginWith(listOf(wrong)) }
        // Mật khẩu không bao giờ tới máy chủ không khớp pin
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `chung chi do CA khac ky (MITM co CA rieng) bi tu choi du pin trung khoa gia`() {
        server.shutdown()
        val attackerCa = HeldCertificate.Builder().certificateAuthority(0).commonName("Attacker CA").ecdsa256().build()
        val fake = HeldCertificate.Builder().signedBy(attackerCa).ecdsa256()
            .addSubjectAlternativeName("localhost").addSubjectAlternativeName("127.0.0.1").build()
        val mitm = MockWebServer()
        try {
            tls.startHttps(mitm, fake, attackerCa)
            mitm.enqueue(MockResponse().setBody(tokenJson("a1", "r1")))
            val url = mitm.url("/api/").toString()
            val client = ApiClient(SecureHttp.build(tls.caPem, url, listOf(pin(fake))), url, MemoryTokenStore())
            expectApiError(ApiError.INSECURE_CONNECTION) { runBlocking { client.login("sv01", "x") } }
        } finally {
            mitm.shutdown()
        }
    }

    @Test
    fun `thieu pin hoac thieu CA thi khong tao client`() {
        expectApiError(ApiError.NOT_CONFIGURED) { SecureHttp.build(tls.caPem, baseUrl(), emptyList()) }
        expectApiError(ApiError.NOT_CONFIGURED) { SecureHttp.build(ByteArray(0), baseUrl(), listOf(pin(tls.ca))) }
        expectApiError(ApiError.NOT_CONFIGURED) { SecureHttp.build("khong phai PEM".toByteArray(), baseUrl(), listOf(pin(tls.ca))) }
    }

    @Test
    fun `khong bao gio goi http`() {
        try {
            SecureHttp.build(tls.caPem, "http://127.0.0.1:8080/api/", listOf(pin(tls.ca)))
            fail("phải từ chối http://")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("https"))
        }
    }

    @Test
    fun `pin sai dinh dang bi tu choi`() {
        try {
            ApiConfig.parsePins("sha1/abc")
            fail("phải từ chối pin sai định dạng")
        } catch (e: IllegalArgumentException) {
            // đúng
        }
        assertEquals(listOf(pin(tls.ca)), ApiConfig.parsePins(" ${pin(tls.ca)} ,"))
        assertNull(ApiConfig.parsePins("").firstOrNull())
    }
}
