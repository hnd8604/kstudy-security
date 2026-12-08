package vn.edu.actvn.kstudy.api

import org.springframework.boot.flyway.autoconfigure.FlywayConnectionDetails
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

// Một container Postgres DÙNG CHUNG cho cả lần chạy test (mỗi JVM test một container), thay vì mỗi Spring context một container
// (trước đây ~50 container, mỗi cái mất 1,5-2 giây khởi động + Flyway chạy lại từ đầu).
// Dữ liệu giữa các lớp test được dọn bằng cơ chế sẵn có: IntegrationTest TRUNCATE ở @BeforeEach; các lớp không kế thừa IntegrationTest
// gọi SharedPostgres.truncateAll() trước khi chạy (xem AppRoleRuntimeTest, ClientIpTestBase, TlsTestBase).
object SharedPostgres {
	private const val INIT_SCRIPT = "db/test-init-app-role.sql"

	val container: PostgreSQLContainer by lazy {
		PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"))
			// Init script tạo role ứng dụng kstudy_app (migration V3 cấp quyền cho role này)
			.withInitScript(INIT_SCRIPT)
			// Chỉ có tác dụng khi người dùng bật testcontainers.reuse.enable=true trong ~/.testcontainers.properties; chưa bật thì bỏ qua, container vẫn dọn khi JVM thoát
			.withReuse(true)
			// DB chỉ dùng cho test: tắt fsync/ghi đồng bộ cho nhanh (không ảnh hưởng ý nghĩa test); nhiều Spring context được cache cùng lúc, mỗi context một pool nên cần nhiều kết nối
			.withCommand(
				"postgres",
				"-c", "fsync=off",
				"-c", "synchronous_commit=off",
				"-c", "full_page_writes=off",
				"-c", "max_connections=1000",
			)
			.also { it.start() }
	}

	// Dọn mọi bảng nghiệp vụ bằng quyền chủ sở hữu (TRUNCATE không kích hoạt trigger chống sửa audit_logs). Dùng cho các lớp test
	// không kế thừa IntegrationTest, để không dính dữ liệu của lớp chạy trước và để lại ít nhất có thể cho lớp chạy sau.
	fun truncateAll() {
		container.createConnection("").use { c ->
			c.createStatement().use {
				it.execute(
					"TRUNCATE leave_request_attachments, leave_requests, attendance_records, attendance_sessions, class_members, classes, devices, " +
						"refresh_tokens, audit_logs, users RESTART IDENTITY CASCADE"
				)
			}
		}
	}
}

// KHÔNG đăng ký container làm bean (trước đây @Bean @ServiceConnection): bean container thì Spring quản lý vòng đời, và khi MỘT context bị đóng
// (cache context đầy → loại context cũ) TestcontainersLifecycleBeanPostProcessor gọi close() → container DÙNG CHUNG chết với mọi context khác
// (HikariPool total=0, "Connection is not available", test treo). Chỉ đưa thông tin kết nối; container sống tới khi JVM thoát (Ryuk dọn).
@TestConfiguration(proxyBeanMethods = false)
class TestcontainersConfiguration {

	@Bean
	fun postgresConnectionDetails(): JdbcConnectionDetails {
		val c = SharedPostgres.container
		return object : JdbcConnectionDetails {
			override fun getJdbcUrl(): String = c.jdbcUrl
			override fun getUsername(): String = c.username
			override fun getPassword(): String = c.password
		}
	}

	// @ServiceConnection trước đây cung cấp cả thông tin kết nối cho Flyway (role chủ sở hữu của container); thiếu bean này Flyway lấy spring.flyway.user trong yml
	@Bean
	fun flywayConnectionDetails(): FlywayConnectionDetails {
		val c = SharedPostgres.container
		return object : FlywayConnectionDetails {
			override fun getJdbcUrl(): String = c.jdbcUrl
			override fun getUsername(): String = c.username
			override fun getPassword(): String = c.password
		}
	}
}
