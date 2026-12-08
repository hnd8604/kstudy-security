package vn.edu.actvn.kstudy.api.security

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.filter.OncePerRequestFilter

// Chạy ngay SAU BearerTokenAuthenticationFilter (chữ ký + hạn đã được kiểm) và TRƯỚC PasswordChangeRequiredFilter/phân quyền: token bị thu hồi nhận 401 TOKEN_REVOKED
// chứ không phải 403 hay 200. Thân lỗi cùng khuôn ErrorBody ({code, message}, không có "fields"). Không đánh dấu @Component: chỉ chạy trong chuỗi filter của Spring Security
// (SecurityConfig tạo), như PasswordChangeRequiredFilter. Cũng chạy trên cổng quản trị: token thu hồi gửi tới đó cũng bị từ chối; không token thì không làm gì.
class TokenRevocationFilter(private val revocation: TokenRevocationService) : OncePerRequestFilter() {
    // Các endpoint công khai của /api/auth không cần access token: app lỡ gửi kèm token đã thu hồi thì refresh/đăng xuất vẫn phải chạy để tự phục hồi
    override fun shouldNotFilter(request: HttpServletRequest): Boolean = request.requestURI in PUBLIC_AUTH_PATHS

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val jwt = SecurityContextHolder.getContext().authentication?.principal as? Jwt
        if (jwt != null && revocation.isRevoked(jwt)) {
            SecurityContextHolder.clearContext()
            response.status = HttpServletResponse.SC_UNAUTHORIZED
            // Cùng dạng header với BearerTokenAuthenticationEntryPoint của Spring Security (chỉ ASCII: header HTTP)
            response.setHeader("WWW-Authenticate", """Bearer error="invalid_token", error_description="The token has been revoked"""")
            response.contentType = "application/json;charset=UTF-8"
            response.writer.write(BODY)
            return
        }
        chain.doFilter(request, response)
    }

    companion object {
        const val CODE = "TOKEN_REVOKED"
        private val PUBLIC_AUTH_PATHS = setOf("/api/auth/login", "/api/auth/refresh", "/api/auth/logout", "/api/auth/register")
        private const val BODY = """{"code":"$CODE","message":"Phiên đăng nhập đã bị thu hồi (tài khoản đổi mật khẩu, đổi quyền hoặc bị khóa), vui lòng đăng nhập lại"}"""
    }
}
