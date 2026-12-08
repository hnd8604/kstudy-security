package vn.edu.actvn.kstudy.api.auth

import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import vn.edu.actvn.kstudy.api.audit.AuditAction
import vn.edu.actvn.kstudy.api.audit.AuditService
import vn.edu.actvn.kstudy.api.auth.dto.ChangePasswordRequest
import vn.edu.actvn.kstudy.api.auth.dto.LoginRequest
import vn.edu.actvn.kstudy.api.auth.dto.RegisterRequest
import vn.edu.actvn.kstudy.api.auth.dto.TokenResponse
import vn.edu.actvn.kstudy.api.common.ApiException
import vn.edu.actvn.kstudy.api.common.Constraints
import vn.edu.actvn.kstudy.api.common.GlobalExceptionHandler
import vn.edu.actvn.kstudy.api.config.AppProperties
import vn.edu.actvn.kstudy.api.crypto.CryptoService
import vn.edu.actvn.kstudy.api.security.AuthUser
import vn.edu.actvn.kstudy.api.user.Role
import vn.edu.actvn.kstudy.api.user.User
import vn.edu.actvn.kstudy.api.user.UserRepository
import vn.edu.actvn.kstudy.api.user.dto.UserResponse
import java.time.Clock
import java.time.Instant

@Service
class AuthService(
    private val users: UserRepository,
    private val passwordEncoder: PasswordEncoder,
    private val tokens: TokenService,
    private val audit: AuditService,
    private val props: AppProperties,
    private val clock: Clock,
    private val loginRateLimiter: LoginRateLimiter,
    private val crypto: CryptoService,
    txManager: PlatformTransactionManager,
) {
    // Hash giả để so sánh khi tài khoản không tồn tại, giữ thời gian phản hồi giống nhau
    private val dummyHash: String = passwordEncoder.encode("kstudy-timing-equalizer")!!

    // Mỗi bước ghi vào DB là một transaction NGẮN (xem login). Không dùng @Transactional cho cả hàm login.
    private val shortTx = TransactionTemplate(txManager)

    // KHÔNG @Transactional cho cả hàm. Thứ tự (S7, S4):
    //  1) rate limit TRƯỚC mọi thứ (chưa mở transaction, chưa xin connection DB): lượt bị 429 không tốn connection;
    //  2) đọc user (repository tự mở transaction ngắn rồi trả connection);
    //  3) bcrypt (mất cả phần tư giây) KHÔNG giữ connection DB nào: pool nhỏ không bị cạn khi có nhiều lượt đăng nhập cùng lúc;
    //  4) transaction ngắn để ghi kết quả (bộ đếm + audit + cấp token). Lỗi nghiệp vụ được ném SAU khi transaction đã commit, nên bộ đếm
    //     số lần sai và audit log luôn được lưu (trước đây phải dùng noRollbackFor; thiếu thì bộ đếm luôn về 0 và không bao giờ khóa).
    // Đăng nhập đúng KHÔNG ghi đè cả dòng users từ entity đã đọc trước bcrypt: lúc bcrypt chạy, admin có thể vừa đặt lại mật khẩu hoặc
    // vô hiệu hóa tài khoản, và ghi cả entity cũ đè lên là đảo ngược thao tác của admin (S4). Chỉ chạy một UPDATE có điều kiện đụng đúng hai
    // cột bộ đếm đăng nhập, và chỉ khi dòng vẫn là dòng đã xác thực (cùng password_hash, còn enabled, chưa bị khóa).
    fun login(req: LoginRequest): TokenResponse {
        loginRateLimiter.check(req.username)
        val username = req.username.trim().lowercase()
        val now = clock.instant()
        val user = users.findByUsername(username)

        if (user == null) {
            // Vẫn chạy bcrypt: nếu trả lời ngay, kẻ tấn công đo thời gian là biết tài khoản nào tồn tại
            passwordEncoder.matches(req.password, dummyHash)
            // Tên không tồn tại KHÔNG ghi nguyên văn (S9): người dùng hay gõ nhầm mật khẩu vào ô tên đăng nhập, và audit log đọc được bởi
            // admin, lưu lâu dài, không xóa được. Chỉ ghi HMAC rút gọn: vẫn đối chiếu được "cùng một tên bị dò nhiều lần" mà không đọc ngược
            // được tên (cần khóa HMAC của server).
            shortTx.executeWithoutResult {
                audit.log(
                    AuditAction.LOGIN_FAILED, details = mapOf("reason" to "UNKNOWN_USER"),
                    actorId = null, actorUsername = unknownUserLabel(username),
                )
            }
            throw badCredentials()
        }

        if (user.lockedUntil?.isAfter(now) == true) {
            // Đang bị khóa: không kiểm tra mật khẩu thật (đoán đúng lúc này cũng vô ích), không gia hạn khóa
            passwordEncoder.matches(req.password, dummyHash)
            shortTx.executeWithoutResult {
                audit.log(AuditAction.LOGIN_FAILED, "USER", user.id, mapOf("reason" to "LOCKED"), user.id, user.username)
            }
            throw badCredentials()
        }

        if (!passwordEncoder.matches(req.password, user.passwordHash)) {
            recordFailedPassword(user, now)
            throw badCredentials()
        }

        // Mật khẩu ĐÚNG (bcrypt ở trên) nhưng là mật khẩu tạm đã hết hạn: tới đây mới được nói ra (người sai mật khẩu đã bị 401 thường ở trên, không biết gì về hạn).
        // Không cộng bộ đếm sai (mật khẩu đúng), không đụng bộ đếm/khóa, không cấp token; chỉ ghi audit. Kiểm trong transaction ngắn trên dòng ĐỌC LẠI: admin có thể vừa đặt lại
        // mật khẩu/khóa tài khoản trong lúc bcrypt chạy (hạn mới đi cùng mật khẩu mới), khi đó theo đúng nhánh CHANGED_DURING_LOGIN như đăng nhập thường.
        if (user.enabled && user.tempPasswordExpired(now)) {
            val expired = shortTx.execute {
                val fresh = users.findById(user.id!!).orElse(null)
                when {
                    fresh == null -> false
                    !fresh.enabled -> {
                        // Bị vô hiệu hóa đúng lúc bcrypt chạy: ghi như nhánh DISABLED thường (không báo hết hạn cho tài khoản đã khóa)
                        audit.log(AuditAction.LOGIN_FAILED, "USER", user.id, mapOf("reason" to "DISABLED"), user.id, user.username)
                        false
                    }
                    fresh.passwordHash != user.passwordHash || fresh.lockedUntil?.isAfter(now) == true -> {
                        audit.log(AuditAction.LOGIN_FAILED, "USER", user.id, mapOf("reason" to "CHANGED_DURING_LOGIN"), user.id, user.username)
                        false
                    }
                    else -> {
                        audit.log(AuditAction.LOGIN_FAILED, "USER", user.id, mapOf("reason" to "TEMP_PASSWORD_EXPIRED"), user.id, user.username)
                        true
                    }
                }
            } == true
            throw if (expired) tempPasswordExpired() else badCredentials()
        }

        val issued = shortTx.execute {
            if (!user.enabled) {
                audit.log(AuditAction.LOGIN_FAILED, "USER", user.id, mapOf("reason" to "DISABLED"), user.id, user.username)
                return@execute null
            }
            if (users.resetLoginStateIfUnchanged(user.id!!, user.passwordHash, now) == null) {
                // Trong lúc bcrypt chạy: admin đặt lại mật khẩu/vô hiệu hóa, hoặc lượt sai khác vừa khóa tài khoản. Từ chối, không ghi đè gì.
                audit.log(AuditAction.LOGIN_FAILED, "USER", user.id, mapOf("reason" to "CHANGED_DURING_LOGIN"), user.id, user.username)
                return@execute null
            }
            audit.log(AuditAction.LOGIN_SUCCESS, "USER", user.id, actorId = user.id, actorUsername = user.username)
            // Đọc lại dòng mới nhất để cấp token (vai trò/cờ đổi mật khẩu có thể vừa đổi), không dùng entity đọc trước bcrypt
            tokens.issue(users.findById(user.id!!).orElseThrow { badCredentials() })
        }
        return issued ?: throw badCredentials()
    }

    // Cộng bộ đếm bằng UPDATE nguyên tử trong DB, KHÔNG đọc-sửa-ghi trên entity: nhiều lượt sai đến cùng lúc (bcrypt mất cả
    // phần tư giây nên cửa sổ race rất rộng) từng cùng đọc 0 rồi cùng ghi 1, tài khoản không bao giờ bị khóa (R4).
    // Ghi audit chung transaction/connection với việc cộng bộ đếm (AuditService.log), không xin connection thứ hai (R1).
    // Dùng chung cho đăng nhập sai (failureAction = LOGIN_FAILED) và đổi mật khẩu với mật khẩu hiện tại sai (PASSWORD_CHANGE_FAILED, X2): hai đường dùng CHUNG bộ đếm
    // và ngưỡng khóa, nên kẻ có access token bị lộ không đoán được mật khẩu hiện tại qua endpoint đổi mật khẩu mà không bị khóa và không để lại dấu vết.
    // Mỗi lượt sai đúng một dòng audit (lượt chạm ngưỡng ghi ACCOUNT_LOCKED thay cho dòng "sai").
    private fun recordFailedPassword(user: User, now: Instant, failureAction: AuditAction = AuditAction.LOGIN_FAILED) {
        shortTx.executeWithoutResult {
            val attempts = users.incrementFailedAttempts(user.id!!, now)
            if (attempts == null) {
                // Một lượt sai khác vừa khóa tài khoản trong lúc lượt này đang chạy bcrypt
                audit.log(failureAction, "USER", user.id, mapOf("reason" to "LOCKED"), user.id, user.username)
            } else if (attempts >= props.security.maxFailedLogins) {
                val until = now.plus(props.security.lockDuration)
                if (users.lockIfThresholdReached(user.id!!, props.security.maxFailedLogins, now, until) != null) {
                    audit.log(AuditAction.ACCOUNT_LOCKED, "USER", user.id, mapOf("until" to until.toString()), user.id, user.username)
                } else {
                    audit.log(failureAction, "USER", user.id, mapOf("reason" to "LOCKED"), user.id, user.username)
                }
            } else {
                audit.log(failureAction, "USER", user.id, mapOf("reason" to "BAD_PASSWORD", "attempts" to attempts), user.id, user.username)
            }
        }
    }

    // Nhãn ghi vào audit thay cho tên đăng nhập không tồn tại: "unknown:" + 16 ký tự hex đầu của HMAC (64 bit, đủ để đối chiếu)
    private fun unknownUserLabel(normalizedUsername: String) =
        "unknown:" + crypto.blindIndex("login-audit:$normalizedUsername").take(16)

    fun refresh(refreshToken: String): TokenResponse = tokens.refresh(refreshToken)

    fun logout(refreshToken: String) = tokens.revoke(refreshToken)

    @Transactional
    fun register(req: RegisterRequest): UserResponse {
        if (!props.security.allowSelfRegister) {
            throw ApiException.forbidden("REGISTRATION_DISABLED", "Hệ thống không cho phép tự đăng ký, hãy liên hệ quản trị viên")
        }
        if (users.existsByUsername(req.username)) throw ApiException.conflict("USERNAME_TAKEN", "Tên đăng nhập đã tồn tại")
        val studentCode = req.studentCode.trim().uppercase() // không phân biệt hoa/thường
        if (users.existsByStudentCode(studentCode)) throw ApiException.conflict("STUDENT_CODE_TAKEN", "Mã sinh viên đã tồn tại")
        PasswordPolicy.validate(req.password, req.username)

        val user = try {
            users.saveAndFlush(
            User(
                username = req.username,
                passwordHash = passwordEncoder.encode(req.password)!!,
                role = Role.STUDENT,
                fullName = req.fullName.trim(),
                studentCode = studentCode,
            ).apply { createdAt = clock.instant() }
            )
        } catch (e: DataIntegrityViolationException) {
            if (Constraints.isStudentCode(e)) throw ApiException.conflict("STUDENT_CODE_TAKEN", "Mã sinh viên đã tồn tại")
            throw e
        }
        audit.log(AuditAction.USER_CREATED, "USER", user.id, mapOf("selfRegistered" to true), user.id, user.username)
        return UserResponse.from(user)
    }

    // Đổi mật khẩu xong: thu hồi mọi refresh token cũ (đăng xuất các máy khác), cấp cặp token mới.
    // KHÔNG @Transactional cho cả hàm (T4, giống login): hai lần bcrypt (kiểm mật khẩu cũ, băm mật khẩu mới, mỗi lần cả phần tư giây) chạy NGOÀI transaction nên không
    // giữ connection DB. Hệ quả: giữa lúc đọc user và lúc ghi, admin có thể vừa đặt lại mật khẩu hoặc vô hiệu hóa tài khoản. Câu ghi là UPDATE có điều kiện
    // "đúng phiên bản đã đọc và còn enabled" (UserRepository.changePasswordIfUnchanged), không ghi đè cả dòng từ entity cũ: thao tác của admin thắng, người dùng nhận 409
    // UPDATE_CONFLICT và KHÔNG được cấp token mới.
    fun changePassword(authUser: AuthUser, req: ChangePasswordRequest): TokenResponse {
        val user = users.findById(authUser.id).orElseThrow { ApiException.notFound("Không tìm thấy người dùng") }
        val now = clock.instant()
        if (user.lockedUntil?.isAfter(now) == true) {
            // Đang bị khóa vì nhập sai nhiều lần (X2): không thử mật khẩu nữa (đoán đúng lúc này cũng vô ích, và token lộ không được dùng để tiếp tục dò), không gia hạn khóa.
            // Người gọi đã xác thực bằng token nên báo rõ khóa không lộ thông tin gì thêm (khác đăng nhập).
            passwordEncoder.matches(req.currentPassword, dummyHash)
            shortTx.executeWithoutResult {
                audit.log(AuditAction.PASSWORD_CHANGE_FAILED, "USER", user.id, mapOf("reason" to "LOCKED"), user.id, user.username)
            }
            throw ApiException.forbidden("ACCOUNT_LOCKED", "Tài khoản đang tạm khóa do nhập sai mật khẩu nhiều lần, hãy thử lại sau")
        }
        if (!passwordEncoder.matches(req.currentPassword, user.passwordHash)) {
            // Transaction ngắn (đã ngoài bcrypt) ghi bộ đếm + khóa + audit TRƯỚC khi ném lỗi, như recordFailedPassword của đăng nhập
            recordFailedPassword(user, now, AuditAction.PASSWORD_CHANGE_FAILED)
            throw ApiException.badRequest("WRONG_PASSWORD", "Mật khẩu hiện tại không đúng")
        }
        // Mật khẩu tạm đã hết hạn thì không dùng được nữa, kể cả để đổi mật khẩu (kiểm SAU khi mật khẩu hiện tại đúng: người không biết mật khẩu chỉ nhận WRONG_PASSWORD, và
        // không cộng bộ đếm sai). Phải nhờ admin cấp lại.
        if (user.tempPasswordExpired(now)) {
            shortTx.executeWithoutResult {
                audit.log(AuditAction.PASSWORD_CHANGE_FAILED, "USER", user.id, mapOf("reason" to "TEMP_PASSWORD_EXPIRED"), user.id, user.username)
            }
            throw tempPasswordExpired()
        }
        if (req.currentPassword == req.newPassword) {
            throw ApiException.badRequest("SAME_PASSWORD", "Mật khẩu mới phải khác mật khẩu hiện tại")
        }
        PasswordPolicy.validate(req.newPassword, user.username)
        val newHash = passwordEncoder.encode(req.newPassword)!!

        return shortTx.execute {
            if (users.changePasswordIfUnchanged(user.id!!, user.version, newHash, clock.instant()) == null) {
                // N1: tài khoản bị khóa trong lúc lượt này chạy bcrypt (lượt sai đồng thời chạm ngưỡng) → 403 như nhánh khóa ở trên; còn lại là xung đột
                if (users.findById(user.id!!).map { it.lockedUntil?.isAfter(clock.instant()) == true }.orElse(false)) {
                    throw ApiException.forbidden("ACCOUNT_LOCKED", "Tài khoản đang tạm khóa do nhập sai mật khẩu nhiều lần, hãy thử lại sau")
                }
                throw ApiException.conflict(GlobalExceptionHandler.UPDATE_CONFLICT_CODE, GlobalExceptionHandler.UPDATE_CONFLICT_MESSAGE)
            }
            tokens.revokeAll(user.id!!)
            audit.log(AuditAction.PASSWORD_CHANGED, "USER", user.id)
            // Đọc lại dòng vừa ghi để cấp token (cờ đổi mật khẩu đã tắt), không dùng entity đọc trước bcrypt
            tokens.issue(users.findById(user.id!!).orElseThrow { ApiException.notFound("Không tìm thấy người dùng") })
        }!!
    }

    private fun tempPasswordExpired() = ApiException.unauthorized(
        "TEMP_PASSWORD_EXPIRED",
        "Mật khẩu tạm đã hết hạn, hãy liên hệ quản trị viên để được cấp lại",
    )

    // Một thông báo chung cho mọi trường hợp: không cho biết tài khoản có tồn tại hay đang bị khóa
    private fun badCredentials() = ApiException.unauthorized(
        "BAD_CREDENTIALS",
        "Tên đăng nhập hoặc mật khẩu không đúng, hoặc tài khoản đang tạm khóa",
    )
}
