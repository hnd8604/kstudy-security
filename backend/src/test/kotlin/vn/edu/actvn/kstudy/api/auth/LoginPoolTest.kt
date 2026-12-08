package vn.edu.actvn.kstudy.api.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doAnswer
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.user.Role
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// S7: bcrypt (cost 12, mất cả phần tư giây) KHÔNG được chạy khi đang giữ connection DB. Chứng minh bằng pool CHỈ 3 connection: giữ cứng 6 lượt đăng nhập
// (nhiều hơn pool) đúng ở bước bcrypt bằng spy. Nếu login giữ connection suốt bcrypt (ví dụ đưa cả hàm vào một @Transactional) thì chỉ 3 lượt có connection
// để tới được bcrypt, 3 lượt còn lại chờ connection: không đủ 6 lượt vào bcrypt và request khác không có connection để chạy.
// Đồng thời lượt đăng nhập bị 429 (vượt hạn mức theo tên) không cần connection nào.
@TestPropertySource(
    properties = [
        "spring.datasource.hikari.maximum-pool-size=3", "spring.datasource.hikari.connection-timeout=3000",
        "app.rate-limit.login-per-username-per-minute=8",
    ],
)
class LoginPoolTest : IntegrationTest() {
    @MockitoSpyBean lateinit var encoder: PasswordEncoder

    @Test
    fun `6 luot dang nhap cung dung o buoc bcrypt tren pool 3 connection, request khac van chay va luot 429 khong can connection`() {
        createUser("sv01", Role.STUDENT, "AT1")
        val token = login("sv01")

        val marker = "Mat-Khau-Cho-Bcrypt-1"
        val entered = CountDownLatch(6)
        val release = CountDownLatch(1)
        doAnswer { invocation ->
            if (invocation.getArgument<CharSequence>(0).toString() == marker) {
                entered.countDown()
                release.await(60, TimeUnit.SECONDS)
            }
            invocation.callRealMethod()
        }.`when`(encoder).matches(ArgumentMatchers.any(CharSequence::class.java), ArgumentMatchers.anyString())

        val pool = Executors.newFixedThreadPool(6)
        try {
            val logins = List(6) { pool.submit<Int> { post("/api/auth/login", mapOf("username" to "sv01", "password" to marker)).andReturn().response.status } }
            assertThat(entered.await(30, TimeUnit.SECONDS))
                .describedAs("cả 6 lượt đăng nhập phải tới được bcrypt dù pool chỉ có 3 connection (bcrypt không được giữ connection)").isTrue()
            assertThat(logins.none { it.isDone }).isTrue()

            // 6 lượt đang treo ở bcrypt: request khác (cần connection DB) vẫn chạy ngay
            val started = System.nanoTime()
            get("/api/classes", token).andExpect(status().isOk)
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).describedAs("không phải chờ connection").isLessThan(2500)

            // Hạn mức theo tên là 8: lượt thứ 7 và 8 còn qua được (cũng vào bcrypt, bị chặn bởi spy nên không chạy trên thread này), từ lượt thứ 9 trở đi 429 NGAY
            // dù pool vẫn đang bận: bị 429 từ bộ đếm trong RAM, chưa xin connection nào. (sv01 đã dùng 1 lượt ở login() phía trên: còn 1 lượt)
            post("/api/auth/login", mapOf("username" to "sv01", "password" to "SaiMatKhau-9")).andExpect(status().isUnauthorized)
            val limited = (1..5).map {
                val t0 = System.nanoTime()
                val s = post("/api/auth/login", mapOf("username" to "sv01", "password" to "SaiMatKhau-9")).andReturn().response.status
                s to TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)
            }
            assertThat(limited.map { it.first }).containsOnly(429)
            assertThat(limited.maxOf { it.second }).describedAs("429 không chờ connection, không chạy bcrypt").isLessThan(2000)
        } finally {
            release.countDown()
        }
        pool.shutdown()
        assertThat(pool.awaitTermination(60, TimeUnit.SECONDS)).isTrue()
    }
}
