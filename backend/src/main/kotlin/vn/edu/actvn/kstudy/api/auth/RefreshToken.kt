package vn.edu.actvn.kstudy.api.auth

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

@Entity
@Table(name = "refresh_tokens")
class RefreshToken(
    @Column(name = "user_id", nullable = false) val userId: Long,
    @Column(name = "token_hash", nullable = false, unique = true) val tokenHash: String,
    @Column(name = "expires_at", nullable = false) val expiresAt: Instant,
    @Column(name = "created_at", nullable = false) val createdAt: Instant,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null

    @Column(name = "revoked_at")
    var revokedAt: Instant? = null
}

interface RefreshTokenRepository : JpaRepository<RefreshToken, Long> {
    fun findByTokenHash(tokenHash: String): RefreshToken?

    // Thu hồi token CHỈ NẾU nó vẫn còn hiệu lực, bằng một UPDATE nguyên tử: trả 1 nếu lượt này là lượt thu hồi nó, 0 nếu token đã bị thu hồi
    // (kể cả bởi một request khác chạy song song vừa commit). Dùng cái này để xoay vòng token (S10): đọc "chưa thu hồi" rồi ghi sau đó là
    // check-then-act, hai request cùng token cùng thấy "còn hiệu lực" và cùng nhận cặp token mới.
    @Modifying
    @Query("update RefreshToken t set t.revokedAt = :now where t.id = :id and t.revokedAt is null")
    fun revokeIfActive(@Param("id") id: Long, @Param("now") now: Instant): Int

    // Đăng xuất (T12): thu hồi theo mã băm, nguyên tử, CHỈ nếu token còn hiệu lực. Không đọc-rồi-ghi trên entity: logout chạy song song với refresh
    // không ghi đè được trạng thái do refresh vừa đặt. Trả số dòng đã thu hồi (0 nếu không có token đó hoặc đã bị thu hồi).
    @Modifying
    @Query("update RefreshToken t set t.revokedAt = :now where t.tokenHash = :hash and t.revokedAt is null")
    fun revokeByHashIfActive(@Param("hash") hash: String, @Param("now") now: Instant): Int

    @Modifying
    @Query("update RefreshToken t set t.revokedAt = :now where t.userId = :userId and t.revokedAt is null")
    fun revokeAllForUser(@Param("userId") userId: Long, @Param("now") now: Instant): Int
}
