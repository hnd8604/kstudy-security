package vn.edu.actvn.kstudy.api.auth

import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import vn.edu.actvn.kstudy.api.auth.dto.ChangePasswordRequest
import vn.edu.actvn.kstudy.api.auth.dto.LoginRequest
import vn.edu.actvn.kstudy.api.auth.dto.RefreshRequest
import vn.edu.actvn.kstudy.api.auth.dto.RegisterRequest
import vn.edu.actvn.kstudy.api.auth.dto.TokenResponse
import vn.edu.actvn.kstudy.api.security.AuthUser
import vn.edu.actvn.kstudy.api.user.dto.UserResponse

@RestController
@RequestMapping("/api/auth")
class AuthController(private val authService: AuthService) {

    @PostMapping("/login")
    fun login(@Valid @RequestBody req: LoginRequest): TokenResponse = authService.login(req)

    @PostMapping("/refresh")
    fun refresh(@Valid @RequestBody req: RefreshRequest): TokenResponse = authService.refresh(req.refreshToken)

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun logout(@Valid @RequestBody req: RefreshRequest) = authService.logout(req.refreshToken)

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    fun register(@Valid @RequestBody req: RegisterRequest): UserResponse = authService.register(req)

    // Các endpoint trên là công khai (SecurityConfig permitAll); đổi mật khẩu thì phải đăng nhập, mọi vai trò đều được
    @PostMapping("/change-password")
    @PreAuthorize("hasAnyRole('STUDENT', 'TEACHER', 'ADMIN')")
    fun changePassword(user: AuthUser, @Valid @RequestBody req: ChangePasswordRequest): TokenResponse =
        authService.changePassword(user, req)
}
