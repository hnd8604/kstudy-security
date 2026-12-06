package vn.edu.actvn.kstudy.api.user

import jakarta.persistence.Column
import jakarta.persistence.Convert
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.Version
import org.hibernate.annotations.DynamicUpdate
import vn.edu.actvn.kstudy.api.crypto.EncryptedStringConverter
import java.time.Instant

enum class Role { ADMIN, TEACHER, STUDENT }

// Entity KHÔNG bao giờ được trả thẳng ra API (sẽ lộ passwordHash, failedAttempts...): luôn chuyển sang DTO
//
// T4: @DynamicUpdate + @Version. Hibernate chỉ ghi các cột thật sự đổi (không còn ghi đè cả dòng bằng giá trị đọc từ trước), và UPDATE kèm
// "WHERE version = <phiên bản đã đọc>": dòng đã bị thao tác khác sửa giữa lúc đọc và lúc ghi thì lượt ghi sau thất bại (OptimisticLockingFailureException,
// GlobalExceptionHandler trả 409 UPDATE_CONFLICT) thay vì đảo ngược việc admin vừa vô hiệu hóa/đặt lại mật khẩu.
@Entity
@DynamicUpdate
@Table(name = "users")
class User(
    @Column(nullable = false, unique = true)
    var username: String,

    @Column(name = "password_hash", nullable = false)
    var passwordHash: String,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var role: Role,

    @Column(name = "full_name", nullable = false)
    var fullName: String,

    @Column(name = "student_code")
    var studentCode: String? = null,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null

    @Convert(converter = EncryptedStringConverter::class)
    @Column(name = "email_enc")
    var email: String? = null

    @Column(name = "email_lookup")
    var emailLookup: String? = null

    @Convert(converter = EncryptedStringConverter::class)
    @Column(name = "phone_enc")
    var phone: String? = null

    @Column(name = "must_change_password", nullable = false)
    var mustChangePassword: Boolean = false

    @Column(name = "failed_attempts", nullable = false)
    var failedAttempts: Int = 0

    @Column(name = "locked_until")
    var lockedUntil: Instant? = null

    @Column(nullable = false)
    var enabled: Boolean = true

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant = Instant.now()

    @Version
    @Column(nullable = false)
    var version: Long = 0
}
