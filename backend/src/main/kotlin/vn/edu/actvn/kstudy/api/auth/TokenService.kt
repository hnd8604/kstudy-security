package vn.edu.actvn.kstudy.api.auth

import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import vn.edu.actvn.kstudy.api.audit.AuditAction
import vn.edu.actvn.kstudy.api.audit.AuditService
import vn.edu.actvn.kstudy.api.auth.dto.TokenResponse
import vn.edu.actvn.kstudy.api.common.ApiException
import vn.edu.actvn.kstudy.api.config.AppProperties
import vn.edu.actvn.kstudy.api.crypto.Hashing
import vn.edu.actvn.kstudy.api.crypto.Randoms
import vn.edu.actvn.kstudy.api.security.PasswordChangeRequiredFilter
import vn.edu.actvn.kstudy.api.security.TokenRevocationService
import vn.edu.actvn.kstudy.api.user.User
import vn.edu.actvn.kstudy.api.user.UserRepository
import vn.edu.actvn.kstudy.api.user.dto.UserResponse
import java.time.Clock
import java.time.Instant
import java.util.UUID

// Hai loại token:
//  - Access token: JWT ký HS256, sống 15 phút. Chữ ký + hạn không cần database, nhưng mỗi request còn so claim "tv" với users.token_version (V7, TokenRevocationService)
//    nên token bị thu hồi ngay khi tài khoản bị vô hiệu hóa/đổi mật khẩu/đổi vai trò.
//  - Refresh token: chuỗi ngẫu nhiên 256 bit, sống 14 ngày, database chỉ lưu SHA-256 của nó.
//    Mỗi lần dùng sẽ bị thu hồi và đổi sang token mới (rotation).
@Service
class TokenService(
    private val jwtEncoder: JwtEncoder,
    private val refreshTokens: RefreshTokenRepository,
    private val users: UserRepository,
    private val audit: AuditService,
    private val props: AppProperties,
    private val clock: Clock,
) {
    @Transactional
    fun issue(user: User): TokenResponse {
        val now = clock.instant()
        val claims = JwtClaimsSet.builder()
            .issuer(props.jwt.issuer)
            .subject(user.id.toString())
            .issuedAt(now)
            .expiresAt(now.plus(props.jwt.accessTtl))
            .id(UUID.randomUUID().toString())
            .claim("role", user.role.name)
            .claim("usr", user.username)
            .claim(PasswordChangeRequiredFilter.CLAIM, user.mustChangePassword)
            // V7: thế hệ token; lệch users.token_version (đổi mật khẩu, vô hiệu hóa...) thì token bị từ chối ngay, xem TokenRevocationService
            .claim(TokenRevocationService.CLAIM, user.tokenVersion)
            .build()
        val header = JwsHeader.with(MacAlgorithm.HS256).build()
        val accessToken = jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).tokenValue

        val refreshToken = Randoms.tokenBase64Url()
        refreshTokens.save(RefreshToken(user.id!!, Hashing.sha256Hex(refreshToken), now.plus(props.jwt.refreshTtl), now))

        return TokenResponse(accessToken, refreshToken, "Bearer", props.jwt.accessTtl.seconds, UserResponse.from(user))
    }

    // noRollbackFor: khi phát hiện token bị dùng lại, việc thu hồi + ghi log phải được lưu dù vẫn trả lỗi
    @Transactional(noRollbackFor = [ApiException::class])
    fun refresh(rawToken: String): TokenResponse {
        val now = clock.instant()
        val token = refreshTokens.findByTokenHash(Hashing.sha256Hex(rawToken)) ?: throw invalidToken()

        if (token.revokedAt != null) throw reused(token, now)
        if (!token.expiresAt.isAfter(now)) throw invalidToken()

        val user = users.findById(token.userId).orElse(null)
        if (user == null || !user.enabled) throw invalidToken()
        // Tài khoản còn chờ đổi mật khẩu tạm mà hạn đã qua: không gia hạn phiên. Thu hồi đúng refresh token này (noRollbackFor giữ lại việc thu hồi), buộc đăng nhập lại
        // (khi đó đăng nhập báo TEMP_PASSWORD_EXPIRED nếu mật khẩu tạm còn đúng).
        if (user.tempPasswordExpired(now)) {
            refreshTokens.revokeIfActive(token.id!!, now)
            audit.log(AuditAction.REFRESH_DENIED, "USER", user.id, mapOf("reason" to "TEMP_PASSWORD_EXPIRED"), user.id, user.username)
            throw invalidToken()
        }

        // Xoay vòng NGUYÊN TỬ (S10): UPDATE ... WHERE revoked_at IS NULL. Hai request song song cùng một token: Postgres cho một request chạy
        // trước, request kia chờ khóa dòng rồi thấy revoked_at đã có và nhận 0 dòng. Chỉ MỘT request được cấp cặp token mới.
        // Request thua bị coi như dùng lại token đã thu hồi (không phân biệt được với kẻ trộm phát lại): thu hồi mọi phiên của người dùng,
        // buộc đăng nhập lại. Không ghi token.revokedAt trên entity: ghi entity là đọc-rồi-ghi, chính là chỗ hở này.
        if (refreshTokens.revokeIfActive(token.id!!, now) == 0) throw reused(token, now)
        return issue(user)
    }

    // Token đã thu hồi mà vẫn có người dùng: hoặc kẻ trộm, hoặc chủ tài khoản đang dùng token bị trộm.
    // Không biết ai là ai nên thu hồi tất cả, buộc đăng nhập lại.
    private fun reused(token: RefreshToken, now: Instant): ApiException {
        refreshTokens.revokeAllForUser(token.userId, now)
        audit.log(AuditAction.REFRESH_TOKEN_REUSED, "USER", token.userId, actorId = token.userId, actorUsername = null)
        return invalidToken()
    }

    // Một UPDATE ... WHERE revoked_at IS NULL (T12), không đọc entity rồi ghi lại: token không tồn tại hoặc đã thu hồi thì không làm gì (logout luôn thành công)
    @Transactional
    fun revoke(rawToken: String) {
        refreshTokens.revokeByHashIfActive(Hashing.sha256Hex(rawToken), clock.instant())
    }

    @Transactional
    fun revokeAll(userId: Long) {
        refreshTokens.revokeAllForUser(userId, clock.instant())
    }

    private fun invalidToken() =
        ApiException.unauthorized("INVALID_REFRESH_TOKEN", "Phiên đăng nhập đã hết hạn, vui lòng đăng nhập lại")
}
