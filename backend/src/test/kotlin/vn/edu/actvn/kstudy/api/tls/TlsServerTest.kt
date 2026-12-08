package vn.edu.actvn.kstudy.api.tls

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.ssl.SslBundles
import org.springframework.test.context.TestPropertySource
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import javax.net.ssl.SSLException

// Spring Boot (Tomcat nhúng) TỰ chạy HTTPS khi bật profile "tls" (bỏ Nginx): chạy thật trên cổng ngẫu nhiên với chứng chỉ tự ký sinh lúc chạy.
// Kiểm: HSTS, chỉ TLS 1.2/1.3 và cipher ECDHE + AEAD, HTTP thường vào cổng TLS không ra dữ liệu API, cổng quản trị tách riêng (loopback, chỉ health)
// và timeout Tomcat chống slowloris (việc cổng quản trị không bị RateLimitFilter áp lên nằm ở TlsManagementRateLimitTest). (Giao thức TLS 1.0/1.1 được kiểm bằng openssl/curl trong lần chạy docker compose
// thật: JDK 21 tự tắt TLS 1.0/1.1 ở phía client nên thử bằng JDK ở đây sẽ thất bại vì lý do khác, không chứng minh được gì.)
@TestPropertySource(
    properties = [
        // Timeout ngắn để test slowloris chạy nhanh (mặc định thật là 15s, xem application.yml)
        "server.tomcat.connection-timeout=2s",
    ],
)
class TlsServerTest : TlsTestBase() {
    @Autowired lateinit var sslBundles: SslBundles

    private fun https(path: String, method: String = "GET", body: String? = null): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI.create("https://127.0.0.1:$port$path"))
        if (body != null) builder.header("Content-Type", "application/json")
        builder.method(method, if (body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(body))
        return tlsClient.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    // ---------- HSTS ----------

    @Test
    fun `moi response tren HTTPS co header Strict-Transport-Security, ca response loi`() {
        val login = https("/api/auth/login", "POST", """{"username":"khong-co","password":"SaiMatKhau1"}""")
        assertThat(login.statusCode()).isEqualTo(401)
        listOf(login, https("/api/classes"), https("/duong-dan-khong-ton-tai")).forEach {
            val hsts = it.headers().firstValue("Strict-Transport-Security").orElse(null)
            assertThat(hsts).describedAs("HSTS trên ${it.uri().path} (HTTP ${it.statusCode()})").isNotNull()
            assertThat(hsts).contains("max-age=31536000").contains("includeSubDomains")
        }
    }

    // ---------- giao thức và cipher ----------

    @Test
    fun `cau hinh SSL bundle chi co TLS 1_2 va 1_3, cipher chi ECDHE+AEAD (khong CBC, khong RSA key exchange)`() {
        val options = sslBundles.getBundle("kstudy").options
        assertThat(options.enabledProtocols!!.toList()).containsExactlyInAnyOrder("TLSv1.3", "TLSv1.2")
        val ciphers = options.ciphers!!.toList()
        assertThat(ciphers).isNotEmpty()
        ciphers.forEach {
            val tls13 = it.startsWith("TLS_AES_") || it.startsWith("TLS_CHACHA20_")
            assertThat(tls13 || it.startsWith("TLS_ECDHE_")).describedAs("cipher $it phải là TLS 1.3 hoặc ECDHE").isTrue()
            assertThat(it).doesNotContain("CBC", "_SHA256_", "3DES", "RC4", "NULL", "EXPORT", "DES_").doesNotContainPattern("^TLS_RSA_")
            assertThat(tls13 || it.contains("GCM") || it.contains("CHACHA20_POLY1305")).describedAs("cipher $it phải là AEAD").isTrue()
        }
    }

    @Test
    fun `TLS 1_3 va TLS 1_2 bat tay duoc, TLS 1_2 chon cipher ECDHE AEAD`() {
        handshake(arrayOf("TLSv1.3")).use {
            assertThat(it.session.protocol).isEqualTo("TLSv1.3")
            assertThat(it.session.cipherSuite).isIn("TLS_AES_256_GCM_SHA384", "TLS_AES_128_GCM_SHA256", "TLS_CHACHA20_POLY1305_SHA256")
        }
        handshake(arrayOf("TLSv1.2")).use {
            assertThat(it.session.protocol).isEqualTo("TLSv1.2")
            assertThat(it.session.cipherSuite).startsWith("TLS_ECDHE_ECDSA_WITH_").matches(".*(GCM|CHACHA20_POLY1305).*")
        }
    }

    @Test
    fun `client chi dua ra cipher CBC hoac trao doi khoa RSA tinh thi bat tay that bai`() {
        assertThatThrownBy { handshake(arrayOf("TLSv1.2"), arrayOf("TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA")).close() }.isInstanceOf(SSLException::class.java)
        assertThatThrownBy { handshake(arrayOf("TLSv1.2"), arrayOf("TLS_ECDHE_ECDSA_WITH_AES_256_CBC_SHA384")).close() }.isInstanceOf(SSLException::class.java)
        assertThatThrownBy { handshake(arrayOf("TLSv1.2"), arrayOf("TLS_RSA_WITH_AES_128_GCM_SHA256")).close() }.isInstanceOf(SSLException::class.java)
    }

    // ---------- không có HTTP thường ----------

    @Test
    fun `HTTP thuong vao cong TLS khong ra du lieu API`() {
        val plain = HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(5)).build()
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/classes")).GET().build()
        val outcome = runCatching { plain.send(request, HttpResponse.BodyHandlers.ofString()) }
        outcome.onSuccess {
            assertThat(it.statusCode()).describedAs("HTTP thường không được phục vụ như HTTPS").isNotIn(200, 401, 403)
            assertThat(it.body()).doesNotContain("UNAUTHENTICATED", "\"code\"")
        }
        outcome.onFailure { assertThat(it).isInstanceOf(IOException::class.java) } // đóng kết nối/đặt lại cũng là không có dữ liệu
    }

    // ---------- cổng quản trị ----------

    @Test
    fun `cong HTTPS chinh khong co actuator nao, cong quan tri rieng chi co health`() {
        listOf("/actuator/health", "/actuator", "/actuator/env", "/actuator/info", "/actuator/metrics").forEach {
            assertThat(https(it).statusCode()).describedAs("cổng HTTPS chính $it").isIn(401, 404)
        }
        val health = management("/actuator/health")
        assertThat(health.statusCode()).isEqualTo(200)
        assertThat(health.body()).contains("\"status\":\"UP\"")
        listOf("/actuator/env", "/actuator/info", "/actuator/metrics", "/actuator/beans", "/actuator/heapdump", "/actuator/loggers", "/actuator/configprops").forEach {
            assertThat(management(it).statusCode()).describedAs("cổng quản trị $it").isIn(401, 404)
        }
    }

    @Test
    fun `cong quan tri chi nghe loopback, khong ket noi duoc qua dia chi mang khac cua may`() {
        val external = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp }.flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && it is java.net.Inet4Address }
        assumeTrue(external != null, "máy chạy test không có địa chỉ IPv4 ngoài loopback")
        assertThatThrownBy { Socket().use { it.connect(InetSocketAddress(external, managementPort), 2000) } }.isInstanceOf(ConnectException::class.java)
        // Cùng địa chỉ đó, cổng HTTPS chính thì nghe mọi giao diện (đối chứng: kiểm tra trên đây có ý nghĩa)
        Socket().use { it.connect(InetSocketAddress(external, port), 2000) }
    }

    // ---------- slowloris / header ----------

    @Test
    fun `ket noi gui header tung giot roi im lang bi server dong sau connection-timeout`() {
        handshake(arrayOf("TLSv1.3")).use { socket ->
            socket.getOutputStream().write("GET /api/classes HTTP/1.1\r\nHost: x\r\n".toByteArray()) // cố ý KHÔNG có dòng trống kết thúc header
            socket.getOutputStream().flush()
            val started = System.nanoTime()
            socket.soTimeout = 20_000
            val outcome = runCatching { socket.getInputStream().read() }
            val elapsedSeconds = (System.nanoTime() - started) / 1_000_000_000.0
            // Server phải tự đóng kết nối (đọc ra -1 hoặc lỗi ngắt), không để client treo tới soTimeout 20 giây
            assertThat(outcome.exceptionOrNull() is java.net.SocketTimeoutException).describedAs("server phải đóng kết nối chứ không để client treo tới soTimeout").isFalse()
            assertThat(elapsedSeconds).describedAs("thời gian server đóng kết nối (connection-timeout=2s)").isLessThan(12.0)
        }
    }

    @Test
    fun `header qua lon bi tu choi hoac ngat ket noi, khong duoc xu ly nhu request binh thuong`() {
        handshake(arrayOf("TLSv1.3")).use { socket ->
            val huge = "a".repeat(20_000)
            val request = "GET /api/classes HTTP/1.1\r\nHost: x\r\nX-Rac: $huge\r\nConnection: close\r\n\r\n"
            val outcome = runCatching {
                socket.getOutputStream().write(request.toByteArray())
                socket.getOutputStream().flush()
                socket.getInputStream().readAllBytes().toString(Charsets.ISO_8859_1)
            }
            outcome.onSuccess { assertThat(it).describedAs("phải là 431 hoặc đóng kết nối, không phải 401/200").doesNotStartWith("HTTP/1.1 401").doesNotStartWith("HTTP/1.1 200") }
            // Lỗi (kết nối bị ngắt trong lúc gửi) cũng chấp nhận được: header không được xử lý
        }
    }
}
