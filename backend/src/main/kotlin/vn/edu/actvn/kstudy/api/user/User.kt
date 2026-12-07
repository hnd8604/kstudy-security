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
import vn.edu.actvn.kstudy.api.crypto.EncryptedLocalDateConverter
import vn.edu.actvn.kstudy.api.crypto.EncryptedStringConverter
import java.time.Instant
import java.time.LocalDate

enum class Role { ADMIN, TEACHER, STUDENT }

enum class Gender { MALE, FEMALE, OTHER }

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

    // Hồ sơ mở rộng (V8). Ngày sinh và địa chỉ là dữ liệu cá nhân nên mã hóa AES-256-GCM qua converter; các trường học vụ chỉ admin sửa (user tự sửa qua PUT /api/me chỉ gồm giới tính, ngày sinh, địa chỉ)
    @Enumerated(EnumType.STRING)
    @Column(name = "gender")
    var gender: Gender? = null

    @Convert(converter = EncryptedLocalDateConverter::class)
    @Column(name = "date_of_birth_enc")
    var dateOfBirth: LocalDate? = null

    @Convert(converter = EncryptedStringConverter::class)
    @Column(name = "address_enc")
    var address: String? = null

    @Column(name = "major")
    var major: String? = null

    @Column(name = "class_name")
    var className: String? = null

    @Column(name = "department")
    var department: String? = null

    @Column(name = "degree")
    var degree: String? = null

    @Column(name = "subject")
    var subject: String? = null

    @Column(name = "must_change_password", nullable = false)
    var mustChangePassword: Boolean = false

    // V9: hạn dùng của mật khẩu tạm do server sinh (null = không hết hạn). CHỈ ĐỌC từ entity về sau (updatable = false): UPDATE trong UserRepository (đổi/đặt lại mật khẩu)
    // là nơi duy nhất đổi nó sau khi tạo, entity cũ ghi lại không bao giờ đè hạn mới.
    @Column(name = "temp_password_expires_at", updatable = false)
    var tempPasswordExpiresAt: Instant? = null

    // Mật khẩu tạm còn chờ đổi mà đã quá hạn. Hạn đúng bằng `now` cũng tính là hết hạn.
    fun tempPasswordExpired(now: Instant): Boolean = mustChangePassword && tempPasswordExpiresAt?.let { !it.isAfter(now) } == true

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

    // Số thế hệ của access token (V6/V7), CHỈ ĐỌC từ entity: cột do UPDATE trong UserRepository (đổi mật khẩu, đặt lại mật khẩu, bật/tắt) và trigger (đổi vai trò)
    // tăng, không bao giờ ghi từ entity nên sửa hồ sơ không làm nó đổi. TokenService ghi giá trị này vào claim "tv".
    @Column(name = "token_version", nullable = false, insertable = false, updatable = false)
    var tokenVersion: Long = 0
}
