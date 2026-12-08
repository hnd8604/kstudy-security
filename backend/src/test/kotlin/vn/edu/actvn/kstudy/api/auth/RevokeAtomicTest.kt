package vn.edu.actvn.kstudy.api.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.user.Role
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// T12: TokenService.revoke là MỘT câu UPDATE ... WHERE revoked_at IS NULL, không đọc entity rồi ghi lại.
//  - Thu hồi lần hai (logout lặp, hoặc logout song song với refresh) không ghi đè thời điểm thu hồi đầu tiên và không báo lỗi.
//  - Token lạ: không làm gì, không ném lỗi (logout luôn thành công).
class RevokeAtomicTest : IntegrationTest() {
    @Autowired lateinit var tokens: TokenService

    @Test
    fun `thu hoi lan hai khong ghi de thoi diem thu hoi dau tien`() {
        val refresh = tokens.issue(createUser("sv01", Role.STUDENT, "AT1")).refreshToken
        tokens.revoke(refresh)
        val first = jdbc.queryForObject("SELECT revoked_at FROM refresh_tokens", java.sql.Timestamp::class.java)!!

        clock.advance(Duration.ofMinutes(5))
        tokens.revoke(refresh)

        assertThat(jdbc.queryForObject("SELECT revoked_at FROM refresh_tokens", java.sql.Timestamp::class.java)).isEqualTo(first)
    }

    @Test
    fun `token la hoac da het han thi revoke im lang, khong dong nao bi dung toi`() {
        val refresh = tokens.issue(createUser("sv01", Role.STUDENT, "AT1")).refreshToken
        tokens.revoke("khong-phai-token-that")
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE revoked_at IS NOT NULL", Long::class.java)).isZero()
        tokens.revoke(refresh)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE revoked_at IS NOT NULL", Long::class.java)).isEqualTo(1)
    }

    @Test
    fun `revoke song song voi refresh cung token - khong loi 500, token goc luon bi thu hoi`() {
        val refresh = tokens.issue(createUser("sv01", Role.STUDENT, "AT1")).refreshToken
        val pool = Executors.newFixedThreadPool(8)
        var refreshed = 0
        try {
            val go = CountDownLatch(1)
            val futures = List(8) { i ->
                pool.submit<Int> {
                    go.await()
                    if (i % 2 == 0) { tokens.revoke(refresh); 204 }
                    else post("/api/auth/refresh", mapOf("refreshToken" to refresh)).andReturn().response.status
                }
            }
            go.countDown()
            val statuses = futures.map { it.get(60, TimeUnit.SECONDS) }
            assertThat(statuses).describedAs("$statuses").allMatch { it == 204 || it == 200 || it == 401 }
            refreshed = statuses.count { it == 200 }
            assertThat(refreshed).describedAs("refresh thành công tối đa một lần").isLessThanOrEqualTo(1)
        } finally {
            pool.shutdownNow()
        }
        // Còn dùng được tối đa token MỚI do lần refresh thắng cấp; token gốc không bao giờ còn dùng được
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE revoked_at IS NULL", Long::class.java)).isEqualTo(refreshed.toLong())
    }
}
