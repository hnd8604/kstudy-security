package vn.edu.actvn.kstudy.api.user

import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import vn.edu.actvn.kstudy.api.audit.AuditAction
import vn.edu.actvn.kstudy.api.audit.AuditService
import vn.edu.actvn.kstudy.api.auth.TokenService
import vn.edu.actvn.kstudy.api.common.ApiException
import vn.edu.actvn.kstudy.api.common.Constraints
import vn.edu.actvn.kstudy.api.config.AppProperties
import vn.edu.actvn.kstudy.api.crypto.CryptoService
import vn.edu.actvn.kstudy.api.crypto.Randoms
import vn.edu.actvn.kstudy.api.security.AuthUser
import vn.edu.actvn.kstudy.api.user.dto.AdminUpdateUserRequest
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
    private val props: AppProperties,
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
        // Chỉ sửa và ghi audit các trường THẬT SỰ đổi (so sánh email qua chỉ mục mù); không đổi gì thì không ghi audit. Audit chỉ có tên trường, không có giá trị:
        // không để thông tin cá nhân vào nhật ký. Bước 15: giới tính, ngày sinh, địa chỉ (PUT: bỏ trống = xóa). Trường học vụ KHÔNG sửa được ở đây (chỉ admin).
        val changed = mutableListOf<String>()
        fun <T> set(field: String, old: T, new: T, apply: (T) -> Unit) {
            if (old != new) {
                apply(new)
                changed += field
            }
        }
        set("fullName", entity.fullName, req.fullName.trim()) { entity.fullName = it }
        set("email", entity.emailLookup, lookup) { entity.emailLookup = it; entity.email = email }
        set("phone", entity.phone, req.phone?.ifBlank { null }) { entity.phone = it }
        set("gender", entity.gender, req.gender) { entity.gender = it }
        set("dateOfBirth", entity.dateOfBirth, req.dateOfBirth) { entity.dateOfBirth = it }
        set("address", entity.address, req.address?.trim()?.ifBlank { null }) { entity.address = it }
        if (changed.isNotEmpty()) audit.log(AuditAction.PROFILE_UPDATED, "USER", entity.id, mapOf("fields" to changed))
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
        return found.map(UserResponse::forAdmin)
    }

    @Transactional
    fun create(req: CreateUserRequest): CreatedUserResponse {
        if (users.existsByUsername(req.username)) throw ApiException.conflict("USERNAME_TAKEN", "Tên đăng nhập đã tồn tại")
        if (req.role == Role.STUDENT && req.studentCode.isNullOrBlank()) {
            throw ApiException.badRequest("STUDENT_CODE_REQUIRED", "Sinh viên phải có mã sinh viên")
        }
        // Mã sinh viên luôn chữ hoa (không phân biệt hoa/thường: 'at1801' và 'AT1801' là một mã)
        val studentCode = req.studentCode?.trim()?.uppercase()?.ifBlank { null }
        studentCode?.let {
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
            studentCode = studentCode,
        ).apply {
            this.email = email
            this.emailLookup = lookup
            this.phone = req.phone
            this.gender = req.gender
            this.dateOfBirth = req.dateOfBirth
            this.address = req.address?.trim()?.ifBlank { null }
            this.major = req.major?.trim()?.ifBlank { null }
            this.className = req.className?.trim()?.ifBlank { null }
            this.department = req.department?.trim()?.ifBlank { null }
            this.degree = req.degree?.trim()?.ifBlank { null }
            this.subject = req.subject?.trim()?.ifBlank { null }
            this.mustChangePassword = true
            this.createdAt = clock.instant()
            this.tempPasswordExpiresAt = createdAt.plus(props.security.tempPasswordTtl)
        }
        try {
            // Ghi ngay (flush) để vi phạm chỉ mục mã sinh viên do hai yêu cầu đua nhau hiện ra Ở ĐÂY và được đổi về đúng mã 409, không đợi tới lúc commit
            users.saveAndFlush(user)
        } catch (e: DataIntegrityViolationException) {
            if (Constraints.isStudentCode(e)) throw ApiException.conflict("STUDENT_CODE_TAKEN", "Mã sinh viên đã tồn tại")
            throw e
        }
        audit.log(AuditAction.USER_CREATED, "USER", user.id, mapOf("username" to user.username, "role" to user.role.name))
        return CreatedUserResponse(UserResponse.forAdmin(user), temporaryPassword)
    }

    // Admin sửa hồ sơ người khác (PUT /api/admin/users/{id}). Thay thế toàn bộ trường hồ sơ; KHÔNG đổi username, role, mật khẩu, trạng thái.
    // Dùng khóa lạc quan @Version của User như sửa hồ sơ của chính người dùng (admin gặp 409 UPDATE_CONFLICT nếu người dùng vừa sửa cùng lúc: tải lại rồi lưu lại).
    // Audit USER_UPDATED chỉ ghi TÊN các trường đã đổi, không ghi giá trị cá nhân.
    @Transactional
    fun adminUpdate(id: Long, req: AdminUpdateUserRequest): UserResponse {
        val entity = load(id)
        val code = req.studentCode?.trim()?.uppercase()?.ifBlank { null }
        if (entity.role == Role.STUDENT) {
            if (code == null) throw ApiException.badRequest("STUDENT_CODE_REQUIRED", "Sinh viên phải có mã sinh viên")
            val owner = users.findByStudentCode(code)
            if (owner != null && owner.id != entity.id) throw ApiException.conflict("DUPLICATE_STUDENT_CODE", "Mã sinh viên đã tồn tại")
        } else if (code != null) {
            throw ApiException.validation(mapOf("studentCode" to "Chỉ tài khoản sinh viên mới có mã sinh viên"))
        }
        val email = req.email?.trim()?.lowercase()?.ifBlank { null }
        val lookup = email?.let(crypto::blindIndex)
        if (lookup != null) {
            val owner = users.findByEmailLookup(lookup)
            if (owner != null && owner.id != entity.id) throw ApiException.conflict("DUPLICATE_EMAIL", "Email đã được dùng cho tài khoản khác")
        }

        val changed = mutableListOf<String>()
        fun <T> set(field: String, old: T, new: T, apply: (T) -> Unit) {
            if (old != new) {
                apply(new)
                changed += field
            }
        }
        fun text(value: String?) = value?.trim()?.ifBlank { null }
        set("fullName", entity.fullName, req.fullName.trim()) { entity.fullName = it }
        set("studentCode", entity.studentCode, code) { entity.studentCode = it }
        set("email", entity.emailLookup, lookup) { entity.emailLookup = it; entity.email = email }
        set("phone", entity.phone, req.phone?.ifBlank { null }) { entity.phone = it }
        set("gender", entity.gender, req.gender) { entity.gender = it }
        set("dateOfBirth", entity.dateOfBirth, req.dateOfBirth) { entity.dateOfBirth = it }
        set("address", entity.address, text(req.address)) { entity.address = it }
        set("major", entity.major, text(req.major)) { entity.major = it }
        set("className", entity.className, text(req.className)) { entity.className = it }
        set("department", entity.department, text(req.department)) { entity.department = it }
        set("degree", entity.degree, text(req.degree)) { entity.degree = it }
        set("subject", entity.subject, text(req.subject)) { entity.subject = it }
        if (changed.isNotEmpty()) {
            try {
                users.flush() // như create: đua nhau trên mã sinh viên thì 409 DUPLICATE_STUDENT_CODE
            } catch (e: DataIntegrityViolationException) {
                if (Constraints.isStudentCode(e)) throw ApiException.conflict("DUPLICATE_STUDENT_CODE", "Mã sinh viên đã tồn tại")
                throw e
            }
            audit.log(AuditAction.USER_UPDATED, "USER", entity.id, mapOf("fields" to changed))
        }
        return UserResponse.forAdmin(entity)
    }

    // bcrypt chạy TRƯỚC transaction (không giữ connection DB, không kéo dài cửa sổ xung đột), rồi MỘT transaction ngắn ghi bằng UPDATE không kiểm version (U5, xem
    // UserRepository.resetPasswordByAdmin): admin không bao giờ thua một lượt cập nhật hồ sơ của chính người dùng đó. Kiểm tồn tại trước để id sai không tốn bcrypt.
    fun resetPassword(userId: Long): TemporaryPasswordResponse {
        if (!users.existsById(userId)) throw ApiException.notFound("Không tìm thấy người dùng")
        val temporaryPassword = Randoms.password()
        val hash = passwordEncoder.encode(temporaryPassword)!!
        shortTx.executeWithoutResult {
            // Hạn tính từ lúc GHI (sau bcrypt), không từ lúc bắt đầu
            if (users.resetPasswordByAdmin(userId, hash, clock.instant().plus(props.security.tempPasswordTtl)) == null) throw ApiException.notFound("Không tìm thấy người dùng")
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
        return UserResponse.forAdmin(load(userId))
    }

    // Coi `\`, `%`, `_` trong ô tìm kiếm là ký tự thường (X5): thoát bằng `\`, khớp với `escape '\'` trong UserRepository
    private fun escapeLike(text: String): String = text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    private fun load(id: Long): User = users.findById(id).orElseThrow { ApiException.notFound("Không tìm thấy người dùng") }
}
