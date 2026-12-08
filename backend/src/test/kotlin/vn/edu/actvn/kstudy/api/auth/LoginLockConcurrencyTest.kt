package vn.edu.actvn.kstudy.api.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.user.Role
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// R4: bộ đếm đăng nhập sai từng là đọc-sửa-ghi không khóa: nhiều lượt sai CÙNG LÚC cùng đọc failed_attempts = 0 rồi cùng ghi 1,
// nên bộ đếm không bao giờ chạm ngưỡng và tài khoản không bị khóa (bcrypt mất ~0,25 giây làm cửa sổ race rất rộng).
// Sau khi sửa, mỗi lượt sai được cộng nguyên tử: đúng 1 lượt đạt ngưỡng và khóa tài khoản, các lượt còn lại thấy tài khoản đang khóa.
class LoginLockConcurrencyTest : IntegrationTest() {
    // Test race/khóa theo số lần sai dựa vào việc bcrypt chậm (cửa sổ race rộng): giữ cost 12 như production
    override val passwordHash: String get() = PASSWORD_HASH_COST_12


    private fun wrongLogins(username: String, times: Int): List<Int> {
        val pool = Executors.newFixedThreadPool(times)
        try {
            val barrier = CyclicBarrier(times)
            val futures = List(times) { i ->
                pool.submit(Callable {
                    barrier.await(30, TimeUnit.SECONDS)
                    postFrom("/api/auth/login", mapOf("username" to username, "password" to "SaiMatKhau1"), "198.51.100.${i + 1}")
                        .andReturn().response.status
                })
            }
            return futures.map { it.get(60, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `10 luot dang nhap sai dong thoi van khoa duoc tai khoan, moi luot dem dung mot lan`() {
        createUser("race01", Role.STUDENT, "RC1")

        val statuses = wrongLogins("race01", 10)
        assertThat(statuses).describedAs("mọi lượt đều 401, không 500").containsOnly(401)

        val user = users.findByUsername("race01")!!
        assertThat(user.lockedUntil).describedAs("tài khoản phải bị khóa").isNotNull()
        assertThat(user.lockedUntil).isAfter(clock.instant())

        // Audit cho thấy bộ đếm được cộng nguyên tử: các lượt sai trước ngưỡng đếm ra 1,2,3,4 (mỗi số đúng một lần),
        // đúng một lượt khóa tài khoản, các lượt còn lại thấy tài khoản đang bị khóa
        val bad = jdbc.queryForList(
            "SELECT (details::jsonb ->> 'attempts')::int FROM audit_logs WHERE action = 'LOGIN_FAILED' AND details::jsonb ->> 'reason' = 'BAD_PASSWORD'",
            Int::class.java,
        )
        assertThat(bad).containsExactlyInAnyOrder(1, 2, 3, 4)
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'ACCOUNT_LOCKED'")).isEqualTo(1)
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'LOGIN_FAILED' AND details::jsonb ->> 'reason' = 'LOCKED'")).isEqualTo(5)

        // Khóa không bị gia hạn bởi các lượt sau: hết đúng 15 phút kể từ lúc khóa thì đăng nhập lại được
        clock.advance(Duration.ofMinutes(16))
        login("race01")
        assertThat(users.findByUsername("race01")!!.failedAttempts).isZero()
    }

    private fun count(sql: String) = jdbc.queryForObject(sql, Long::class.java)!!
}
