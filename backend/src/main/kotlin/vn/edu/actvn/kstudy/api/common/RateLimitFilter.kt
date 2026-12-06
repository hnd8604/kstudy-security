package vn.edu.actvn.kstudy.api.common

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.web.filter.OncePerRequestFilter
import vn.edu.actvn.kstudy.api.config.AppProperties
import java.time.Clock
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

// Đếm số yêu cầu trong từng cửa sổ thời gian cố định, theo từng khóa (ở đây là IP hoặc tên đăng nhập).
// Bộ đếm nằm trong RAM: đủ cho một server. Chạy nhiều server thì chuyển sang Redis.
//
// Trần số khóa (maxKeys): kẻ tấn công đổi IP/tên liên tục có thể tạo hàng triệu khóa trong một phút, nên RAM phải có trần.
// Khi đã đủ maxKeys khóa trong cửa sổ hiện tại thì KHÓA MỚI được CHO QUA (fail-open) và ghi một dòng cảnh báo mỗi cửa sổ; khóa đang
// có vẫn đếm và bị chặn bình thường. Trước đây khóa mới bị 429 (fail-closed) nên ~5.000 IP là đủ làm đầy bộ đếm và khiến MỌI
// người dùng mới nhận 429 suốt cả phút (S6): kẻ tấn công biến giới hạn tần suất thành công cụ từ chối dịch vụ. Cái giá của fail-open:
// trong lúc bộ đếm đầy, khóa mới không bị giới hạn theo IP/tên; các lớp khác vẫn còn (khóa tài khoản sau 5 lần sai, giới hạn theo
// IP của những khóa đã vào bộ đếm, bcrypt chậm). Ưu tiên: người dùng thật không bị chặn oan hơn là giữ nguyên giới hạn trong lúc tràn.
// Việc dọn khóa của cửa sổ cũ chỉ chạy MỘT lần mỗi cửa sổ (không quét O(n) trên mỗi request), nên "đầy" luôn nghĩa là đủ maxKeys
// khóa THẬT trong cửa sổ hiện tại, không phải khóa cũ chưa dọn.
class FixedWindowRateLimiter(
    private val limit: Int,
    window: Duration,
    private val clock: Clock,
    private val maxKeys: Int = DEFAULT_MAX_KEYS,
    // Tên dùng trong dòng cảnh báo (không bao giờ ghi khóa: khóa là IP hoặc tên đăng nhập của người dùng)
    private val name: String = "rate-limit",
) {
    private class Counter(val windowStart: Long, val count: AtomicInteger = AtomicInteger())

    private val windowMillis = window.toMillis()
    private val counters = ConcurrentHashMap<String, Counter>()
    private val lastPurgedWindow = AtomicLong(Long.MIN_VALUE)
    private val lastWarnedWindow = AtomicLong(Long.MIN_VALUE)
    private val overflowTotal = AtomicLong()

    // Tổng số lượt khóa mới được cho qua vì bộ đếm đầy (để theo dõi/test; không chứa khóa nào)
    val overflowCount: Long get() = overflowTotal.get()

    // multiplier > 1 chỉ dùng cho IP thuộc dải NAT tin cậy (NatPolicy): trần của khóa đó là limit x multiplier
    fun tryAcquire(key: String, multiplier: Int = 1): Boolean {
        val now = clock.millis()
        val start = now - now % windowMillis
        purgeOldWindows(start)
        var counter = counters[key]
        if (counter == null || counter.windowStart != start) {
            counter = counters.compute(key) { _, old ->
                when {
                    old != null && old.windowStart == start -> old
                    old == null && counters.size >= maxKeys -> null // đủ trần: không lưu khóa mới
                    else -> Counter(start)
                }
            }
            if (counter == null) {
                noteOverflow(start)
                return true // fail-open, xem chú thích đầu lớp
            }
        }
        return counter.count.incrementAndGet() <= NatPolicy.scale(limit, multiplier)
    }

    // Khóa này đã chạm trần trong cửa sổ hiện tại chưa (count >= trần), KHÔNG đếm thêm. Dùng cho bộ đếm ghi nhận SAU (tryAcquire gọi khi đã có kết quả, xem RateLimitFilter 401):
    // trần 60 nghĩa là 60 lượt được ghi nhận rồi lượt kế tiếp bị chặn. Khóa chưa có trong cửa sổ (hoặc bộ đếm đầy, không lưu khóa mới) thì chưa chạm trần.
    fun isAtLimit(key: String, multiplier: Int = 1): Boolean {
        val now = clock.millis()
        val counter = counters[key] ?: return false
        return counter.windowStart == now - now % windowMillis && counter.count.get() >= NatPolicy.scale(limit, multiplier)
    }

    fun secondsUntilReset(): Long = (windowMillis - clock.millis() % windowMillis + 999) / 1000

    // Cảnh báo tối đa MỘT lần mỗi cửa sổ (không log mỗi request: kẻ tấn công không được biến log thành kênh làm đầy đĩa)
    private fun noteOverflow(windowStart: Long) {
        val total = overflowTotal.incrementAndGet()
        val last = lastWarnedWindow.get()
        if (last != windowStart && lastWarnedWindow.compareAndSet(last, windowStart)) {
            log.warn(
                "Bộ đếm giới hạn tần suất '{}' đã đầy {} khóa trong cửa sổ hiện tại: tạm cho qua khóa mới (fail-open). " +
                    "Có thể đang bị tấn công làm đầy bộ đếm. Tổng số lượt đã cho qua: {}",
                name, maxKeys, total,
            )
        }
    }

    // Sang cửa sổ mới thì đúng một luồng dọn toàn bộ khóa của cửa sổ cũ
    private fun purgeOldWindows(currentStart: Long) {
        val last = lastPurgedWindow.get()
        if (last != currentStart && lastPurgedWindow.compareAndSet(last, currentStart)) {
            counters.values.removeIf { it.windowStart < currentStart }
        }
    }

    companion object {
        const val DEFAULT_MAX_KEYS = 50_000
        private val log = LoggerFactory.getLogger(FixedWindowRateLimiter::class.java)
    }
}

// Chuẩn hóa như Tomcat/Spring trước khi khớp route: bỏ phần tham số đường dẫn ";..." của từng đoạn (";jsessionid=..."),
// bỏ đoạn rỗng ("//") và ".", xử lý "..". Kết quả luôn bắt đầu bằng "/". Dùng chung cho bộ lọc theo IP và theo người dùng (cùng một cách phân loại).
internal object RequestPaths {
    fun normalize(rawPath: String): String {
        val stack = ArrayDeque<String>()
        for (rawSegment in rawPath.split('/')) {
            val segment = rawSegment.substringBefore(';')
            when (segment) {
                "", "." -> {}
                ".." -> stack.removeLastOrNull()
                else -> stack.addLast(segment)
            }
        }
        return "/" + stack.joinToString("/") + if (rawPath.endsWith("/") && stack.isNotEmpty()) "/" else ""
    }

    // Tải tệp minh chứng: mỗi lần phải đọc và giải mã cả tệp trong RAM, nên có giới hạn riêng (ngoài giới hạn chung)
    fun isAttachmentDownload(path: String) = path.startsWith("/api/leave-requests/") && path.contains("/attachments/")

    // Nhóm giới hạn của một đường dẫn đã chuẩn hóa. AUTH: đăng nhập/đăng ký và mọi đường dẫn lạ dưới /api/auth/ (chưa xác thực, giữ chặt);
    // TOKEN: refresh, logout (cả lớp làm mới/đăng xuất cùng lúc sau NAT, bộ đếm riêng); CHECK_IN; GENERAL: còn lại, kể cả đổi mật khẩu (đã xác thực).
    enum class Bucket { AUTH, TOKEN, CHECK_IN, GENERAL }

    fun bucketOf(path: String): Bucket = when {
        path == "/api/auth/login" || path == "/api/auth/register" -> Bucket.AUTH
        path == "/api/auth/refresh" || path == "/api/auth/logout" -> Bucket.TOKEN
        path == "/api/auth/change-password" -> Bucket.GENERAL
        path.startsWith("/api/auth/") -> Bucket.AUTH
        path == "/api/attendance/check-in" -> Bucket.CHECK_IN
        else -> Bucket.GENERAL
    }
}

// Giới hạn theo IP, chạy trước Spring Security, nên chặn được cả dò mật khẩu lẫn spam token giả.
// Chỉ endpoint CHƯA xác thực (đăng nhập, đăng ký) giữ trần IP chặt; endpoint đã xác thực có trần IP cao (lưới đỡ cho NAT) và trần THẬT theo người dùng ở UserRateLimitFilter.
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
class RateLimitFilter(
    props: AppProperties,
    clock: Clock,
    private val nat: NatPolicy,
    // M2: dùng để nhận ra request mang access token CHỮ KÝ HỢP LỆ khi IP đã chạm trần 401 (null trong test đơn vị dựng filter trực tiếp: khi đó không miễn)
    private val jwtDecoder: JwtDecoder? = null,
) : OncePerRequestFilter() {
    private val minute = Duration.ofMinutes(1)
    private val maxKeys = props.rateLimit.maxKeys
    private val auth = FixedWindowRateLimiter(props.rateLimit.authPerMinute, minute, clock, maxKeys, "auth")
    private val token = FixedWindowRateLimiter(props.rateLimit.refreshPerMinute, minute, clock, maxKeys, "refresh")
    private val checkIn = FixedWindowRateLimiter(props.rateLimit.checkInPerMinute, minute, clock, maxKeys, "check-in")
    private val general = FixedWindowRateLimiter(props.rateLimit.generalPerMinute, minute, clock, maxKeys, "general")
    private val download = FixedWindowRateLimiter(props.rateLimit.downloadPerMinute, minute, clock, maxKeys, "download")
    // V3: các phản hồi 401 của endpoint đã xác thực, theo IP (ghi nhận SAU khi Spring Security trả lời, chặn từ request kế tiếp)
    private val unauthorized = FixedWindowRateLimiter(props.rateLimit.unauthorizedPerMinute, minute, clock, maxKeys, "unauthorized")

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val rawPath = request.requestURI
        // Spring khớp route theo đường dẫn ĐÃ GIẢI MÃ ("/api/%61uth/login" cũng là /api/auth/login), còn đây phân loại giới hạn:
        // nếu phân loại theo chuỗi thô thì viết lại đường dẫn bằng %xx là né được giới hạn đăng nhập/điểm danh/tải tệp (R2).
        // API không có route nào cần '%' trong đường dẫn (id là số, không có tên tệp trong URL), nên từ chối thẳng bằng 400
        // thay vì tự giải mã (giải mã sai khác Tomcat/Spring cũng là một cách né). '%' trong query string vẫn bình thường.
        if (rawPath.indexOf('%') >= 0) {
            reject(response, 400, "INVALID_PATH", "Đường dẫn không hợp lệ")
            return
        }
        val path = RequestPaths.normalize(rawPath)
        val bucket = RequestPaths.bucketOf(path)
        val limiter = when (bucket) {
            RequestPaths.Bucket.AUTH -> auth
            RequestPaths.Bucket.TOKEN -> token
            RequestPaths.Bucket.CHECK_IN -> checkIn
            RequestPaths.Bucket.GENERAL -> general
        }
        // Khóa đếm là request.remoteAddr = IP của kết nối TCP. Không còn proxy đứng trước (Spring Boot tự chạy HTTPS) nên KHÔNG tin
        // bất kỳ header nào về IP client (X-Forwarded-For, Forwarded, X-Real-IP: client tự đặt được, đổi mỗi request là né giới hạn):
        // server.forward-headers-strategy = none và không có server.tomcat.remoteip.* trong application.yml.
        // IPv6 gộp theo /64 và IPv4-mapped quy về IPv4 (xem IpAddresses.rateLimitKey)
        val ip = IpAddresses.rateLimitKey(request.remoteAddr)
        // IP kết nối thuộc dải NAT tin cậy (cấu hình) thì trần được nhân hệ số; mặc định 1. KHÔNG nhân cho nhóm chưa xác thực AUTH (đăng nhập/đăng ký) và TOKEN
        // (refresh/logout) (V2): kẻ trong dải tin cậy sẽ được dò mật khẩu/spam token nhiều gấp 10 lần, trong khi lớp học sau NAT đã có trần theo người dùng và bcrypt
        val multiplier = if (bucket == RequestPaths.Bucket.AUTH || bucket == RequestPaths.Bucket.TOKEN) 1 else nat.multiplierFor(request.remoteAddr)
        // V3: bộ đếm 401 của endpoint đã xác thực. Loại: AUTH/TOKEN (đăng nhập sai trả 401 BAD_CREDENTIALS là chuyện bình thường của endpoint công khai, đã có trần riêng; chặn ở đây sẽ
        // làm app không đăng nhập/làm mới token được để tự phục hồi) và /actuator/health (công khai khi bootRun, đếm vào GENERAL như mọi request; có profile tls thì trên cổng chính nó là 401
        // như đường dẫn lạ, và cổng quản trị không qua bộ lọc này). Hệ số NAT áp như GENERAL: xem AppProperties.RateLimit.unauthorizedPerMinute.
        val tracksUnauthorized = bucket != RequestPaths.Bucket.AUTH && bucket != RequestPaths.Bucket.TOKEN && !path.startsWith(HEALTH_PATH)
        val unauthorizedMultiplier = nat.multiplierFor(request.remoteAddr)
        // M2: chặn của bộ đếm 401 chỉ áp cho request KHÔNG có access token hợp lệ (không token, token giả/hết hạn). Request mang token đúng chữ ký vẫn qua (đã có trần THEO NGƯỜI DÙNG),
        // nếu không thì một người cùng Wi-Fi gửi 60 request không token mỗi phút là chặn được điểm danh của cả lớp sau cùng IP NAT (rẻ hơn 5-20 lần so với vượt trần nhóm).
        if (tracksUnauthorized && unauthorized.isAtLimit(ip, unauthorizedMultiplier) && !hasValidBearer(request)) {
            response.setHeader("Retry-After", unauthorized.secondsUntilReset().toString())
            reject(response, 429, "RATE_LIMITED", "Bạn thao tác quá nhanh, vui lòng thử lại sau")
            return
        }
        if (!limiter.tryAcquire(ip, multiplier) || (RequestPaths.isAttachmentDownload(path) && !download.tryAcquire(ip, multiplier))) {
            // Mọi bộ đếm dùng chung cửa sổ 1 phút, nên thời gian chờ như nhau
            response.setHeader("Retry-After", limiter.secondsUntilReset().toString())
            reject(response, 429, "RATE_LIMITED", "Bạn thao tác quá nhanh, vui lòng thử lại sau")
            return
        }
        chain.doFilter(request, response)
        if (tracksUnauthorized && response.status == 401) unauthorized.tryAcquire(ip, unauthorizedMultiplier)
    }

    // Chỉ kiểm chữ ký HS256 + issuer + hạn (HMAC, vài micro giây, không chạm DB). Token đã bị thu hồi (V7) vẫn qua bước này rồi bị TokenRevocationFilter trả 401 và được đếm.
    private fun hasValidBearer(request: HttpServletRequest): Boolean {
        val decoder = jwtDecoder ?: return false
        val header = request.getHeader("Authorization") ?: return false
        if (!header.regionMatches(0, "Bearer ", 0, 7, ignoreCase = true)) return false
        val token = header.substring(7).trim()
        if (token.isEmpty() || token.length > MAX_BEARER_LENGTH) return false
        return try {
            decoder.decode(token); true
        } catch (_: JwtException) {
            false
        }
    }

    private fun reject(response: HttpServletResponse, status: Int, code: String, message: String) {
        response.status = status
        response.contentType = "application/json;charset=UTF-8"
        response.writer.write("""{"code":"$code","message":"$message"}""")
    }

    private companion object {
        const val HEALTH_PATH = "/actuator/health"
        // JWT HS256 của ứng dụng dài vài trăm ký tự; chuỗi dài hơn chắc chắn không phải token của ta, không tốn công giải mã
        const val MAX_BEARER_LENGTH = 4096
    }
}
