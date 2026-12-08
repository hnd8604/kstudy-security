package vn.edu.actvn.kstudy.api.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import vn.edu.actvn.kstudy.api.MutableClock
import vn.edu.actvn.kstudy.api.TestClockConfig
import vn.edu.actvn.kstudy.api.config.AppProperties
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

// Trần số khóa của bộ đếm tần suất (FixedWindowRateLimiter.maxKeys). S6: khi đầy, khóa MỚI được CHO QUA (fail-open) thay vì 429: trước đây
// ~5.000 IP là đủ làm đầy bộ đếm và mọi người dùng mới bị 429 suốt cả phút (kẻ tấn công biến giới hạn tần suất thành công cụ DoS).
// Khóa đang có vẫn đếm và bị chặn đúng hạn mức; bộ nhớ không bao giờ vượt trần dù chạy qua nhiều cửa sổ. Thuần đơn vị (không cần Spring/DB).
class RateLimitKeyCapTest {
    private val clock = MutableClock(TestClockConfig.START) // START nằm đúng đầu một phút

    @Suppress("UNCHECKED_CAST")
    private fun keyCount(limiter: Any): Int {
        val field = FixedWindowRateLimiter::class.java.getDeclaredField("counters").apply { isAccessible = true }
        return (field.get(limiter) as ConcurrentHashMap<String, *>).size
    }

    @Test
    fun `khoa moi duoc cho qua suot ca cua so khi day, khong luu khoa, het cua so thi dem lai binh thuong, khong ro ri bo nho`() {
        val limiter = FixedWindowRateLimiter(5, Duration.ofMinutes(1), clock, maxKeys = 200)

        repeat(12) { window ->
            // Đầu cửa sổ: lấp đầy tới trần (cửa sổ sau đã có sẵn 1 khóa của "người dùng thật" từ cửa sổ trước)
            val room = 200 - keyCount(limiter)
            assertThat((1..room).map { limiter.tryAcquire("w$window-k$it") }).describedAs("cửa sổ $window: lấp đầy").containsOnly(true)
            assertThat(keyCount(limiter)).describedAs("cửa sổ $window").isEqualTo(200)

            // Đầy: người dùng "mới" được CHO QUA liên tục suốt cửa sổ (kể cả sát mép cuối), và việc cho qua không tạo thêm khóa
            assertThat((1..500).map { limiter.tryAcquire("w$window-moi-$it") }).containsOnly(true)
            clock.advance(Duration.ofSeconds(59))
            assertThat(limiter.tryAcquire("w$window-nguoi-dung-that")).describedAs("còn 1 giây của cửa sổ $window").isTrue()
            assertThat(limiter.secondsUntilReset()).isEqualTo(1)
            assertThat(keyCount(limiter)).describedAs("khóa được cho qua không được lưu").isEqualTo(200)

            // Đúng lúc sang cửa sổ mới: bộ nhớ đã dọn hết khóa cũ, người dùng thật được lưu và đếm bình thường
            clock.advance(Duration.ofSeconds(1))
            assertThat(limiter.tryAcquire("w$window-nguoi-dung-that")).describedAs("đầu cửa sổ ${window + 1}").isTrue()
            assertThat(keyCount(limiter)).describedAs("chỉ còn khóa của cửa sổ hiện tại").isEqualTo(1)
        }
    }

    @Test
    fun `khoa dang co van duoc dem va chan dung han muc ngay ca khi bo dem day`() {
        val limiter = FixedWindowRateLimiter(3, Duration.ofMinutes(1), clock, maxKeys = 50)
        assertThat(limiter.tryAcquire("nguoi-dung")).isTrue() // vào TRƯỚC khi đầy
        repeat(49) { limiter.tryAcquire("rac-$it") }
        assertThat(keyCount(limiter)).isEqualTo(50)

        assertThat(limiter.tryAcquire("nguoi-dung")).describedAs("lần 2 của khóa đã có").isTrue()
        assertThat(limiter.tryAcquire("nguoi-dung")).describedAs("lần 3").isTrue()
        assertThat(limiter.tryAcquire("nguoi-dung")).describedAs("lần 4 vượt hạn mức 3 vẫn bị chặn dù bộ đếm đầy").isFalse()
        assertThat(limiter.tryAcquire("nguoi-moi")).describedAs("khóa MỚI khi đầy: cho qua (fail-open)").isTrue()
    }

    // Cùng một kiểm tra nhưng đi qua RateLimitFilter thật (đường dẫn thật, IP thật, mặc định 50.000 khóa): chứng minh fail-open thật sự nối vào
    // bộ lọc: IP mới nhận 200 (không 429) khi bộ đếm đầy, IP đã có chỗ vẫn bị chặn đúng hạn mức, và sang cửa sổ mới thì đếm lại bình thường.
    @Test
    fun `RateLimitFilter day tran 50000 IP thi IP moi van duoc phuc vu, IP da co cho van bi chan dung han muc`() {
        val filter = RateLimitFilter(props(general = 3), clock, NatPolicy(props(general = 3)))
        fun hit(ip: String): MockHttpServletResponse {
            val request = MockHttpServletRequest("GET", "/api/classes").apply { remoteAddr = ip }
            return MockHttpServletResponse().also { filter.doFilter(request, it, MockFilterChain()) }
        }
        fun ipOf(i: Int) = "10.${i ushr 16}.${(i ushr 8) and 0xFF}.${i and 0xFF}"

        // 50.000 IP khác nhau lần lượt chiếm chỗ (mỗi IP một lượt)
        for (i in 0 until FixedWindowRateLimiter.DEFAULT_MAX_KEYS) assertThat(hit(ipOf(i)).status).describedAs("IP #$i").isEqualTo(200)

        // IP thứ 50.001 (người dùng hợp lệ, chưa từng thấy): KHÔNG bị 429, kể cả hàng chục lượt liên tiếp (không được lưu nên không bị đếm)
        repeat(20) { assertThat(hit("203.0.113.9").status).describedAs("IP mới khi bộ đếm đầy, lượt $it").isEqualTo(200) }

        // IP đã có chỗ vẫn dùng bình thường tới hạn mức 3 (đã dùng 1 lượt ở vòng đầu), rồi bị chặn
        assertThat(hit(ipOf(7)).status).isEqualTo(200)
        assertThat(hit(ipOf(7)).status).isEqualTo(200)
        val blocked = hit(ipOf(7))
        assertThat(blocked.status).describedAs("quá hạn mức 3").isEqualTo(429)
        assertThat(blocked.getHeader("Retry-After")).isEqualTo("60")
        assertThat(blocked.contentAsString).contains("\"code\":\"RATE_LIMITED\"")

        // Hết cửa sổ: IP từng được cho qua nay được lưu và đếm bình thường (hạn mức 3)
        clock.advance(Duration.ofMinutes(1))
        repeat(3) { assertThat(hit("203.0.113.9").status).isEqualTo(200) }
        assertThat(hit("203.0.113.9").status).describedAs("hạn mức 3 của cửa sổ mới").isEqualTo(429)
    }

    @Test
    fun `RateLimitFilter qua nhieu cua so lien tiep khong vuot tran khoa, khong ro ri RAM`() {
        val filter = RateLimitFilter(props(general = 3), clock, NatPolicy(props(general = 3)))
        val general = RateLimitFilter::class.java.getDeclaredField("general").apply { isAccessible = true }.get(filter)
        repeat(3) { window ->
            // Mỗi cửa sổ: tấn công bằng 60.000 IP khác nhau (nhiều hơn trần 50.000)
            for (i in 0 until 60_000) {
                val request = MockHttpServletRequest("GET", "/api/classes").apply { remoteAddr = "172.${16 + window}.${(i ushr 8) and 0xFF}.${i and 0xFF}" }
                filter.doFilter(request, MockHttpServletResponse(), MockFilterChain())
            }
            assertThat(keyCount(general)).describedAs("cửa sổ $window").isEqualTo(FixedWindowRateLimiter.DEFAULT_MAX_KEYS)
            clock.advance(Duration.ofMinutes(1))
        }
    }

    private fun props(general: Int) = AppProperties(
        jwt = AppProperties.Jwt("x"),
        crypto = AppProperties.Crypto("x", "x"),
        qr = AppProperties.Qr("x"),
        rateLimit = AppProperties.RateLimit(generalPerMinute = general),
    )
}
