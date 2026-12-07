package vn.edu.actvn.kstudy.api.dev

import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import vn.edu.actvn.kstudy.api.auth.PasswordPolicy
import vn.edu.actvn.kstudy.api.classroom.ClassMember
import vn.edu.actvn.kstudy.api.classroom.ClassMemberRepository
import vn.edu.actvn.kstudy.api.classroom.CourseClass
import vn.edu.actvn.kstudy.api.classroom.CourseClassRepository
import vn.edu.actvn.kstudy.api.config.AppProperties
import vn.edu.actvn.kstudy.api.user.Role
import vn.edu.actvn.kstudy.api.user.User
import vn.edu.actvn.kstudy.api.user.UserRepository
import java.time.Clock
import java.time.LocalDate

// Tạo dữ liệu mẫu khi database còn trống. CHỈ bật khi phát triển/demo (APP_SEED_ENABLED=true).
// Mật khẩu mẫu lấy từ APP_SEED_PASSWORD, không viết cứng trong code.
@Component
@ConditionalOnProperty("app.seed.enabled", havingValue = "true")
class DataSeeder(
    private val users: UserRepository,
    private val classes: CourseClassRepository,
    private val members: ClassMemberRepository,
    private val passwordEncoder: PasswordEncoder,
    private val props: AppProperties,
    private val clock: Clock,
) : ApplicationRunner {
    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional
    override fun run(args: ApplicationArguments) {
        if (users.count() > 0) return
        val password = props.seed.password
        PasswordPolicy.validate(password, "")
        val hash = passwordEncoder.encode(password)!!
        val now = clock.instant()

        fun user(username: String, role: Role, fullName: String, studentCode: String? = null) =
            users.save(User(username, hash, role, fullName, studentCode).apply { createdAt = now })

        user("admin", Role.ADMIN, "Quản trị viên")
        val teacher = user("gv01", Role.TEACHER, "Nguyễn Văn Giảng")
        user("gv02", Role.TEACHER, "Trần Thị Dạy")
        val students = listOf(
            user("sv01", Role.STUDENT, "Lê Văn An", "AT180101"),
            user("sv02", Role.STUDENT, "Phạm Thị Bình", "AT180102"),
            user("sv03", Role.STUDENT, "Hoàng Văn Cường", "AT180103"),
        )
        val courseClass = classes.save(
            CourseClass(
                "AT18A - An toàn ứng dụng di động", "2026-2027", "TA1-301", teacher.id!!, now,
                schedule = "Thứ 2, Thứ 5 (07:30-09:00)", startDate = LocalDate.of(2026, 9, 7), endDate = LocalDate.of(2027, 1, 15),
            )
        )
        members.saveAll(students.map { ClassMember(courseClass.id!!, it.id!!) })

        log.warn("Đã tạo dữ liệu mẫu: admin, gv01, gv02, sv01–sv03 (mật khẩu = APP_SEED_PASSWORD). Không bật trên môi trường thật!")
    }
}
