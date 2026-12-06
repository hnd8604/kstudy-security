package vn.edu.actvn.kstudy.api.common

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import vn.edu.actvn.kstudy.api.config.AppProperties
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

// Bộ đếm "đang giữ" theo khóa: tối đa limitPerKey chỗ cho mỗi khóa, hết chỗ thì từ chối NGAY (không xếp hàng). Khóa nào về 0 thì bị xóa khỏi bảng,
// nên số khóa trong bảng không bao giờ vượt số chỗ đang được giữ (<= số luồng xử lý hoặc số chỗ toàn hệ thống) và không cần dọn theo thời gian.
// Dùng cho: số request đồng thời theo IP (khóa = IP), số lượt upload/tải đồng thời theo người dùng (khóa = id).
class PerKeyPermits<K : Any>(private val limitPerKey: Int, private val maxKeys: Int = DEFAULT_MAX_KEYS) {
    private val held = ConcurrentHashMap<K, Int>()
    private val overflowTotal = AtomicLong()

    // Số lượt đã cho qua KHÔNG đếm vì bảng đầy (xem tryAcquire)
    val overflowCount: Long get() = overflowTotal.get()
    val trackedKeys: Int get() = held.size

    enum class Result { ACQUIRED, REJECTED, UNTRACKED }

    // ACQUIRED: được giữ một chỗ, phải release(key). REJECTED: đủ limitPerKey chỗ, từ chối. UNTRACKED: bảng đã đầy maxKeys khóa và đây là khóa mới
    // (fail-open như FixedWindowRateLimiter: không từ chối người dùng thật chỉ vì kẻ khác làm đầy bảng); KHÔNG được release.
    // limit: trần riêng cho lượt này (mặc định limitPerKey); dùng cho IP thuộc dải NAT tin cậy (trần nhân hệ số)
    fun tryAcquire(key: K, limit: Int = limitPerKey): Result {
        var result = Result.ACQUIRED
        held.compute(key) { _, current ->
            when {
                current == null && held.size >= maxKeys -> { result = Result.UNTRACKED; null }
                current != null && current >= limit -> { result = Result.REJECTED; current }
                else -> (current ?: 0) + 1
            }
        }
        if (result == Result.UNTRACKED) overflowTotal.incrementAndGet()
        return result
    }

    fun release(key: K) {
        held.computeIfPresent(key) { _, current -> if (current <= 1) null else current - 1 }
    }

    // Số chỗ đang giữ của một khóa (cho test và theo dõi)
    fun heldBy(key: K): Int = held[key] ?: 0

    // Tổng số chỗ đang giữ của mọi khóa (cho test: chờ tới khi hệ thống rảnh)
    fun totalHeld(): Int = held.values.sum()

    companion object {
        const val DEFAULT_MAX_KEYS = 50_000
    }
}

// Giới hạn số request đang xử lý ĐỒNG THỜI theo IP kết nối (T2; Nginx từng có limit_conn theo IP). Chạy sau RateLimitFilter, TRƯỚC Spring Security và trước
// mọi lần đọc thân: một IP giữ đủ 8 request (ví dụ 8 thân nhỏ giọt) thì request thứ 9 trả 429 ngay, không xếp hàng, không tốn luồng; IP khác không ảnh hưởng.
// Nhờ vậy một máy không thể một mình chiếm cả 50 luồng Tomcat bằng các kết nối chậm (RateLimitFilter chỉ đếm lúc request BẮT ĐẦU nên không chặn được).
//
// Khi nào nhả chỗ: trong finally khi chain.doFilter trả về, kể cả lỗi hay client ngắt. Request chuyển sang xử lý bất đồng bộ (tải tệp bằng StreamingResponseBody)
// thì nhả NGAY lúc bắt đầu async, vì lúc đó luồng Tomcat đã được trả về (thứ khan hiếm mà giới hạn này bảo vệ); phần ghi response chạy ở luồng riêng và đã bị chặn
// bởi trần tải tệp đồng thời (toàn hệ thống và theo người dùng) cùng hạn app.storage.download-timeout. Chọn cách này (thay vì giữ tới khi ghi xong) để
// quy tắc nhất quán, không phụ thuộc listener của container (nếu listener không được gọi thì chỗ rò vĩnh viễn và IP đó bị 429 mãi).
// Cổng quản trị (management.server.port) không áp dụng. Bảng có trần số khóa như RateLimitFilter (tràn thì cho qua, không đếm).
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
class ConcurrentRequestLimitFilter(props: AppProperties, environment: Environment, private val nat: NatPolicy) : OncePerRequestFilter() {
    private val baseLimit = props.limits.maxConcurrentRequestsPerIp.coerceAtLeast(1)
    private val permits = PerKeyPermits<String>(baseLimit, props.rateLimit.maxKeys)
    private val managementPort = environment.getProperty("management.server.port", Int::class.javaObjectType) ?: -1
    // Số luồng xử lý tối đa của Tomcat (mặc định của Spring Boot là 200): cận trên cho trần đồng thời của IP trong dải NAT (V2, xem NatPolicy.scaleConcurrent)
    private val threadsMax = (environment.getProperty("server.tomcat.threads.max", Int::class.javaObjectType) ?: DEFAULT_TOMCAT_THREADS).coerceAtLeast(1)
    private val lastWarnedMinute = AtomicLong(Long.MIN_VALUE)

    // Số request đang giữ chỗ (cho test và theo dõi)
    val activeRequests: Int get() = permits.totalHeld()

    override fun shouldNotFilter(request: HttpServletRequest): Boolean = managementPort > 0 && request.localPort == managementPort

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        // Cùng khóa với RateLimitFilter: IP của kết nối TCP (IPv6 gộp /64, IPv4-mapped về IPv4), không tin header nào về IP
        val ip = IpAddresses.rateLimitKey(request.remoteAddr)
        // IP thuộc dải NAT tin cậy (cấu hình) được nhân hệ số trần đồng thời (U4) nhưng không quá threads.max / 2 (V2); mặc định hệ số 1
        when (permits.tryAcquire(ip, NatPolicy.scaleConcurrent(baseLimit, nat.multiplierFor(request.remoteAddr), threadsMax))) {
            PerKeyPermits.Result.REJECTED -> {
                response.status = 429
                response.setHeader("Retry-After", RETRY_AFTER_SECONDS.toString())
                response.contentType = "application/json;charset=UTF-8"
                response.writer.write("""{"code":"RATE_LIMITED","message":"Có quá nhiều yêu cầu đang xử lý từ địa chỉ của bạn, vui lòng thử lại sau"}""")
                return
            }
            PerKeyPermits.Result.UNTRACKED -> {
                warnOverflow()
                chain.doFilter(request, response)
            }
            PerKeyPermits.Result.ACQUIRED -> try {
                chain.doFilter(request, response)
            } finally {
                // Nhả cả khi chain ném lỗi; async thì chỗ cũng nhả ở đây (xem chú thích đầu lớp)
                permits.release(ip)
            }
        }
    }

    // Tối đa một dòng cảnh báo mỗi phút, không kèm IP
    private fun warnOverflow() {
        val minute = System.currentTimeMillis() / 60_000
        val last = lastWarnedMinute.get()
        if (last != minute && lastWarnedMinute.compareAndSet(last, minute)) {
            log.warn("Bảng đếm request đồng thời theo IP đã đầy: tạm cho qua khóa mới (fail-open). Có thể đang bị tấn công làm đầy bảng.")
        }
    }

    private companion object {
        const val RETRY_AFTER_SECONDS = 1
        const val DEFAULT_TOMCAT_THREADS = 200
        val log = LoggerFactory.getLogger(ConcurrentRequestLimitFilter::class.java)
    }
}
