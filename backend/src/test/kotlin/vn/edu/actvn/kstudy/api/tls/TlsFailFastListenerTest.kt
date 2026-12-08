package vn.edu.actvn.kstudy.api.tls

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.mock.env.MockEnvironment
import vn.edu.actvn.kstudy.api.config.TlsFailFastListener
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

// Trong docker compose TLS phải LUÔN bật: thiếu/sai chứng chỉ thì container KHÔNG khởi động, với thông báo tiếng Việt rõ ràng (không lặng lẽ chạy HTTP).
// Đơn vị: dựng Environment giả, không cần Spring/DB.
class TlsFailFastListenerTest {
    @TempDir lateinit var dir: Path

    private fun env(required: Boolean = true, bundle: String? = "kstudy", cert: Path? = null, key: Path? = null, sslEnabled: String? = null) =
        MockEnvironment().apply {
            if (required) setProperty("app.tls.required", "true")
            if (bundle != null) setProperty("server.ssl.bundle", bundle)
            if (sslEnabled != null) setProperty("server.ssl.enabled", sslEnabled)
            if (cert != null) setProperty("app.tls.cert", cert.toString())
            if (key != null) setProperty("app.tls.key", key.toString())
        }

    private fun file(name: String, content: String = "noi-dung"): Path = dir.resolve(name).also { Files.writeString(it, content) }

    @Test
    fun `khong bat buoc TLS thi khong kiem tra gi (bootRun phat trien, test)`() {
        assertThatCode { TlsFailFastListener.verify(env(required = false, bundle = null)) }.doesNotThrowAnyException()
    }

    @Test
    fun `cau hinh day du thi khoi dong duoc`() {
        assertThatCode { TlsFailFastListener.verify(env(cert = file("server.crt"), key = file("server.key"))) }.doesNotThrowAnyException()
    }

    @Test
    fun `bat buoc TLS nhung profile tls chua bat hoac server ssl bi tat thi tu choi khoi dong`() {
        assertThatThrownBy { TlsFailFastListener.verify(env(bundle = null, cert = file("a.crt"), key = file("a.key"))) }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("TLS chưa được bật").hasMessageContaining("SPRING_PROFILES_ACTIVE=tls")
        assertThatThrownBy { TlsFailFastListener.verify(env(sslEnabled = "false", cert = file("b.crt"), key = file("b.key"))) }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("TLS chưa được bật")
    }

    @Test
    fun `thieu duong dan chung chi hoac khoa thi bao ro bien moi truong nao con thieu`() {
        assertThatThrownBy { TlsFailFastListener.verify(env(cert = null, key = file("k.key"))) }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("KSTUDY_TLS_CERT").hasMessageContaining("gen-certs.sh")
        assertThatThrownBy { TlsFailFastListener.verify(env(cert = file("c.crt"), key = null)) }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("KSTUDY_TLS_KEY")
    }

    @Test
    fun `tep khong ton tai, la thu muc, rong hoac trung nhau deu bi tu choi voi thong bao tieng Viet`() {
        assertThatThrownBy { TlsFailFastListener.verify(env(cert = dir.resolve("khong-co.crt"), key = file("k.key"))) }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("Không tìm thấy").hasMessageContaining("gen-certs.sh")
        // Docker tự tạo THƯ MỤC rỗng tại đường dẫn bind mount khi tệp nguồn không có
        val directory = Files.createDirectory(dir.resolve("server.crt.d"))
        assertThatThrownBy { TlsFailFastListener.verify(env(cert = directory, key = file("k.key"))) }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("không phải là một tệp").hasMessageContaining("thư mục")
        assertThatThrownBy { TlsFailFastListener.verify(env(cert = file("rong.crt", ""), key = file("k.key"))) }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("rỗng")
        val same = file("cung.pem")
        assertThatThrownBy { TlsFailFastListener.verify(env(cert = same, key = same)) }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("cùng một tệp")
    }

    @Test
    fun `khoa khong doc duoc (sai quyen) thi bi tu choi, noi ro UID 10001`() {
        assumeFalse(System.getProperty("user.name") == "root", "root đọc được mọi tệp")
        val key = file("khoa-sai-quyen.key")
        Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("---------"))
        assertThat(Files.isReadable(key)).isFalse()
        assertThatThrownBy { TlsFailFastListener.verify(env(cert = file("c.crt"), key = key)) }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("không đọc được").hasMessageContaining("10001")
    }
}
