package vn.edu.actvn.kstudy.api.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doAnswer
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.user.Role
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// S10: xoay vòng refresh token phải NGUYÊN TỬ: hai request song song cùng một token thì CHỈ MỘT được cấp cặp token mới.
// Trước khi sửa: cả hai cùng đọc token "chưa thu hồi", cùng đặt revokedAt trên entity rồi cùng commit và đều nhận 200 (một token dùng được hai lần).
// Ở đây hai request bị ép gặp nhau ngay trước bước ký access token (spy trên JwtEncoder): mã cũ đã đọc xong token ở cả hai request nên cả hai đều
// qua được; mã mới thì request thứ hai bị khóa dòng chờ lượt thứ nhất commit nên không bao giờ tới điểm hẹn (điểm hẹn có hạn chờ 3 giây).
class RefreshRotationRaceTest : IntegrationTest() {
    @MockitoSpyBean lateinit var encoder: JwtEncoder

    private fun loginBody(): Map<String, Any?> {
        createUser("sv01", Role.STUDENT, "AT1")
        return post("/api/auth/login", mapOf("username" to "sv01", "password" to PASSWORD)).andReturn().response.contentAsString
            .let { mapper.readValue(it, Map::class.java) as Map<String, Any?> }
    }

    @Test
    fun `hai request refresh song song cung mot token - chi mot thanh cong, request con lai 401 va phien bi thu hoi`() {
        val refreshToken = loginBody()["refreshToken"] as String

        val rendezvous = CountDownLatch(2)
        doAnswer { invocation ->
            rendezvous.countDown()
            rendezvous.await(3, TimeUnit.SECONDS) // mã cũ: cả hai tới đây ngay; mã mới: request thứ hai đang chờ khóa dòng nên hết hạn chờ
            invocation.callRealMethod()
        }.`when`(encoder).encode(ArgumentMatchers.any())

        val pool = Executors.newFixedThreadPool(2)
        val statuses = try {
            val start = CountDownLatch(1)
            val futures = List(2) {
                pool.submit<Int> {
                    start.await()
                    post("/api/auth/refresh", mapOf("refreshToken" to refreshToken)).andReturn().response.status
                }
            }
            start.countDown()
            futures.map { it.get(60, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }

        assertThat(statuses.sorted()).describedAs("đúng MỘT request thành công").containsExactly(200, 401)
        // Request thua bị coi là dùng lại token đã thu hồi: ghi audit và thu hồi mọi phiên của người dùng (buộc đăng nhập lại)
        assertThat(auditActions()).contains("REFRESH_TOKEN_REUSED")
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE revoked_at IS NULL", Long::class.java)).isZero()
    }

    @Test
    fun `refresh tuan tu van xoay vong binh thuong, token cu bi thu hoi`() {
        val first = loginBody()["refreshToken"] as String
        val second = post("/api/auth/refresh", mapOf("refreshToken" to first)).andReturn().response.contentAsString
            .let { (mapper.readValue(it, Map::class.java) as Map<*, *>)["refreshToken"] as String }
        assertThat(second).isNotEqualTo(first)
        assertThat(post("/api/auth/refresh", mapOf("refreshToken" to first)).andReturn().response.status).describedAs("token cũ đã thu hồi").isEqualTo(401)
    }
}
