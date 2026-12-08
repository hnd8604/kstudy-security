package vn.edu.actvn.kstudy.api.common

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import vn.edu.actvn.kstudy.api.config.AppProperties
import vn.edu.actvn.kstudy.api.security.AuthUser
import java.util.concurrent.Semaphore

// Giới hạn số lượt UPLOAD multipart xử lý ĐỒNG THỜI (thay limit_conn upload của Nginx trước đây; R3, T3). Hai tầng:
//  - toàn hệ thống (app.storage.max-concurrent-uploads): mỗi lượt có thể ghi tới max-request-size (17 MB) tệp tạm vào tmpfs /tmp (nằm trong RAM của container)
//    rồi tốn thêm vài chục MB heap để kiểm tra và mã hóa tệp, nên phải có trần cứng để ngân sách RAM (xem Dockerfile) đúng;
//  - theo người dùng (app.storage.max-concurrent-uploads-per-user, id lấy từ token): một người không chiếm hết chỗ của người khác bằng nhiều upload song song.
// Hết chỗ ở tầng nào thì 429 NGAY, không xếp hàng (xếp hàng là giữ luồng Tomcat và connection của kẻ gửi chậm); lượt bị từ chối tầng sau trả lại chỗ tầng trước.
//
// Vị trí trong chuỗi filter: SAU Spring Security (order -100) và TRƯỚC DispatcherServlet.
//  - Sau Security để biết AuthUser (cần cho trần theo người dùng) và để request không có token (401) không bao giờ tới đây.
//  - Nhưng Security CHƯA ĐỦ để chặn kẻ chưa đăng nhập: endpoint permitAll (như /api/auth/login) vẫn đi tới DispatcherServlet, và DispatcherServlet phân tích multipart
//    TRƯỚC controller, nên multipart gửi tới đó vẫn tốn luồng/chỗ upload. Phần này do RequestBodyGuardFilter đảm nhiệm (chạy trước Security): multipart chỉ được nhận ở
//    POST /api/classes/{id}/leave-requests (nơi cần token STUDENT), chỗ khác bị 415 trước khi tới đây. Vì thế mọi request multipart tới được filter này đều đã có AuthUser.
//  - Trước DispatcherServlet vì chính DispatcherServlet mới phân tích multipart và ghi tệp tạm, nên chỗ phải được giữ từ TRƯỚC lúc đó tới khi xử lý xong,
//    rồi nhả trong finally (kể cả lỗi hay client ngắt).
@Component
@Order(0)
class UploadConcurrencyFilter(props: AppProperties) : OncePerRequestFilter() {
    private val permits = Semaphore(props.storage.maxConcurrentUploads.coerceAtLeast(1))
    private val perUser = PerKeyPermits<Long>(props.storage.maxConcurrentUploadsPerUser.coerceAtLeast(1))

    // Số chỗ upload còn trống (cho test và theo dõi)
    val availablePermits: Int get() = permits.availablePermits()

    override fun shouldNotFilter(request: HttpServletRequest): Boolean =
        request.contentType?.startsWith("multipart/", ignoreCase = true) != true

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        // Trần theo người dùng trước (rẻ, không đụng chỗ chung); không có AuthUser (không xảy ra: xem chú thích đầu lớp) thì chỉ còn trần chung
        val userId = AuthUser.current()?.id
        var userHeld = false
        if (userId != null) {
            when (perUser.tryAcquire(userId)) {
                PerKeyPermits.Result.REJECTED -> {
                    tooMany(response, "Bạn đang có một lượt gửi tệp chưa xong, vui lòng đợi nó hoàn tất rồi gửi tiếp")
                    return
                }
                PerKeyPermits.Result.ACQUIRED -> userHeld = true
                PerKeyPermits.Result.UNTRACKED -> {} // bảng đếm đầy (fail-open): không đếm, và không được release
            }
        }
        if (!permits.tryAcquire()) {
            if (userHeld) perUser.release(userId!!)
            tooMany(response, "Máy chủ đang xử lý nhiều tệp tải lên, vui lòng thử lại sau vài giây")
            return
        }
        try {
            chain.doFilter(request, response)
        } finally {
            permits.release()
            if (userHeld) perUser.release(userId!!)
        }
    }

    private fun tooMany(response: HttpServletResponse, message: String) {
        response.status = 429
        response.setHeader("Retry-After", RETRY_AFTER_SECONDS.toString())
        response.contentType = "application/json;charset=UTF-8"
        response.writer.write("""{"code":"RATE_LIMITED","message":"$message"}""")
    }

    private companion object {
        const val RETRY_AFTER_SECONDS = 3
    }
}
