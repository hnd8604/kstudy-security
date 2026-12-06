package vn.edu.actvn.kstudy.api.security

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.security.oauth2.jwt.Jwt
import vn.edu.actvn.kstudy.api.MutableClock
import vn.edu.actvn.kstudy.api.config.AppProperties
import vn.edu.actvn.kstudy.api.user.UserRepository
import java.time.Duration
import java.time.Instant

// V7: bộ nhớ đệm ngắn của TokenRevocationService (thuần đơn vị, không cần Spring/DB): hạn TTL, trần số khóa, TTL = 0, người dùng đã xóa.
class TokenRevocationCacheTest {
    private val clock = MutableClock(Instant.parse("2026-12-06T02:00:00Z"))
    private val repo = mock(UserRepository::class.java)

    private fun service(ttl: Duration, maxEntries: Int = 10_000) = TokenRevocationService(
        repo,
        AppProperties(
            jwt = AppProperties.Jwt("x", revocationCacheTtl = ttl, revocationCacheMaxEntries = maxEntries),
            crypto = AppProperties.Crypto("x", "x"), qr = AppProperties.Qr("x"),
        ),
        clock,
    )

    private fun state(version: Long, enabled: Boolean = true) = object : UserRepository.AuthState {
        override val tokenVersion = version
        override val enabled = enabled
    }

    private fun token(userId: Long, tv: Long? = 0): Jwt = Jwt.withTokenValue("t").header("alg", "HS256").subject(userId.toString()).apply { if (tv != null) claim("tv", tv) else claim("x", 1) }.build()

    @Test
    fun `trong TTL chi doc DB mot lan, het TTL doc lai va thay thu hoi`() {
        `when`(repo.findAuthState(1L)).thenReturn(state(0))
        val s = service(Duration.ofSeconds(5))

        assertThat(s.isRevoked(token(1))).isFalse()
        clock.advance(Duration.ofSeconds(4))
        // Admin đổi mật khẩu ngay sau lần đọc đầu: trong TTL vẫn chưa thấy (đây là độ trễ tối đa đã khai báo)
        `when`(repo.findAuthState(1L)).thenReturn(state(1))
        assertThat(s.isRevoked(token(1))).describedAs("trong TTL").isFalse()
        verify(repo, times(1)).findAuthState(1L)

        clock.advance(Duration.ofSeconds(2))
        assertThat(s.isRevoked(token(1))).describedAs("quá TTL: đọc lại, thấy version lệch").isTrue()
        verify(repo, times(2)).findAuthState(1L)
    }

    @Test
    fun `TTL bang 0 thi moi request deu doc DB`() {
        `when`(repo.findAuthState(1L)).thenReturn(state(0))
        val s = service(Duration.ZERO)
        repeat(3) { assertThat(s.isRevoked(token(1))).isFalse() }
        verify(repo, times(3)).findAuthState(1L)
        assertThat(s.cachedCount).isZero()
    }

    @Test
    fun `day tran thi nguoi moi khong duoc nho (doc DB moi lan) va van bi kiem tra, khong bao gio cho qua`() {
        `when`(repo.findAuthState(1L)).thenReturn(state(0))
        `when`(repo.findAuthState(2L)).thenReturn(state(0))
        `when`(repo.findAuthState(3L)).thenReturn(state(0, enabled = false))
        val s = service(Duration.ofSeconds(5), maxEntries = 2)

        assertThat(s.isRevoked(token(1))).isFalse()
        assertThat(s.isRevoked(token(2))).isFalse()
        assertThat(s.cachedCount).isEqualTo(2)
        repeat(3) { assertThat(s.isRevoked(token(3))).describedAs("người thứ 3 bị vô hiệu hóa vẫn bị từ chối khi bộ nhớ đầy").isTrue() }
        assertThat(s.cachedCount).describedAs("không vượt trần").isEqualTo(2)
        verify(repo, times(3)).findAuthState(3L)

        // Hết TTL: khóa cũ hết hạn bị dọn, chỗ trống cho người mới
        clock.advance(Duration.ofSeconds(6))
        `when`(repo.findAuthState(3L)).thenReturn(state(0))
        assertThat(s.isRevoked(token(3))).isFalse()
        assertThat(s.cachedCount).isLessThanOrEqualTo(2)
        // L2: việc dọn phải THẬT SỰ chạy (trước đây lastPurge = Long.MIN_VALUE làm phép trừ tràn số, không bao giờ dọn): người thứ 3 giờ được nhớ
        assertThat(s.isRevoked(token(3))).isFalse()
        verify(repo, times(4)).findAuthState(3L)
    }

    // M1: chính request đổi mật khẩu nạp bản đệm tv=N; token MỚI mang tv=N+1 dùng ngay sau đó không được bị 401 suốt TTL
    @Test
    fun `token mang tv moi hon ban dem thi doc lai DB va duoc chap nhan ngay, token cu van bi chan theo TTL`() {
        `when`(repo.findAuthState(1L)).thenReturn(state(0))
        val s = service(Duration.ofSeconds(5))
        assertThat(s.isRevoked(token(1, tv = 0))).isFalse()

        // Đổi mật khẩu: DB lên tv=1, phản hồi cấp token tv=1
        `when`(repo.findAuthState(1L)).thenReturn(state(1))
        clock.advance(Duration.ofSeconds(1))
        assertThat(s.isRevoked(token(1, tv = 1))).describedAs("token mới dùng ngay trong TTL").isFalse()
        verify(repo, times(2)).findAuthState(1L)
        // Bản đệm đã được làm mới: token cũ bị chặn ngay, token mới không đọc DB nữa
        assertThat(s.isRevoked(token(1, tv = 0))).describedAs("token cũ").isTrue()
        assertThat(s.isRevoked(token(1, tv = 1))).isFalse()
        verify(repo, times(2)).findAuthState(1L)
    }

    @Test
    fun `nguoi dung khong ton tai bi tu choi va khong duoc nho`() {
        `when`(repo.findAuthState(9L)).thenReturn(null)
        val s = service(Duration.ofSeconds(5))
        assertThat(s.isRevoked(token(9))).isTrue()
        assertThat(s.isRevoked(token(9))).isTrue()
        verify(repo, times(2)).findAuthState(9L)
        assertThat(s.cachedCount).isZero()
    }

    @Test
    fun `thieu claim tv hoac subject khong phai so thi bi tu choi ma khong dung toi DB`() {
        val s = service(Duration.ofSeconds(5))
        assertThat(s.isRevoked(token(1, tv = null))).isTrue()
        assertThat(s.isRevoked(Jwt.withTokenValue("t").header("alg", "HS256").subject("abc").claim("tv", 0L).build())).isTrue()
        verify(repo, times(0)).findAuthState(1L)
    }
}
