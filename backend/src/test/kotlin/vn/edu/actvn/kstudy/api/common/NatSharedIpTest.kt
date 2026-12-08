package vn.edu.actvn.kstudy.api.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.ResultActions
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.auth.TokenService
import vn.edu.actvn.kstudy.api.config.AppProperties
import vn.edu.actvn.kstudy.api.user.Role

// U4 (bước 10): NAT Wi-Fi trường. Trước đây MỌI giới hạn tần suất đếm theo IP kết nối: `check-in-per-minute: 20` mỗi IP, `auth-per-minute: 10` mỗi IP (kể cả /api/auth/refresh)
// và 8 request đồng thời mỗi IP, nên một lớp 60 sinh viên sau một IP Wi-Fi bị 429 hàng loạt. Nay: endpoint ĐÃ XÁC THỰC đếm theo id người dùng (bộ lọc đặt SAU Spring Security),
// trần IP của chúng chỉ còn là lưới đỡ cao; endpoint chưa xác thực (đăng nhập, đăng ký) vẫn theo IP (và theo tên đăng nhập); refresh/logout có bộ đếm riêng.
// Lớp này dùng GIÁ TRỊ MẶC ĐỊNH THẬT của trần IP (qua DynamicPropertySource, ghi đè application-test.yml vốn đặt 100000) cho các endpoint đã xác thực.
@TestPropertySource(
    properties = [
        "app.rate-limit.user-check-in-per-minute=20",
        "app.rate-limit.user-general-per-minute=120",
        "app.rate-limit.user-auth-per-minute=10",
        // Đăng nhập/đăng ký: giá trị mặc định thật (đối chứng "brute-force từ một IP vẫn bị chặn như cũ")
        "app.rate-limit.auth-per-minute=10",
        "app.rate-limit.refresh-per-minute=60",
    ],
)
class NatSharedIpTest : IntegrationTest() {
    @Autowired lateinit var tokens: TokenService

    companion object {
        private val windowCounter = java.util.concurrent.atomic.AtomicInteger()

        @JvmStatic
        @DynamicPropertySource
        fun realIpCeilings(registry: DynamicPropertyRegistry) {
            val d = AppProperties.RateLimit()
            registry.add("app.rate-limit.check-in-per-minute") { d.checkInPerMinute }
            registry.add("app.rate-limit.general-per-minute") { d.generalPerMinute }
            registry.add("app.rate-limit.download-per-minute") { d.downloadPerMinute }
        }
    }

    private val natIp = "10.77.0.5"

    // Bộ đếm sống trong RAM của context dùng chung giữa các test và cửa sổ tính theo đồng hồ test (đứng yên ở START sau mỗi test): mỗi test dời sang một cửa sổ phút MỚI,
    // nên bộ đếm theo IP và theo id người dùng (id lại bắt đầu từ 1 sau TRUNCATE) không dây sang test khác.
    @org.junit.jupiter.api.BeforeEach
    fun freshRateLimitWindow() {
        clock.now = clock.now.plus(java.time.Duration.ofMinutes(3L * (windowCounter.incrementAndGet())))
    }

    // Token cấp thẳng (không đi qua /api/auth/login để khỏi tốn bcrypt và khỏi dính giới hạn đăng nhập của chính bài test)
    private fun studentToken(n: Int): String =
        tokens.issue(createUser("nat%02d".format(n), Role.STUDENT, "NAT%02d".format(n))).accessToken

    private fun checkIn(token: String, ip: String = natIp): ResultActions = postFrom("/api/attendance/check-in", emptyMap<String, Any>(), ip, token = token)

    @Test
    fun `60 sinh vien khac nhau sau cung mot IP diem danh trong mot phut khong bi 429 vi IP`() {
        val statuses = (1..60).map { n -> checkIn(studentToken(n)).andReturn().response.status }
        assertThat(statuses.count { it == 429 }).describedAs("không sinh viên nào được bị 429 chỉ vì cùng IP: $statuses").isZero()
        // Request tới được tầng nghiệp vụ (thân rỗng thì 400 kiểm tra dữ liệu), không bị chặn ở bộ lọc
        assertThat(statuses).containsOnly(400)
    }

    @Test
    fun `60 sinh vien cung IP goi cac endpoint chung (hoi so, danh sach lop) cung khong bi 429 vi IP`() {
        val statuses = (1..60).flatMap { n ->
            val token = studentToken(n)
            listOf(getFrom("/api/me", natIp, token = token), getFrom("/api/classes", natIp, token = token)).map { it.andReturn().response.status }
        }
        assertThat(statuses.count { it == 429 }).describedAs("120 request từ 60 sinh viên cùng IP: $statuses").isZero()
    }

    @Test
    fun `mot sinh vien spam diem danh van bi 429 theo id nguoi dung, sinh vien khac cung IP khong bi anh huong`() {
        val spammer = studentToken(1)
        val other = studentToken(2)
        val statuses = (1..25).map { checkIn(spammer).andReturn().response }
        assertThat(statuses.take(20).map { it.status }).describedAs("20 lượt đầu (trần theo người dùng) không bị 429").doesNotContain(429)
        assertThat(statuses.drop(20).map { it.status }).describedAs("lượt thứ 21 trở đi bị 429").containsOnly(429)
        statuses.last().let {
            assertThat(it.getHeader("Retry-After")).describedAs("429 phải có Retry-After").isNotNull()
            assertThat(it.getContentAsString(Charsets.UTF_8)).contains("\"code\":\"RATE_LIMITED\"")
        }
        assertThat(checkIn(other).andReturn().response.status).describedAs("người dùng khác cùng IP vẫn được phục vụ").isNotEqualTo(429)
    }

    @Test
    fun `bo dem theo nguoi dung khong bi lach bang doi IP, moi IP deu cung mot bo dem cua nguoi dung`() {
        val token = studentToken(1)
        val statuses = (1..25).map { n -> checkIn(token, ip = "10.88.0.${n + 1}").andReturn().response.status }
        assertThat(statuses.take(20)).doesNotContain(429)
        assertThat(statuses.drop(20)).describedAs("đổi IP mỗi lần không né được trần theo người dùng").containsOnly(429)
    }

    @Test
    fun `tran chung theo nguoi dung (120 mot phut) chan mot nguoi dung spam, khong anh huong nguoi khac`() {
        val spammer = studentToken(1)
        val other = studentToken(2)
        val statuses = (1..125).map { getFrom("/api/me", natIp, token = spammer).andReturn().response.status }
        assertThat(statuses.take(120)).doesNotContain(429)
        assertThat(statuses.drop(120)).containsOnly(429)
        assertThat(getFrom("/api/me", natIp, token = other).andReturn().response.status).isEqualTo(200)
    }

    @Test
    fun `request chua xac thuc (khong token hoac token sai) khong dem vao bo dem nguoi dung va van bi 401`() {
        val token = studentToken(1)
        repeat(30) { assertThat(getFrom("/api/me", "10.99.0.1").andReturn().response.status).isEqualTo(401) }
        repeat(30) { assertThat(getFrom("/api/me", "10.99.0.2", token = "token.gia.mao").andReturn().response.status).isEqualTo(401) }
        // Người dùng thật vẫn còn nguyên hạn mức
        assertThat(getFrom("/api/me", "10.99.0.3", token = token).andReturn().response.status).isEqualTo(200)
    }

    @Test
    fun `dang nhap brute-force tu mot IP van bi chan nhu cu, khong phai theo nguoi dung`() {
        val statuses = (1..14).map { n ->
            postFrom("/api/auth/login", mapOf("username" to "khong-co-$n", "password" to "SaiMatKhau-123"), "10.66.0.9").andReturn().response.status
        }
        assertThat(statuses.take(10)).describedAs("10 lượt đầu tới được AuthService (401)").containsOnly(401)
        assertThat(statuses.drop(10)).describedAs("từ lượt 11 trong một phút: 429 theo IP").containsOnly(429)
        // IP khác không bị ảnh hưởng
        assertThat(postFrom("/api/auth/login", mapOf("username" to "khong-co-1", "password" to "SaiMatKhau-123"), "10.66.0.10").andReturn().response.status).isEqualTo(401)
    }

    @Test
    fun `refresh co bo dem rieng 60 mot phut theo IP, khong an vao 10 luot cua dang nhap va nguoc lai`() {
        val ip = "10.55.0.7"
        // 30 lượt refresh (token sai -> 401) vượt xa 10 lượt của "auth" nhưng không bị 429
        val refresh = (1..30).map { postFrom("/api/auth/refresh", mapOf("refreshToken" to "khong-co-token-nay-$it"), ip).andReturn().response.status }
        assertThat(refresh).describedAs("30 lượt refresh từ một IP: $refresh").containsOnly(401)
        // Đăng nhập cùng IP vẫn còn đủ 10 lượt của riêng nó
        val logins = (1..10).map { postFrom("/api/auth/login", mapOf("username" to "khong-co-$it", "password" to "SaiMatKhau-123"), ip).andReturn().response.status }
        assertThat(logins).describedAs("refresh không được tiêu hao bộ đếm đăng nhập").containsOnly(401)
        assertThat(postFrom("/api/auth/login", mapOf("username" to "khong-co-11", "password" to "SaiMatKhau-123"), ip).andReturn().response.status).isEqualTo(429)
        // Refresh vẫn có trần riêng: 60 lượt/phút/IP (đã dùng 30)
        val more = (31..65).map { postFrom("/api/auth/refresh", mapOf("refreshToken" to "khong-co-token-nay-$it"), ip).andReturn().response.status }
        assertThat(more.take(30)).containsOnly(401)
        assertThat(more.drop(30)).describedAs("từ lượt 61: 429").containsOnly(429)
    }

    @Test
    fun `logout dung chung bo dem voi refresh (lop hoc dang xuat cung luc khong bi chan boi 10 luot cua dang nhap)`() {
        val ip = "10.55.0.8"
        val statuses = (1..30).map { postFrom("/api/auth/logout", mapOf("refreshToken" to "khong-co-token-nay-$it"), ip).andReturn().response.status }
        assertThat(statuses).describedAs("logout của 30 máy cùng IP: $statuses").doesNotContain(429)
    }

    @Test
    fun `doi mat khau (da xac thuc) khong an vao 10 luot dang nhap cua IP nhung co tran rieng 10 mot phut theo nguoi dung`() {
        val ip = "10.55.0.9"
        // 12 sinh viên khác nhau cùng đổi mật khẩu lần đầu từ một IP: không ai bị 429 vì IP
        val statuses = (1..12).map { n ->
            val token = studentToken(n)
            postFrom("/api/auth/change-password", mapOf("currentPassword" to "SaiMatKhau-1", "newPassword" to "MatKhauMoi-Tot-123"), ip, token = token).andReturn().response.status
        }
        assertThat(statuses).describedAs("đổi mật khẩu của 12 người dùng cùng IP: $statuses").doesNotContain(429)
        // Một người dùng thử mật khẩu hiện tại liên tục (dò mật khẩu bằng token đánh cắp) bị chặn sau 10 lượt/phút
        val token = studentToken(40)
        val attempts = (1..13).map {
            postFrom("/api/auth/change-password", mapOf("currentPassword" to "SaiMatKhau-$it", "newPassword" to "MatKhauMoi-Tot-123"), ip, token = token).andReturn().response.status
        }
        assertThat(attempts.drop(10)).describedAs("từ lượt 11: 429 theo người dùng: $attempts").containsOnly(429)
    }
}

// Trần IP mặc định phải đủ rộng cho một lớp sau NAT, và đủ chặt cho endpoint chưa xác thực
class RateLimitDefaultsTest {
    @Test
    fun `tran IP cua endpoint da xac thuc la luoi do cao, tran theo nguoi dung giu muc cu, dang nhap giu 10`() {
        val d = AppProperties.RateLimit()
        assertThat(d.authPerMinute).describedAs("đăng nhập/đăng ký chưa xác thực: vẫn 10/phút/IP").isEqualTo(10)
        assertThat(d.checkInPerMinute).describedAs("trần IP điểm danh: đủ cho lớp 60 sinh viên (+ dư)").isGreaterThanOrEqualTo(180)
        assertThat(d.generalPerMinute).describedAs("trần IP chung: >= 60 sinh viên x 2 lượt/phút").isGreaterThanOrEqualTo(600)
        assertThat(d.downloadPerMinute).isGreaterThanOrEqualTo(120)
        assertThat(d.refreshPerMinute).isGreaterThanOrEqualTo(30)
        assertThat(d.userCheckInPerMinute).isEqualTo(20)
        assertThat(d.userGeneralPerMinute).isEqualTo(120)
        assertThat(d.userDownloadPerMinute).isEqualTo(30)
        assertThat(d.userAuthPerMinute).isEqualTo(10)
        assertThat(d.trustedNatCidrs).describedAs("mặc định không tin CIDR NAT nào").isEmpty()
        assertThat(d.trustedNatMultiplier).isGreaterThanOrEqualTo(1)
    }
}
