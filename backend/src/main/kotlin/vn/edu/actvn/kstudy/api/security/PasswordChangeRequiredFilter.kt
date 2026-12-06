package vn.edu.actvn.kstudy.api.security

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.filter.OncePerRequestFilter

// Tài khoản dùng mật khẩu tạm (admin cấp/đặt lại) phải đổi mật khẩu trước khi làm bất cứ việc gì khác.
// Kiểm tra ở server, không chỉ ẩn màn hình trên app: gọi API trực tiếp cũng bị chặn.
// Không đánh dấu @Component, vì filter này chỉ chạy bên trong chuỗi filter của Spring Security.
class PasswordChangeRequiredFilter : OncePerRequestFilter() {
    private val allowedPaths = setOf("/api/auth/change-password", "/api/auth/logout")

    // W4: với /api/me chỉ cho ĐỌC (app cần hiển thị tên/vai trò ở màn đổi mật khẩu); sửa hồ sơ phải đợi đổi mật khẩu xong
    private fun allowed(request: HttpServletRequest) =
        request.requestURI in allowedPaths || (request.requestURI == "/api/me" && request.method == "GET")

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val jwt = SecurityContextHolder.getContext().authentication?.principal as? Jwt
        if (jwt != null && jwt.getClaimAsBoolean(CLAIM) == true && !allowed(request)) {
            response.status = HttpServletResponse.SC_FORBIDDEN
            response.contentType = "application/json;charset=UTF-8"
            response.writer.write("""{"code":"PASSWORD_CHANGE_REQUIRED","message":"Bạn cần đổi mật khẩu trước khi tiếp tục"}""")
            return
        }
        chain.doFilter(request, response)
    }

    companion object {
        const val CLAIM = "mcp"
    }
}
