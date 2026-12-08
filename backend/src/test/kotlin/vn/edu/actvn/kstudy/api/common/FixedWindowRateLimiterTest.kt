package vn.edu.actvn.kstudy.api.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import vn.edu.actvn.kstudy.api.MutableClock
import vn.edu.actvn.kstudy.api.TestClockConfig
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

// Test đơn vị (không cần Spring/DB) cho bộ đếm cửa sổ cố định dùng chung cho rate limit theo IP và theo tên đăng nhập.
class FixedWindowRateLimiterTest {
    private val clock = MutableClock(TestClockConfig.START) // START nằm đúng đầu một phút

    @Suppress("UNCHECKED_CAST")
    private fun keyCount(limiter: FixedWindowRateLimiter): Int {
        val field = FixedWindowRateLimiter::class.java.getDeclaredField("counters").apply { isAccessible = true }
        return (field.get(limiter) as ConcurrentHashMap<String, *>).size
    }

    @Test
    fun `chi cho dung limit lan moi cua so, het cua so thi dem lai tu 0, khoa nay khong anh huong khoa kia`() {
        val limiter = FixedWindowRateLimiter(3, Duration.ofMinutes(1), clock)
        assertThat((1..3).map { limiter.tryAcquire("a") }).containsOnly(true)
        assertThat((1..1000).map { limiter.tryAcquire("a") }).describedAs("dội 1000 lần vẫn bị chặn hết").containsOnly(false)
        assertThat(limiter.tryAcquire("b")).isTrue()

        clock.advance(Duration.ofSeconds(59))
        assertThat(limiter.tryAcquire("a")).describedAs("còn trong cửa sổ cũ").isFalse()
        clock.advance(Duration.ofSeconds(1))
        // Cửa sổ mới: 1000 lần bị chặn ở cửa sổ trước KHÔNG dồn sang (không có "nợ" kéo dài)
        assertThat((1..3).map { limiter.tryAcquire("a") }).containsOnly(true)
        assertThat(limiter.tryAcquire("a")).isFalse()
    }

    @Test
    fun `nhieu thread cung luc khong vuot qua limit`() {
        val limiter = FixedWindowRateLimiter(50, Duration.ofMinutes(1), clock)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(16)
        try {
            val start = java.util.concurrent.CountDownLatch(1)
            val futures = (1..16).map { pool.submit(java.util.concurrent.Callable { start.await(); (1..100).count { limiter.tryAcquire("k") } }) }
            start.countDown()
            assertThat(futures.sumOf { it.get() }).describedAs("1600 lần thử, đúng 50 lần được qua").isEqualTo(50)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `bo nho duoc don khi sang cua so moi, khoa cu khong ton tai mai`() {
        val limiter = FixedWindowRateLimiter(1, Duration.ofMinutes(1), clock)
        repeat(30_000) { limiter.tryAcquire("khoa-$it") }
        assertThat(keyCount(limiter)).isEqualTo(30_000)

        clock.advance(Duration.ofMinutes(1))
        limiter.tryAcquire("khoa-moi") // lần gọi đầu tiên của cửa sổ mới dọn mọi khóa của cửa sổ cũ
        assertThat(keyCount(limiter)).describedAs("chỉ còn khóa của cửa sổ hiện tại").isEqualTo(1)
    }

    // R-Low (bước 2): việc dọn chỉ xóa khóa của cửa sổ CŨ nên trước đây trong MỘT cửa sổ số khóa không có trần: kẻ tấn công có nhiều
    // IP/tên đăng nhập tạo được hàng triệu khóa trong một phút. Nay có trần cứng; khóa mới vượt trần được CHO QUA (fail-open, S6) và không được lưu.
    @Test
    fun `trong cung mot cua so so khoa khong vuot tran`() {
        val limiter = FixedWindowRateLimiter(1, Duration.ofMinutes(1), clock)
        repeat(60_000) { limiter.tryAcquire("khoa-$it") }
        assertThat(keyCount(limiter)).describedAs("số khóa trong RAM").isLessThanOrEqualTo(50_000)
    }

    // S6: đầy trần thì khóa mới được CHO QUA (không 429 toàn bộ), không được lưu (RAM không tăng), khóa đang có vẫn đếm và bị chặn đúng hạn mức.
    @Test
    fun `day tran thi khoa moi duoc cho qua va khong luu, khoa dang co van dem binh thuong, sang cua so moi nhan khoa moi lai`() {
        val limiter = FixedWindowRateLimiter(2, Duration.ofMinutes(1), clock, maxKeys = 100)
        assertThat((1..100).map { limiter.tryAcquire("khoa-$it") }).describedAs("100 khóa đầu được nhận").containsOnly(true)

        assertThat((1..10).map { limiter.tryAcquire("khoa-lạ-$it") }).describedAs("khóa mới khi đầy: cho qua, không 429").containsOnly(true)
        assertThat(keyCount(limiter)).describedAs("khóa cho qua không được lưu").isEqualTo(100)
        // Khóa đã có vẫn đếm đúng: lần 2 qua, lần 3 bị chặn theo limit
        assertThat(limiter.tryAcquire("khoa-1")).isTrue()
        assertThat(limiter.tryAcquire("khoa-1")).isFalse()

        clock.advance(Duration.ofMinutes(1))
        assertThat(limiter.tryAcquire("khoa-lạ-1")).describedAs("cửa sổ mới: bộ đếm đã dọn, nhận khóa mới và đếm bình thường").isTrue()
        assertThat(keyCount(limiter)).isEqualTo(1)
    }

    @Test
    fun `nhieu thread tao khoa moi cung luc van khong vuot tran qua xa`() {
        val limiter = FixedWindowRateLimiter(1, Duration.ofMinutes(1), clock, maxKeys = 1000)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        try {
            val futures = (0 until 8).map { t -> pool.submit { repeat(5000) { limiter.tryAcquire("t$t-k$it") } } }
            futures.forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
        // compute() của ConcurrentHashMap chạy nguyên tử theo từng khóa; kiểm tra size có thể lệch vài khóa giữa các luồng, nhưng không hơn thế
        assertThat(keyCount(limiter)).isBetween(1000, 1000 + 8)
    }
}
