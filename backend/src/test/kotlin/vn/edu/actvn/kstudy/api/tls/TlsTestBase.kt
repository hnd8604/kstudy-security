package vn.edu.actvn.kstudy.api.tls

import vn.edu.actvn.kstudy.api.attendance.SessionAutoCloser
import vn.edu.actvn.kstudy.api.SharedPostgres
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import vn.edu.actvn.kstudy.api.TestClockConfig
import vn.edu.actvn.kstudy.api.TestcontainersConfiguration
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import javax.net.ssl.SSLSocket

// Nền chung: ứng dụng THẬT chạy HTTPS (profile "tls") trên cổng ngẫu nhiên, chứng chỉ tự ký sinh lúc chạy (TestCertificates),
// cổng quản trị (HTTP loopback) cũng ngẫu nhiên.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test", "tls")
@Import(TestcontainersConfiguration::class, TestClockConfig::class)
abstract class TlsTestBase {
    // Container Postgres dùng chung (SharedPostgres): dọn dữ liệu của lớp chạy trước. Tắt bộ tự đóng phiên chạy theo lịch (mỗi phút) của context đang được cache,
    // vì nó sẽ chạy trên DB dùng chung với các lớp khác (IntegrationTest cũng làm như vậy, xem ghi chú ở đó).
    @MockitoBean lateinit var sessionAutoCloser: SessionAutoCloser

    @BeforeEach
    fun resetSharedDatabase() = SharedPostgres.truncateAll()

    @Value("\${local.server.port}") var port = 0
    @Value("\${local.management.port}") var managementPort = 0

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun tlsProperties(registry: DynamicPropertyRegistry) {
            registry.add("KSTUDY_TLS_CERT") { TestCertificates.certPath.toString() }
            registry.add("KSTUDY_TLS_KEY") { TestCertificates.keyPath.toString() }
            registry.add("KSTUDY_HTTPS_PORT") { "0" }
            registry.add("KSTUDY_MANAGEMENT_PORT") { "0" }
        }
    }

    protected val tlsClient: HttpClient by lazy { HttpClient.newBuilder().sslContext(TestCertificates.clientContext()).build() }

    protected fun management(path: String): HttpResponse<String> =
        HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:$managementPort$path")).GET().build(), HttpResponse.BodyHandlers.ofString(),
        )

    protected fun handshake(protocols: Array<String>, ciphers: Array<String>? = null): SSLSocket {
        val socket = TestCertificates.clientContext().socketFactory.createSocket("127.0.0.1", port) as SSLSocket
        socket.soTimeout = 10_000
        socket.enabledProtocols = protocols
        if (ciphers != null) socket.enabledCipherSuites = ciphers
        socket.startHandshake()
        return socket
    }
}
