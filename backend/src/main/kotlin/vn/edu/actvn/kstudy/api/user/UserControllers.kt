package vn.edu.actvn.kstudy.api.user

import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import vn.edu.actvn.kstudy.api.security.AuthUser
import vn.edu.actvn.kstudy.api.user.dto.AdminUpdateUserRequest
import vn.edu.actvn.kstudy.api.user.dto.CreateUserRequest
import vn.edu.actvn.kstudy.api.user.dto.CreatedUserResponse
import vn.edu.actvn.kstudy.api.user.dto.ImportUsersRequest
import vn.edu.actvn.kstudy.api.user.dto.ImportUsersResponse
import vn.edu.actvn.kstudy.api.user.dto.SetEnabledRequest
import vn.edu.actvn.kstudy.api.user.dto.TemporaryPasswordResponse
import vn.edu.actvn.kstudy.api.user.dto.UpdateProfileRequest
import vn.edu.actvn.kstudy.api.user.dto.UserResponse

// Hồ sơ của chính mình: id lấy từ token, không nhận id từ client
@RestController
@RequestMapping("/api/me")
class MeController(private val userService: UserService) {
    @GetMapping
    @PreAuthorize("hasAnyRole('STUDENT', 'TEACHER', 'ADMIN')")
    fun me(user: AuthUser): UserResponse = userService.profile(user)

    @PutMapping
    @PreAuthorize("hasAnyRole('STUDENT', 'TEACHER', 'ADMIN')")
    fun update(user: AuthUser, @Valid @RequestBody req: UpdateProfileRequest): UserResponse =
        userService.updateProfile(user, req)
}

@RestController
@RequestMapping("/api/admin/users")
@PreAuthorize("hasRole('ADMIN')")
class AdminUserController(private val userService: UserService, private val importService: UserImportService) {
    @GetMapping
    fun search(@RequestParam(required = false) role: Role?, @RequestParam(required = false) q: String?): List<UserResponse> =
        userService.search(role, q)

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun create(@Valid @RequestBody req: CreateUserRequest): CreatedUserResponse = userService.create(req)

    // Nhập hàng loạt sinh viên (≤ 200 dòng, tất cả hoặc không). Giới hạn 3 lần/phút/admin ở UserRateLimitFilter.
    @PostMapping("/import")
    @ResponseStatus(HttpStatus.CREATED)
    fun import(@Valid @RequestBody req: ImportUsersRequest): ImportUsersResponse = importService.import(req)

    @PutMapping("/{id}")
    fun update(@PathVariable id: Long, @Valid @RequestBody req: AdminUpdateUserRequest): UserResponse = userService.adminUpdate(id, req)

    @PostMapping("/{id}/reset-password")
    fun resetPassword(@PathVariable id: Long): TemporaryPasswordResponse = userService.resetPassword(id)

    @PutMapping("/{id}/enabled")
    fun setEnabled(admin: AuthUser, @PathVariable id: Long, @Valid @RequestBody req: SetEnabledRequest): UserResponse =
        userService.setEnabled(admin, id, req.enabled)
}
