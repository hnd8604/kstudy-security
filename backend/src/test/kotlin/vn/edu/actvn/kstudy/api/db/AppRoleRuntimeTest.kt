package vn.edu.actvn.kstudy.api.db

import vn.edu.actvn.kstudy.api.attendance.SessionAutoCloser
import vn.edu.actvn.kstudy.api.SharedPostgres
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.junit.jupiter.api.BeforeEach
import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.ObjectMapper
import vn.edu.actvn.kstudy.api.TestClockConfig
import vn.edu.actvn.kstudy.api.TestcontainersConfiguration
import vn.edu.actvn.kstudy.api.classroom.ClassMember
import vn.edu.actvn.kstudy.api.classroom.ClassMemberRepository
import vn.edu.actvn.kstudy.api.classroom.CourseClass
import vn.edu.actvn.kstudy.api.classroom.CourseClassRepository
import vn.edu.actvn.kstudy.api.user.Role
import vn.edu.actvn.kstudy.api.user.User
import vn.edu.actvn.kstudy.api.user.UserRepository
import java.time.Clock

// M4: kiểm tra đúng cấu hình production: Flyway chạy bằng role chủ sở hữu của container, còn ỨNG DỤNG (DataSource chính,
// Hibernate, JdbcTemplate) chạy bằng role kstudy_app không phải superuser. Luồng đăng nhập → gửi đơn → duyệt → tải tệp phải
// chạy được hết với quyền hạn chế đó, còn UPDATE/DELETE trên audit_logs thì bị Postgres từ chối.
// Không kế thừa IntegrationTest vì lớp đó TRUNCATE bằng quyền chủ sở hữu.
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class, TestClockConfig::class, AppRoleRuntimeTest.AppRoleConnection::class)
class AppRoleRuntimeTest {
    @TestConfiguration(proxyBeanMethods = false)
    class AppRoleConnection {
        // Ghi đè thông tin kết nối của DataSource chính: cùng database, nhưng role ứng dụng
        @Bean
        @Primary
        fun appRoleConnectionDetails(): JdbcConnectionDetails = object : JdbcConnectionDetails {
            override fun getJdbcUrl(): String = SharedPostgres.container.jdbcUrl
            override fun getUsername(): String = "kstudy_app"
            override fun getPassword(): String = "kstudy_app_test"
        }
    }

    // Container Postgres dùng chung (SharedPostgres): dọn dữ liệu của lớp chạy trước. Tắt bộ tự đóng phiên chạy theo lịch (mỗi phút) của context đang được cache,
    // vì nó sẽ chạy trên DB dùng chung với các lớp khác (IntegrationTest cũng làm như vậy, xem ghi chú ở đó).
    @MockitoBean lateinit var sessionAutoCloser: SessionAutoCloser

    @BeforeEach
    fun resetSharedDatabase() = SharedPostgres.truncateAll()

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var mapper: ObjectMapper
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var users: UserRepository
    @Autowired lateinit var classes: CourseClassRepository
    @Autowired lateinit var members: ClassMemberRepository
    @Autowired lateinit var clock: Clock

    private val password = "Matkhau123"
    private val hash = org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(12).encode(password)!!
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + "NOI-DUNG-ANH".toByteArray()

    private fun user(username: String, role: Role, code: String? = null) =
        users.save(User(username, hash, role, "Người dùng $username", code).apply { createdAt = clock.instant() })

    private fun login(username: String): String {
        val body = mapper.writeValueAsString(mapOf("username" to username, "password" to password))
        val res = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk).andReturn()
        return JsonPath.read(res.response.contentAsString, "$.accessToken")
    }

    @Test
    fun `ung dung chay bang role khong phai superuser, luong dang nhap - gui don - duyet - tai tep van chay, UPDATE DELETE audit bi tu choi`() {
        // Ứng dụng thật sự đang dùng role hạn chế
        assertThat(jdbc.queryForObject("SELECT current_user", String::class.java)).isEqualTo("kstudy_app")
        assertThat(jdbc.queryForObject("SELECT rolsuper FROM pg_roles WHERE rolname = current_user", Boolean::class.java)).isFalse()

        val teacher = user("gv01", Role.TEACHER)
        val student = user("sv01", Role.STUDENT, "AT1")
        val classId = classes.save(CourseClass("AT18A", "2026-2027", "301", teacher.id!!, clock.instant(), schedule = vn.edu.actvn.kstudy.api.IntegrationTest.ALL_WEEK_SCHEDULE)).id!!
        members.save(ClassMember(classId, student.id!!))
        val studentToken = login("sv01")
        val teacherToken = login("gv01")

        val data = MockMultipartFile("data", null, "application/json", mapper.writeValueAsBytes(mapOf("reason" to "Em bị ốm", "leaveDate" to java.time.LocalDate.now(clock).plusDays(1).toString())))
        val created = mockMvc.perform(
            multipart("/api/classes/$classId/leave-requests").file(data).file(MockMultipartFile("files", "a.png", "image/png", png))
                .header("Authorization", "Bearer $studentToken")
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        val id = JsonPath.read<Int>(created, "$.id")
        val att = JsonPath.read<Int>(created, "$.attachments[0].id")

        mockMvc.perform(post("/api/leave-requests/$id/approve").header("Authorization", "Bearer $teacherToken")).andExpect(status().isOk)
        // Tải tệp là StreamingResponseBody chạy bất đồng bộ: lượt dispatch đầu chỉ báo "đã bắt đầu" (status 200 chưa có thân). Phải chờ luồng ghi XONG
        // rồi dispatch lại như container thật, mới kiểm được thân tệp (đọc tệp đã giải mã bằng role kstudy_app thật sự chạy hết, không chỉ qua bước đầu).
        val firstDispatch = mockMvc.perform(get("/api/leave-requests/$id/attachments/$att").header("Authorization", "Bearer $studentToken")).andExpect(status().isOk).andReturn()
        val downloaded = if (firstDispatch.request.isAsyncStarted) {
            firstDispatch.asyncResult // chờ luồng ghi xong (hoặc lỗi thì ném ra ở đây)
            mockMvc.perform(asyncDispatch(firstDispatch)).andExpect(status().isOk).andReturn()
        } else firstDispatch
        assertThat(downloaded.response.contentAsByteArray).describedAs("thân tệp tải về phải đúng từng byte với tệp đã gửi").isEqualTo(png)
        assertThat(downloaded.response.getHeader("Content-Length")).isEqualTo(png.size.toString())
        mockMvc.perform(get("/api/leave-requests/$id").header("Authorization", "Bearer $teacherToken")).andExpect(status().isOk)

        val actions = jdbc.queryForList("SELECT action FROM audit_logs ORDER BY id", String::class.java)
        assertThat(actions).contains("LOGIN_SUCCESS", "LEAVE_REQUESTED", "LEAVE_APPROVED", "LEAVE_ATTACHMENT_DOWNLOADED", "LEAVE_VIEWED")

        // Chính DataSource của ứng dụng bị từ chối khi sửa/xóa nhật ký hoặc tắt trigger
        assertThatThrownBy { jdbc.update("UPDATE audit_logs SET actor_username = 'ke-gian' WHERE id = 1") }.hasStackTraceContaining("permission denied")
        assertThatThrownBy { jdbc.update("DELETE FROM audit_logs") }.hasStackTraceContaining("permission denied")
        assertThatThrownBy { jdbc.execute("ALTER TABLE audit_logs DISABLE TRIGGER trg_audit_logs_append_only") }.hasStackTraceContaining("must be owner")
    }
}
