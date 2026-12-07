package vn.edu.actvn.kstudy.data.remote

import okhttp3.CertificatePinner
import okhttp3.ConnectionPool
import okhttp3.ConnectionSpec
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.TlsVersion
import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

// Tạo OkHttpClient chỉ nói chuyện được với máy chủ Kstudy:
//  1. Chỉ HTTPS, TLS 1.2/1.3 (ConnectionSpec không có CLEARTEXT, nên http:// bị từ chối ở tầng OkHttp).
//  2. Chỉ tin chứng chỉ do CA riêng của server ký (không tin CA hệ thống, không tin CA người dùng tự cài):
//     kẻ cài CA giả lên máy (proxy Burp, Wi-Fi giả) không giải mã được lưu lượng.
//  3. SSL Pinning: khóa công khai (SPKI SHA-256) của chứng chỉ trong chuỗi phải trùng một pin đã ghim.
//     Ghim khóa server + khóa CA làm pin dự phòng khi thay chứng chỉ server.
// Thiếu CA hoặc thiếu pin thì KHÔNG tạo client (không bao giờ lặng lẽ quay về tin mọi chứng chỉ).
object SecureHttp {

    // Phải nhỏ hơn server.tomcat.keep-alive-timeout (10 s) trong backend/src/main/resources/application.yml
    const val IDLE_CONNECTION_SECONDS = 8L

    fun build(caPem: ByteArray, baseUrl: String, pins: List<String>): OkHttpClient {
        ApiConfig.requireHttps(baseUrl)
        if (pins.isEmpty()) {
            throw ApiError(0, ApiError.NOT_CONFIGURED, "Chưa cấu hình SSL pinning (kstudy.apiPins). Không kết nối máy chủ.")
        }
        val trustManager = trustManagerFor(caPem)
        val sslContext = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), null) }

        val host = baseUrl.toHttpUrl().host
        val pinner = CertificatePinner.Builder().apply { pins.forEach { add(host, it) } }.build()

        val tls = ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
            .tlsVersions(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2)
            .build()

        return OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .certificatePinner(pinner)
            .connectionSpecs(listOf(tls))
            // Không đi theo chuyển hướng: không để server (hoặc kẻ giả) đẩy request sang địa chỉ khác
            .followRedirects(false)
            .followSslRedirects(false)
            // Không tự gửi lại POST khi đứt kết nối (tránh gửi trùng điểm danh/đổi mật khẩu)
            .retryOnConnectionFailure(false)
            // Server (Tomcat) đóng kết nối rảnh sau keep-alive-timeout 10 s; OkHttp mặc định giữ 5 phút và với GET không
            // kiểm kỹ kết nối cũ, nên request đầu tiên sau lúc rảnh vấp kết nối đã chết. Bỏ kết nối rảnh sau 8 s (< 10 s).
            .connectionPool(ConnectionPool(5, IDLE_CONNECTION_SECONDS, TimeUnit.SECONDS))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    fun trustManagerFor(caPem: ByteArray): X509TrustManager {
        if (caPem.isEmpty()) {
            throw ApiError(
                0, ApiError.NOT_CONFIGURED,
                "Chưa có chứng chỉ CA của máy chủ. Chạy backend/scripts/gen-certs.sh rồi build lại app."
            )
        }
        val certificates = try {
            CertificateFactory.getInstance("X.509").generateCertificates(ByteArrayInputStream(caPem))
        } catch (e: Exception) {
            throw ApiError(0, ApiError.NOT_CONFIGURED, "Tệp chứng chỉ CA của máy chủ không đọc được.")
        }
        if (certificates.isEmpty()) {
            throw ApiError(0, ApiError.NOT_CONFIGURED, "Tệp chứng chỉ CA của máy chủ không có chứng chỉ nào.")
        }
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            certificates.forEachIndexed { i, cert -> setCertificateEntry("kstudy-ca-$i", cert) }
        }
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keyStore) }
        return factory.trustManagers.filterIsInstance<X509TrustManager>().first()
    }
}
