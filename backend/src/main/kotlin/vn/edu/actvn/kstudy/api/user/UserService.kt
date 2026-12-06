package vn.edu.actvn.kstudy.api.user

import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import vn.edu.actvn.kstudy.api.audit.AuditAction
import vn.edu.actvn.kstudy.api.audit.AuditService
import vn.edu.actvn.kstudy.api.auth.TokenService
import vn.edu.actvn.kstudy.api.common.ApiException
import vn.edu.actvn.kstudy.api.crypto.CryptoService
import vn.edu.actvn.kstudy.api.crypto.Randoms
import vn.edu.actvn.kstudy.api.security.AuthUser
import vn.edu.actvn.kstudy.api.user.dto.CreateUserRequest
import vn.edu.actvn.kstudy.api.user.dto.CreatedUserResponse
import vn.edu.actvn.kstudy.api.user.dto.TemporaryPasswordResponse
import vn.edu.actvn.kstudy.api.user.dto.UpdateProfileRequest
import vn.edu.actvn.kstudy.api.user.dto.UserResponse
import java.time.Clock

@Service
class UserService(
    private val users: UserRepository,
    private val passwordEncoder: PasswordEncoder,
    private val crypto: CryptoService,
    private val tokens: TokenService,
    private val audit: AuditService,
    private val clock: Clock,
    txManager: PlatformTransactionManager,
) {
    private val shortTx = TransactionTemplate(txManager)

    @Transactional(readOnly = true)
    fun profile(user: AuthUser): UserResponse = UserResponse.from(load(user.id))

    @Transactional
    fun updateProfile(user: AuthUser, req: UpdateProfileRequest): UserResponse {
        val entity = load(user.id)
        val email = req.email?.trim()?.lowercase()?.ifBlank { null }
        val lookup = email?.let(crypto::blindIndex)
        if (lookup != null) {
            val owner = users.findByEmailLookup(lookup)
            if (owner != null && owner.id != entity.id) throw ApiException.conflict("EMAIL_TAKEN", "Email đã được dùng cho tài khoản khác")
        }
        entity.fullName = req.fullName.trim()
        entity.email = email
        entity.emailLookup = lookup
        entity.phone = req.phone?.ifBlank { null }
        // Chỉ ghi tên trường đã sửa, không ghi giá trị: audit log không nên chứa thông tin cá nhân
        audit.log(AuditAction.PROFILE_UPDATED, "USER", entity.id, mapOf("fields" to listOf("fullName", "email", "phone")))
        return UserResponse.from(entity)
    }

    // ---- Dành cho admin ----

    @Transactional(readOnly = true)
    fun search(role: Role?, q: String?): List<UserResponse> {
        // q rỗng/toàn khoảng trắng coi như không có q. Chọn câu truy vấn theo tổ hợp, không truyền tham số null vào SQL (F1, xem UserRepository)
        val text = q?.trim()?.take(50)?.ifBlank { null }
        val found = when {
            role == null && text == null -> users.listAll()
            role != null && text == null -> users.listByRole(role)
            role == null -> users.searchByText(escapeLike(text!!))
            else -> users.searchByRoleAndText(role, escapeLike(text!!))
        }
        return found.map(UserResponse::from)
    }

    @Transactional
    fun create(req: CreateUserRequest): CreatedUserResponse {
        if (users.existsByUsername(req.username)) throw ApiException.conflict("USERNAME_TAKEN", "Tên đăng nhập đã tồn tại")
        if (req.role == Role.STUDENT && req.studentCode.isNullOrBlank()) {
            throw ApiException.badRequest("STUDENT_CODE_REQUIRED", "Sinh viên phải có mã sinh viên")
        }
        req.studentCode?.let {
            if (users.existsByStudentCode(it)) throw ApiException.conflict("STUDENT_CODE_TAKEN", "Mã sinh viên đã tồn tại")
        }
        val email = req.email?.trim()?.lowercase()?.ifBlank { null }
        val lookup = email?.let(crypto::blindIndex)
        if (lookup != null && users.findByEmailLookup(lookup) != null) {
            throw ApiException.conflict("EMAIL_TAKEN", "Email đã được dùng cho tài khoản khác")
        }

        // Admin không tự đặt mật khẩu: server sinh ngẫu nhiên, người dùng buộc phải đổi ở lần đăng nhập đầu
        val temporaryPassword = Randoms.password()
        val user = User(
            username = req.username,
            passwordHash = passwordEncoder.encode(temporaryPassword)!!,
            role = req.role,
            fullName = req.fullName.trim(),
            studentCode = req.studentCode,
        ).apply {
            this.email = email
            this.emailLookup = lookup
            this.phone = req.phone
            this.mustChangePassword = true
            this.createdAt = clock.instant()
        }
        users.save(user)
        audit.log(AuditAction.USER_CREATED, "USER", user.id, mapOf("username" to user.username, "role" to user.role.name))
        return CreatedUserResponse(UserResponse.from(user), temporaryPassword)
    }

    // bcrypt chạy TRƯỚC transaction (không giữ connection DB, không kéo dài cửa sổ xung đột), rồi MỘT transaction ngắn ghi bằng UPDATE không kiểm version (U5, xem
    // UserRepository.resetPasswordByAdmin): admin không bao giờ thua một lượt cập nhật hồ sơ của chính người dùng đó. Kiểm tồn tại trước để id sai không tốn bcrypt.
    fun resetPassword(userId: Long): TemporaryPasswordResponse {
        if (!users.existsById(userId)) throw ApiException.notFound("Không tìm thấy người dùng")
        val temporaryPassword = Randoms.password()
        val hash = passwordEncoder.encode(temporaryPassword)!!
        shortTx.executeWithoutResult {
            if (users.resetPasswordByAdmin(userId, hash) == null) throw ApiException.notFound("Không tìm thấy người dùng")
            tokens.revokeAll(userId) // đăng xuất khỏi mọi thiết bị
            audit.log(AuditAction.PASSWORD_RESET, "USER", userId)
        }
        return TemporaryPasswordResponse(temporaryPassword)
    }

    @Transactional
    fun setEnabled(admin: AuthUser, userId: Long, enabled: Boolean): UserResponse {
        if (admin.id == userId && !enabled) throw ApiException.badRequest("CANNOT_DISABLE_SELF", "Không thể tự khóa tài khoản của mình")
        // UPDATE không kiểm version (U5). Chưa đọc entity nào trong transaction này nên findById bên dưới đọc dòng đã cập nhật.
        if (users.setEnabledByAdmin(userId, enabled) == null) throw ApiException.notFound("Không tìm thấy người dùng")
        if (!enabled) tokens.revokeAll(userId)
        audit.log(AuditAction.USER_STATUS_CHANGED, "USER", userId, mapOf("enabled" to enabled))
        return UserResponse.from(load(userId))
    }

    // Coi `\`, `%`, `_` trong ô tìm kiếm là ký tự thường (X5): thoát bằng `\`, khớp với `escape '\'` trong UserRepository
    private fun escapeLike(text: String): String = text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    private fun load(id: Long): User = users.findById(id).orElseThrow { ApiException.notFound("Không tìm thấy người dùng") }
}
