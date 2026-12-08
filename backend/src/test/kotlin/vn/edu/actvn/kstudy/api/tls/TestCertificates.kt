package vn.edu.actvn.kstudy.api.tls

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

// Chứng chỉ TỰ KÝ chỉ dùng cho test, sinh lúc chạy bằng keytool của JDK (không commit khóa riêng nào vào kho mã).
// Ghi ra PEM (chứng chỉ + khóa PKCS#8) đúng định dạng mà application-tls.yml (SSL bundle PEM) đọc.
object TestCertificates {
    val dir: Path = Files.createTempDirectory("kstudy-tls-test").also { it.toFile().deleteOnExit() }
    val certPath: Path = dir.resolve("server.crt")
    val keyPath: Path = dir.resolve("server.key")
    val certificate: X509Certificate

    init {
        val p12 = dir.resolve("server.p12")
        val keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString()
        val process = ProcessBuilder(
            keytool, "-genkeypair", "-alias", "kstudy", "-keyalg", "EC", "-groupname", "secp256r1", "-sigalg", "SHA256withECDSA",
            "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1", "-validity", "2",
            "-keystore", p12.toString(), "-storetype", "PKCS12", "-storepass", "changeit", "-keypass", "changeit",
        ).redirectErrorStream(true).start()
        val output = process.inputStream.readAllBytes().toString(Charsets.UTF_8)
        check(process.waitFor() == 0) { "keytool lỗi: $output" }

        val store = KeyStore.getInstance("PKCS12").apply { Files.newInputStream(p12).use { load(it, "changeit".toCharArray()) } }
        certificate = store.getCertificate("kstudy") as X509Certificate
        Files.writeString(certPath, pem("CERTIFICATE", certificate.encoded))
        Files.writeString(keyPath, pem("PRIVATE KEY", store.getKey("kstudy", "changeit".toCharArray()).encoded))
        listOf(p12, certPath, keyPath).forEach { it.toFile().deleteOnExit() }
    }

    private fun pem(type: String, der: ByteArray) =
        "-----BEGIN $type-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der) + "\n-----END $type-----\n"

    // SSLContext chỉ tin đúng chứng chỉ này
    fun clientContext(): SSLContext {
        val trust = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null); setCertificateEntry("kstudy-test", certificate) }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trust) }
        return SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, null) }
    }

    fun file(path: Path): File = path.toFile()
}
