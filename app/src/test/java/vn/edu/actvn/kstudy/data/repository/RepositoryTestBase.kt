package vn.edu.actvn.kstudy.data.repository

import okhttp3.CertificatePinner
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import vn.edu.actvn.kstudy.data.remote.Api
import vn.edu.actvn.kstudy.data.remote.ApiClient
import vn.edu.actvn.kstudy.data.remote.MemoryTokenStore
import vn.edu.actvn.kstudy.data.remote.SecureHttp
import vn.edu.actvn.kstudy.data.remote.TestTls

// Dựng một ApiClient thật (HTTPS + pinning) trỏ tới MockWebServer và gắn vào Api.client() cho repository dùng.
// Token truy cập được giả bằng một lần refresh đầu tiên (store có sẵn refresh token).
abstract class RepositoryTestBase {
    private val tls = TestTls()
    protected val server = MockWebServer()

    @Before
    fun startServer() {
        tls.startHttps(server)
        val url = server.url("/api/").toString()
        val store = MemoryTokenStore("R0")
        val client = ApiClient(SecureHttp.build(tls.caPem, url, listOf(CertificatePinner.pin(tls.serverCert.certificate))), url, store)
        Api.installClientForTest(client)
        // Lần gọi đầu tiên làm mới token (chưa có access token trong bộ nhớ)
        server.enqueue(json("""{"accessToken":"A1","refreshToken":"R1","tokenType":"Bearer","expiresIn":900,
            "user":{"id":1,"username":"admin","role":"ADMIN","fullName":"Admin","mustChangePassword":false,"enabled":true}}"""))
    }

    @After
    fun stopServer() {
        Api.installClientForTest(null)
        server.shutdown()
    }

    protected fun json(body: String, code: Int = 200): MockResponse = MockResponse().setResponseCode(code).setBody(body)

    // Bỏ qua yêu cầu refresh đầu tiên
    protected fun skipRefresh() {
        server.takeRequest()
    }
}
