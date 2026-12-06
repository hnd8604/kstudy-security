package vn.edu.actvn.kstudy.api.common

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import vn.edu.actvn.kstudy.api.config.AppProperties
import vn.edu.actvn.kstudy.api.security.AuthUser
import java.time.Clock
import java.time.Duration

// Giới hạn tần suất THEO NGƯỜI DÙNG (U4): trần thật của mọi endpoint ĐÃ XÁC THỰC, khóa đếm là id trong token (không phải IP, không phải gì client tự khai).
// Vì sao tách khỏi RateLimitFilter: bộ lọc theo IP chạy TRƯỚC Spring Security nên chưa biết người dùng là ai; mà nhiều người dùng thật hay ngồi sau MỘT IP (NAT Wi-Fi
// của lớp học, 60 sinh viên điểm danh cùng lúc), nên trần IP của endpoint đã xác thực chỉ còn là lưới đỡ cao. Một người dùng spam vẫn bị chặn ở đây dù đổi IP.
//
// Thứ tự: @Order(-50), SAU Spring Security (-100) để có AuthUser, TRƯỚC UploadConcurrencyFilter (0) và DispatcherServlet. Request chưa xác thực (401) không bao giờ
// tới đây nên không tốn bộ đếm nào của ai; endpoint chưa xác thực (đăng nhập, đăng ký) do RateLimitFilter (IP) và LoginRateLimiter (tên đăng nhập) lo.
// Cùng cách phân loại đường dẫn với RateLimitFilter (RequestPaths); đường dẫn có '%' đã bị RateLimitFilter 400 từ trước.
@Component
@Order(-50)
class UserRateLimitFilter(props: AppProperties, clock: Clock) : OncePerRequestFilter() {
    private val minute = Duration.ofMinutes(1)
    private val maxKeys = props.rateLimit.maxKeys
    private val auth = FixedWindowRateLimiter(props.rateLimit.userAuthPerMinute, minute, clock, maxKeys, "user-auth")
    private val checkIn = FixedWindowRateLimiter(props.rateLimit.userCheckInPerMinute, minute, clock, maxKeys, "user-check-in")
    private val general = FixedWindowRateLimiter(props.rateLimit.userGeneralPerMinute, minute, clock, maxKeys, "user-general")
    private val download = FixedWindowRateLimiter(props.rateLimit.userDownloadPerMinute, minute, clock, maxKeys, "user-download")

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val user = AuthUser.current()
        if (user == null) {
            chain.doFilter(request, response)
            return
        }
        val path = RequestPaths.normalize(request.requestURI)
        // Mọi /api/auth/* của người dùng đã xác thực (đổi mật khẩu tốn bcrypt và là nơi dò "mật khẩu hiện tại" bằng token bị lộ; refresh/logout kèm token) dùng bộ đếm auth THEO NGƯỜI DÙNG,
        // dù ở tầng IP chúng thuộc nhóm khác (đổi mật khẩu ở nhóm chung để cả lớp sau NAT đổi mật khẩu lần đầu không dính 10 lượt/phút/IP của đăng nhập)
        val limiter = when {
            path.startsWith("/api/auth/") -> auth
            RequestPaths.bucketOf(path) == RequestPaths.Bucket.CHECK_IN -> checkIn
            else -> general
        }
        // Khóa là số id (không chứa dữ liệu client tự khai); đủ khóa (maxKeys) thì khóa mới được cho qua (fail-open), như mọi bộ đếm khác
        val key = user.id.toString()
        if (!limiter.tryAcquire(key) || (RequestPaths.isAttachmentDownload(path) && !download.tryAcquire(key))) {
            response.setHeader("Retry-After", limiter.secondsUntilReset().toString())
            response.status = 429
            response.contentType = "application/json;charset=UTF-8"
            response.writer.write("""{"code":"RATE_LIMITED","message":"Bạn thao tác quá nhanh, vui lòng thử lại sau"}""")
            return
        }
        chain.doFilter(request, response)
    }
}
