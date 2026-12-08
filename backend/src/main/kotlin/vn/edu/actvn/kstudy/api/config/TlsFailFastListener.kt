package vn.edu.actvn.kstudy.api.config

import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent
import org.springframework.context.ApplicationListener
import org.springframework.core.Ordered
import org.springframework.core.env.Environment
import java.nio.file.Files
import java.nio.file.Path

// Fail-fast cho TLS: khi APP_TLS_REQUIRED=true (Dockerfile và docker-compose.yml luôn đặt), máy chủ KHÔNG được khởi động nếu TLS chưa cấu hình
// đúng, thay vì lặng lẽ chạy HTTP thường hoặc chết với thông báo khó hiểu (Spring báo "Could not resolve placeholder" / "FileNotFoundException").
// Chạy ngay sau khi application.yml và các profile đã nạp (order thấp nhất) và trước khi tạo bất kỳ bean hay cổng nào.
// Nó chỉ chặn CẤU HÌNH THIẾU/SAI; không thay cho việc Spring Boot tự nạp và kiểm chứng chứng chỉ khi tạo SSL bundle.
class TlsFailFastListener : ApplicationListener<ApplicationEnvironmentPreparedEvent>, Ordered {
    override fun getOrder(): Int = Ordered.LOWEST_PRECEDENCE

    override fun onApplicationEvent(event: ApplicationEnvironmentPreparedEvent) = verify(event.environment)

    companion object {
        // Ném IllegalStateException (thông báo tiếng Việt, nói rõ cách sửa) nếu bắt buộc TLS mà cấu hình không đủ
        fun verify(env: Environment) {
            if (env.getProperty("app.tls.required", Boolean::class.java, false) != true) return

            if (env.getProperty("server.ssl.bundle").isNullOrBlank() || env.getProperty("server.ssl.enabled", Boolean::class.java, true) != true) {
                fail("TLS chưa được bật (profile \"tls\" chưa kích hoạt hoặc server.ssl.enabled=false) trong khi APP_TLS_REQUIRED=true. " +
                    "Đặt SPRING_PROFILES_ACTIVE=tls. Máy chủ không được phép chạy HTTP thường trong chế độ này.")
            }
            val cert = checkFile(env, "app.tls.cert", "KSTUDY_TLS_CERT", "chứng chỉ server (server.crt)")
            val key = checkFile(env, "app.tls.key", "KSTUDY_TLS_KEY", "khóa riêng của server (server.key)")
            if (cert == key) fail("KSTUDY_TLS_CERT và KSTUDY_TLS_KEY trỏ cùng một tệp: chứng chỉ và khóa riêng phải là hai tệp khác nhau.")
        }

        private fun checkFile(env: Environment, property: String, envName: String, label: String): Path {
            val value = env.getProperty(property)
            if (value.isNullOrBlank()) {
                fail("Thiếu đường dẫn $label: biến môi trường $envName chưa được đặt. " +
                    "Tạo chứng chỉ bằng ./scripts/gen-certs.sh <IP-hoặc-tên-máy> rồi chạy lại (docker compose mount sẵn backend/certs/).")
            }
            val path = Path.of(value)
            when {
                !Files.exists(path) -> fail("Không tìm thấy $label tại $value. Tạo chứng chỉ bằng ./scripts/gen-certs.sh <IP-hoặc-tên-máy>.")
                !Files.isRegularFile(path) -> fail("$label ($value) không phải là một tệp. Nếu dùng Docker: thư mục backend/certs/ chưa có tệp này nên Docker đã tự tạo một thư mục " +
                    "rỗng thay cho nó; hãy xóa thư mục đó rồi chạy ./scripts/gen-certs.sh.")
                !Files.isReadable(path) -> fail("Tiến trình không đọc được $label tại $value (sai quyền tệp). Trong Docker: tệp phải đọc được bởi UID 10001 " +
                    "(./scripts/gen-certs.sh đặt sẵn quyền này bằng ACL).")
                Files.size(path) == 0L -> fail("$label tại $value là tệp rỗng. Chạy lại ./scripts/gen-certs.sh.")
            }
            return path.toAbsolutePath().normalize()
        }

        private fun fail(message: String): Nothing = throw IllegalStateException("[KSTUDY-TLS] $message")
    }
}
