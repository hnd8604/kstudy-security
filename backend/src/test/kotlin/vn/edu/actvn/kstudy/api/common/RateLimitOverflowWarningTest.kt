package vn.edu.actvn.kstudy.api.common

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import vn.edu.actvn.kstudy.api.MutableClock
import vn.edu.actvn.kstudy.api.TestClockConfig
import vn.edu.actvn.kstudy.api.auth.LoginRateLimiter
import vn.edu.actvn.kstudy.api.config.AppProperties
import vn.edu.actvn.kstudy.api.crypto.CryptoService
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import java.time.Duration

// S6: khi bộ đếm đầy thì fail-open + CẢNH BÁO có giới hạn tần suất (mỗi cửa sổ tối đa một dòng), và dòng cảnh báo không chứa IP/tên đăng nhập.
// Bộ đếm theo tên đăng nhập có khóa HMAC (độ dài cố định) và trần riêng. Thuần đơn vị.
class RateLimitOverflowWarningTest {
    private val clock = MutableClock(TestClockConfig.START)

    private fun <T> captureWarnings(block: () -> T): Pair<T, List<String>> {
        val logger = LoggerFactory.getLogger(FixedWindowRateLimiter::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        val old = logger.level
        logger.level = Level.ALL
        logger.addAppender(appender)
        try {
            val result = block()
            return result to appender.list.filter { it.level == Level.WARN }.map { it.formattedMessage }
        } finally {
            logger.detachAppender(appender)
            logger.level = old
        }
    }

    @Test
    fun `day tran chi ghi MOT canh bao moi cua so, khong ghi IP, dem so luot cho qua`() {
        val limiter = FixedWindowRateLimiter(1, Duration.ofMinutes(1), clock, maxKeys = 10, name = "kiem-tra")
        val (_, warnings) = captureWarnings {
            repeat(10) { limiter.tryAcquire("khoa-$it") }
            repeat(1000) { limiter.tryAcquire("203.0.113.${it % 250}-ten-$it") } // 1000 lượt tràn trong cùng một cửa sổ
            clock.advance(Duration.ofMinutes(1))
            repeat(10) { limiter.tryAcquire("w2-khoa-$it") }
            repeat(1000) { limiter.tryAcquire("198.51.100.${it % 250}-ten-$it") } // cửa sổ sau tràn tiếp
        }
        assertThat(limiter.overflowCount).describedAs("mọi lượt tràn đều được đếm").isEqualTo(2000)
        assertThat(warnings).describedAs("2000 lượt tràn, 2 cửa sổ: đúng 2 dòng cảnh báo").hasSize(2)
        warnings.forEach {
            assertThat(it).contains("kiem-tra", "fail-open")
            assertThat(it).describedAs("không ghi IP hay tên đăng nhập").doesNotContain("203.0.113", "198.51.100", "ten-", "khoa-")
        }
    }

    @Test
    fun `khong day tran thi khong co canh bao va khong dem tran`() {
        val limiter = FixedWindowRateLimiter(1, Duration.ofMinutes(1), clock, maxKeys = 100, name = "kiem-tra")
        val (_, warnings) = captureWarnings { repeat(100) { limiter.tryAcquire("khoa-$it") } }
        assertThat(warnings).isEmpty()
        assertThat(limiter.overflowCount).isZero()
    }

    private val keys = "dGVzdC1hZXMta2V5LWZvci1nY20tMzItYnl0ZXMtISE="
    private fun props(usernameMax: Int) = AppProperties(
        jwt = AppProperties.Jwt("x"), crypto = AppProperties.Crypto(keys, "dGVzdC1obWFjLWtleS1ibGluZC1pbmRleC0zMmJ5dGU="), qr = AppProperties.Qr("x"),
        rateLimit = AppProperties.RateLimit(loginPerUsernamePerMinute = 3, loginUsernameMaxKeys = usernameMax),
    )

    @Test
    fun `bo dem ten dang nhap day tran thi ten moi duoc cho qua co canh bao, ten da co van bi chan`() {
        val p = props(usernameMax = 50)
        val limiter = LoginRateLimiter(p, clock, CryptoService(p))
        val (_, warnings) = captureWarnings {
            repeat(50) { limiter.check("ten-$it") } // kẻ tấn công chọn 50 tên tùy ý, làm đầy bộ đếm
            // Tên mới khi đầy: không bị 429 (trước đây mọi tên mới bị 429 suốt cửa sổ)
            repeat(30) { limiter.check("nguoi-dung-that-$it") }
            // Tên đã có trong bộ đếm vẫn bị chặn đúng hạn mức 3
            limiter.check("ten-1"); limiter.check("ten-1")
            val blocked = runCatching { limiter.check("ten-1") }.exceptionOrNull()
            assertThat(blocked).isInstanceOf(ApiException::class.java)
            assertThat((blocked as ApiException).status.value()).isEqualTo(429)
        }
        assertThat(limiter.overflowCount).isEqualTo(30)
        assertThat(warnings).hasSize(1)
        assertThat(warnings.single()).doesNotContain("nguoi-dung-that", "ten-")
        // Cùng một tên viết khác hoa/thường/khoảng trắng là MỘT khóa (khớp chuẩn hóa của AuthService.login)
        val other = LoginRateLimiter(p, clock, CryptoService(p))
        repeat(3) { other.check("  SV01 ") }
        assertThat(runCatching { other.check("sv01") }.exceptionOrNull()).isInstanceOf(ApiException::class.java)
    }

    @Test
    fun `khoa HMAC cua ten dang nhap khong chua ten va co do dai co dinh`() {
        val p = props(usernameMax = 10)
        val crypto = CryptoService(p)
        val short = crypto.blindIndex("login-rate-limit:a")
        val long = crypto.blindIndex("login-rate-limit:" + "x".repeat(100))
        assertThat(short).hasSize(64)
        assertThat(long).hasSize(64)
    }

    // Qua RateLimitFilter THẬT (đường dẫn thật, IP thật): mỗi bộ đếm (auth, check-in, general, download) cảnh báo riêng tối đa MỘT dòng mỗi cửa sổ,
    // và dòng đó không chứa IP của người dùng (IP là dữ liệu cá nhân, kẻ tấn công còn có thể chèn chuỗi lạ làm bẩn log nếu IP bị ghi nguyên văn).
    @Test
    fun `RateLimitFilter day tran moi bo dem canh bao dung mot dong moi cua so, khong ghi IP cua ai`() {
        val props = AppProperties(
            jwt = AppProperties.Jwt("x"), crypto = AppProperties.Crypto("x", "x"), qr = AppProperties.Qr("x"),
            rateLimit = AppProperties.RateLimit(generalPerMinute = 5, authPerMinute = 5, maxKeys = 5),
        )
        val filter = RateLimitFilter(props, clock, NatPolicy(props))
        fun hit(path: String, ip: String): Int {
            val request = MockHttpServletRequest("GET", path).apply { remoteAddr = ip }
            return MockHttpServletResponse().also { filter.doFilter(request, it, MockFilterChain()) }.status
        }

        val (statuses, warnings) = captureWarnings {
            // Mỗi cửa sổ: 5 IP đầu lấp đầy bộ đếm chung và bộ đếm đăng nhập, 300 IP sau tràn
            val all = mutableListOf<Int>()
            repeat(2) {
                repeat(5) { all += hit("/api/classes", "198.51.100.${it + 1}"); all += hit("/api/auth/login", "198.51.100.${it + 1}") }
                repeat(300) { all += hit("/api/classes", "203.0.113.${it % 250 + 1}"); all += hit("/api/auth/login", "203.0.113.${it % 250 + 1}") }
                clock.advance(Duration.ofMinutes(1))
            }
            all
        }
        assertThat(statuses).describedAs("tràn là fail-open: không có 429 nào cho IP mới").containsOnly(200)
        // 2 bộ đếm (general, auth) x 2 cửa sổ = 4 dòng
        assertThat(warnings).hasSize(4)
        assertThat(warnings.count { it.contains("'general'") }).isEqualTo(2)
        assertThat(warnings.count { it.contains("'auth'") }).isEqualTo(2)
        warnings.forEach { assertThat(it).describedAs("không ghi IP").doesNotContain("198.51.100", "203.0.113") }
    }
}
