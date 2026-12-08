package vn.edu.actvn.kstudy.api.security

import org.springframework.core.MethodParameter
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.support.WebDataBinderFactory
import org.springframework.web.context.request.NativeWebRequest
import org.springframework.web.method.support.HandlerMethodArgumentResolver
import org.springframework.web.method.support.ModelAndViewContainer
import vn.edu.actvn.kstudy.api.common.ApiException
import vn.edu.actvn.kstudy.api.user.Role

// Người dùng của request hiện tại, đọc từ JWT đã được Spring Security xác minh chữ ký.
// Không bao giờ lấy userId từ body/query do client gửi lên.
data class AuthUser(val id: Long, val username: String, val role: Role) {
    val isAdmin get() = role == Role.ADMIN

    companion object {
        // Các claim này luôn có vì chính server tạo JWT (TokenService) và chữ ký đã được kiểm tra
        fun from(jwt: Jwt) = AuthUser(
            id = jwt.subject!!.toLong(),
            username = jwt.getClaimAsString("usr")!!,
            role = Role.valueOf(jwt.getClaimAsString("role")!!),
        )

        fun current(): AuthUser? =
            (SecurityContextHolder.getContext().authentication?.principal as? Jwt)?.let(::from)
    }
}

// Cho phép controller khai báo tham số "user: AuthUser"
class AuthUserArgumentResolver : HandlerMethodArgumentResolver {
    override fun supportsParameter(parameter: MethodParameter) = parameter.parameterType == AuthUser::class.java

    override fun resolveArgument(
        parameter: MethodParameter,
        mavContainer: ModelAndViewContainer?,
        webRequest: NativeWebRequest,
        binderFactory: WebDataBinderFactory?,
    ): Any = AuthUser.current() ?: throw ApiException.unauthorized("UNAUTHENTICATED", "Bạn chưa đăng nhập")
}
