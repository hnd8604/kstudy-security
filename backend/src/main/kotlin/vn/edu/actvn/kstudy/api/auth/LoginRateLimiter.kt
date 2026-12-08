package vn.edu.actvn.kstudy.api.auth

import org.springframework.stereotype.Component
import vn.edu.actvn.kstudy.api.common.ApiException
import vn.edu.actvn.kstudy.api.common.FixedWindowRateLimiter
import vn.edu.actvn.kstudy.api.config.AppProperties
import vn.edu.actvn.kstudy.api.crypto.CryptoService
import java.time.Clock
import java.time.Duration

// Giới hạn số lần đăng nhập theo TÊN ĐĂNG NHẬP, bên cạnh giới hạn theo IP của RateLimitFilter.
// Kẻ dò mật khẩu đổi IP liên tục (hoặc gửi X-Forwarded-For giả, vốn bị bỏ qua) vẫn bị chặn vì tên đăng nhập không đổi.
// Đặt ở service chứ không ở filter: đọc body trong filter sẽ làm controller mất body.
// Trả 429 cùng định dạng và cùng mã RATE_LIMITED với RateLimitFilter.
//
// Khóa đếm là HMAC của tên đã chuẩn hóa (không phải chính tên): tên do kẻ tấn công chọn tự do (mỗi request một tên mới để làm đầy bộ đếm),
// HMAC làm mọi khóa có độ dài cố định (RAM của bộ đếm có chặn trên rõ ràng) và tên đăng nhập (đôi khi là mật khẩu gõ nhầm vào ô tên) không
// nằm nguyên văn trong RAM. Bộ đếm này có trần khóa riêng (app.rate-limit.login-username-max-keys), đầy thì khóa mới được cho qua và có
// cảnh báo (fail-open, xem FixedWindowRateLimiter) chứ không biến thành 429 cho mọi tên mới.
@Component
class LoginRateLimiter(props: AppProperties, clock: Clock, private val crypto: CryptoService) {
    private val limiter = FixedWindowRateLimiter(
        props.rateLimit.loginPerUsernamePerMinute, Duration.ofMinutes(1), clock, props.rateLimit.loginUsernameMaxKeys, "login-username",
    )

    // Cùng cách chuẩn hóa với AuthService.login: "SV01 " và "sv01" là một khóa
    fun check(rawUsername: String) {
        val key = crypto.blindIndex(KEY_DOMAIN + rawUsername.trim().lowercase().take(MAX_KEY_LENGTH))
        if (!limiter.tryAcquire(key)) throw ApiException.tooManyRequests(limiter.secondsUntilReset())
    }

    // Số lượt khóa mới được cho qua vì bộ đếm đầy (xem FixedWindowRateLimiter.overflowCount)
    val overflowCount: Long get() = limiter.overflowCount

    private companion object {
        const val MAX_KEY_LENGTH = 100
        const val KEY_DOMAIN = "login-rate-limit:"
    }
}
