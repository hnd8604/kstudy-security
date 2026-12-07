package vn.edu.actvn.kstudy.api

import com.jayway.jsonpath.JsonPath
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.ObjectMapper
import vn.edu.actvn.kstudy.api.attendance.SessionAutoCloser
import vn.edu.actvn.kstudy.api.user.Role
import vn.edu.actvn.kstudy.api.user.User
import vn.edu.actvn.kstudy.api.user.UserRepository
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

// Đồng hồ tua được, để test các trường hợp phụ thuộc thời gian (QR hết hạn, khóa tài khoản tự mở...).
// withZone trả về một "góc nhìn" cùng thời điểm nhưng đúng múi giờ được hỏi (trước đây bỏ qua múi giờ, nên
// LocalDate.now(clock.withZone(Asia/Ho_Chi_Minh)) trong service luôn ra ngày theo UTC và không test được biên nửa đêm).
class MutableClock(var now: Instant) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId?): Clock = if (zone == null || zone == ZoneOffset.UTC) this else ZonedView(this, zone)
    override fun instant(): Instant = now
    fun advance(duration: Duration) {
        now = now.plus(duration)
    }

    private class ZonedView(private val base: MutableClock, private val zone: ZoneId) : Clock() {
        override fun getZone(): ZoneId = zone
        override fun withZone(zone: ZoneId?): Clock = base.withZone(zone)
        override fun instant(): Instant = base.instant()
    }
}

@TestConfiguration(proxyBeanMethods = false)
class TestClockConfig {
    @Bean
    @Primary
    fun mutableClock() = MutableClock(START)

    companion object {
        val START: Instant = Instant.parse("2026-12-04T02:00:00Z")
    }
}

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class, TestClockConfig::class)
abstract class IntegrationTest {
    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var mapper: ObjectMapper
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var users: UserRepository
    @Autowired lateinit var clock: MutableClock

    // Tắt bộ tự đóng phiên chạy THEO LỊCH (mỗi phút): đồng hồ test hay bị tua quá hạn phiên, nên đúng lúc bộ này chạy thì nó
    // đóng phiên giữa chừng và làm test đỏ ngẫu nhiên (đã gặp ở LeaveAbuseTest). Logic đóng phiên vẫn được test qua
    // SessionService.closeExpired() (SessionAutoCloseTest) và endpoint đóng phiên.
    @MockitoBean lateinit var sessionAutoCloser: SessionAutoCloser

    @BeforeEach
    fun resetState() {
        // TRUNCATE không kích hoạt trigger theo dòng, nên xóa được cả audit_logs giữa các test
        jdbc.execute(
            "TRUNCATE leave_request_attachments, leave_requests, attendance_records, attendance_sessions, class_members, classes, devices, " +
                "refresh_tokens, audit_logs, users RESTART IDENTITY CASCADE"
        )
        clock.now = TestClockConfig.START
    }

    // Băm mật khẩu của người dùng mẫu. Mặc định cost 4 (xác minh ~1 ms): các test không xoay quanh thời gian bcrypt không cần đợi 0,25 giây mỗi lượt đăng nhập
    // (LeaveAttackTestBase đăng nhập 7 người mỗi test). Test nào dựa vào việc bcrypt chậm để mở rộng cửa sổ race thì ghi đè bằng PASSWORD_HASH_COST_12.
    // Việc xác minh luôn theo cost ghi trong chuỗi băm nên hành vi đăng nhập không đổi; cost 12 của ứng dụng (SecurityConfig) vẫn dùng cho mật khẩu mới.
    protected open val passwordHash: String get() = PASSWORD_HASH

    fun createUser(username: String, role: Role, studentCode: String? = null, mustChangePassword: Boolean = false): User =
        users.save(
            User(username, passwordHash, role, "Người dùng $username", studentCode).apply {
                this.mustChangePassword = mustChangePassword
                createdAt = clock.instant()
            }
        )

    fun login(username: String, password: String = PASSWORD): String =
        json(post("/api/auth/login", mapOf("username" to username, "password" to password)).andExpect(status().isOk), "$.accessToken")

    fun get(url: String, token: String? = null): ResultActions = mockMvc.perform(MockMvcRequestBuilders.get(url).auth(token)).completeAsync()

    // Tải tệp minh chứng trả StreamingResponseBody (chạy bất đồng bộ, S2): chờ luồng ghi xong (lúc đó chỗ trong semaphore tải cũng đã nhả)
    // rồi dispatch lại như container thật, để test đọc được toàn bộ response như với request đồng bộ.
    fun ResultActions.completeAsync(): ResultActions {
        val result = andReturn()
        if (!result.request.isAsyncStarted) return this
        result.asyncResult
        return mockMvc.perform(MockMvcRequestBuilders.asyncDispatch(result))
    }

    fun post(url: String, body: Any? = null, token: String? = null): ResultActions =
        mockMvc.perform(MockMvcRequestBuilders.post(url).auth(token).jsonBody(body))

    fun put(url: String, body: Any?, token: String? = null): ResultActions =
        mockMvc.perform(MockMvcRequestBuilders.put(url).auth(token).jsonBody(body))

    // Gửi request giả như đến từ remoteAddr (và có thể kèm X-Forwarded-For hoặc header bất kỳ trong extraHeaders). Ứng dụng KHÔNG tin các header
    // về IP client (không còn proxy, server.forward-headers-strategy = none), nên remoteAddr ở đây chính là IP kết nối mà ứng dụng thấy,
    // còn các header đi kèm chỉ để chứng minh chúng không đổi được gì.
    fun postFrom(
        url: String, body: Any?, remoteAddr: String, forwardedFor: String? = null, token: String? = null, extraHeaders: Map<String, String> = emptyMap(),
    ): ResultActions =
        mockMvc.perform(
            MockMvcRequestBuilders.post(url).jsonBody(body).auth(token).from(remoteAddr, forwardedFor, extraHeaders)
        )

    fun getFrom(
        url: String, remoteAddr: String, forwardedFor: String? = null, token: String? = null, extraHeaders: Map<String, String> = emptyMap(),
    ): ResultActions =
        mockMvc.perform(MockMvcRequestBuilders.get(url).auth(token).from(remoteAddr, forwardedFor, extraHeaders)).completeAsync()

    fun MockHttpServletRequestBuilder.from(remoteAddr: String, forwardedFor: String? = null, extraHeaders: Map<String, String> = emptyMap()) = apply {
        with { request -> request.also { it.remoteAddr = remoteAddr } }
        if (forwardedFor != null) header("X-Forwarded-For", forwardedFor)
        extraHeaders.forEach { (name, value) -> header(name, value) }
    }

    fun <T> json(result: ResultActions, path: String): T = JsonPath.read(result.andReturn().response.contentAsString, path)

    fun auditActions(): List<String?> = jdbc.queryForList("SELECT action FROM audit_logs ORDER BY id", String::class.java)

    private fun MockHttpServletRequestBuilder.auth(token: String?) = apply {
        if (token != null) header("Authorization", "Bearer $token")
    }

    private fun MockHttpServletRequestBuilder.jsonBody(body: Any?) = apply {
        if (body != null) contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body))
    }

    companion object {
        const val PASSWORD = "Matkhau123"

        // Lịch học phủ mọi ngày, cả ngày: các test không xoay quanh giờ học mở phiên được ở bất kỳ thời điểm nào của đồng hồ test
        // (backend kiểm giờ học khi mở phiên). Test về giờ học thì đặt lịch riêng (ScheduleEnforcementTest).
        const val ALL_WEEK_SCHEDULE = "Thứ 2, Thứ 3, Thứ 4, Thứ 5, Thứ 6, Thứ 7, Chủ Nhật (00:00-23:59)"
        // Băm một lần cho mọi test, cost 4 (mức tối thiểu của bcrypt) cho nhanh
        val PASSWORD_HASH: String by lazy {
            org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(4).encode(PASSWORD)!!
        }

        // Cost 12 như production (~0,25 giây mỗi lượt xác minh) cho test cần cửa sổ race rộng
        val PASSWORD_HASH_COST_12: String by lazy {
            org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(12).encode(PASSWORD)!!
        }
    }
}
