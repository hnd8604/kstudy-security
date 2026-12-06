package vn.edu.actvn.kstudy.api.security

import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Component
import vn.edu.actvn.kstudy.api.config.AppProperties
import vn.edu.actvn.kstudy.api.user.UserRepository
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

// V7: access token (JWT 15 phút) không thể "rút lại" bằng chữ ký, nên mỗi request đã xác thực đối chiếu claim "tv" của token với users.token_version (cột tăng khi đổi mật khẩu,
// đặt lại mật khẩu, bật/tắt tài khoản, đổi vai trò) và cờ enabled. Token bị coi là thu hồi nếu: thiếu claim tv (token cấp trước V7, chỉ là demo nên không tương thích ngược),
// người dùng không còn tồn tại, tài khoản bị vô hiệu hóa, hoặc tv lệch.
//
// Giá của việc này là MỘT truy vấn theo khóa chính (hai cột) mỗi request; có đệm ngắn theo id người dùng (app.jwt.revocation-cache-ttl, mặc định 5 giây) để một lớp 60 sinh viên
// điểm danh cùng lúc không thành 60 truy vấn mỗi giây. Hệ quả cần biết: token bị thu hồi có thể còn dùng được tối đa TTL đó (mặc định 5 giây) sau khi admin bấm, thay vì 15 phút.
// Bộ nhớ đệm có trần số khóa; đầy thì khóa mới không được lưu (đọc DB mỗi request) chứ không bao giờ bỏ qua kiểm tra. Chỉ lưu kết quả TÌM THẤY, người dùng đã xóa luôn đọc lại DB.
@Component
class TokenRevocationService(private val users: UserRepository, props: AppProperties, private val clock: Clock) {
    private class Entry(val tokenVersion: Long, val enabled: Boolean, val expiresAtMillis: Long)

    private val ttlMillis = props.jwt.revocationCacheTtl.toMillis()
    private val maxEntries = props.jwt.revocationCacheMaxEntries
    private val cache = ConcurrentHashMap<Long, Entry>()
    // 0 (không phải Long.MIN_VALUE): now - MIN_VALUE tràn số âm và việc dọn không bao giờ chạy (L2)
    private val lastPurgeMillis = AtomicLong(0L)

    // Số khóa đang nhớ (để test/giám sát; không chứa id nào)
    val cachedCount: Int get() = cache.size

    fun isRevoked(jwt: Jwt): Boolean {
        val claimed = (jwt.claims[CLAIM] as? Number)?.toLong() ?: return true
        val userId = jwt.subject?.toLongOrNull() ?: return true
        val state = stateOf(userId, claimed) ?: return true
        return !state.enabled || state.tokenVersion != claimed
    }

    private fun stateOf(userId: Long, claimed: Long): Entry? {
        if (ttlMillis <= 0) return load(userId, 0)
        val now = clock.millis()
        val cached = cache[userId]
        // M1: token_version chỉ TĂNG. Token mang tv MỚI HƠN bản đệm (vừa đổi mật khẩu/đăng nhập lại sau khi admin đặt lại) thì bản đệm đã cũ:
        // đọc lại DB thay vì từ chối token hợp lệ suốt TTL. Token mang tv cũ hơn/bằng vẫn dùng bản đệm (thu hồi có độ trễ tối đa TTL, như tài liệu).
        if (cached != null && now < cached.expiresAtMillis && claimed <= cached.tokenVersion) return cached
        val fresh = load(userId, now) ?: run { cache.remove(userId); return null }
        if (cache.size >= maxEntries) purgeExpired(now)
        if (cache.size < maxEntries || cache.containsKey(userId)) cache[userId] = fresh
        return fresh
    }

    private fun load(userId: Long, now: Long): Entry? =
        users.findAuthState(userId)?.let { Entry(it.tokenVersion, it.enabled, now + ttlMillis) }

    // Dọn khóa hết hạn khi đầy, tối đa một lần mỗi TTL (không quét O(n) trên mỗi request)
    private fun purgeExpired(now: Long) {
        val last = lastPurgeMillis.get()
        if (now - last >= ttlMillis && lastPurgeMillis.compareAndSet(last, now)) {
            cache.values.removeIf { now >= it.expiresAtMillis }
        }
    }

    companion object {
        // Tên claim JWT mang thế hệ token (TokenService ghi, bộ lọc này đọc)
        const val CLAIM = "tv"
    }
}
