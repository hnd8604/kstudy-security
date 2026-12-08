package vn.edu.actvn.kstudy.api.attendance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.audit.AuditService
import vn.edu.actvn.kstudy.api.classroom.ClassMember
import vn.edu.actvn.kstudy.api.classroom.ClassMemberRepository
import vn.edu.actvn.kstudy.api.classroom.CourseClass
import vn.edu.actvn.kstudy.api.classroom.CourseClassRepository
import vn.edu.actvn.kstudy.api.user.Role
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// R8: SessionService.open() đóng phiên cũ đã hết hạn mà trước đây không khóa dòng phiên, trong khi SessionAutoCloser.closeExpired() cũng
// đóng chính phiên đó (có khóa). Hai bên cùng ghi bản ghi ABSENT cho mỗi sinh viên rồi va nhau (deadlock / vi phạm UNIQUE).
// Nay open() khóa dòng và nạp lại trạng thái: ai đến sau thấy phiên đã đóng và bỏ qua. Bất biến mỗi vòng: mở phiên mới luôn 201,
// phiên cũ đóng đúng MỘT lần (một audit SESSION_CLOSED, mỗi sinh viên đúng một bản ghi ABSENT).
class SessionOpenRaceTest : IntegrationTest() {
    @Autowired lateinit var sessionService: SessionService
    @Autowired lateinit var classes: CourseClassRepository
    @Autowired lateinit var members: ClassMemberRepository
    @Autowired lateinit var auditService: AuditService

    private val body = mapOf("durationMinutes" to 15, "lateAfterMinutes" to 10, "requireLocation" to false, "radiusMeters" to 100)

    @Test
    fun `mo phien moi dong thoi voi tu dong dong phien het han - phien cu dong dung mot lan, khong 500`() {
        val gv = createUser("gv01", Role.TEACHER)
        val students = (1..6).map { createUser("sv0$it", Role.STUDENT, "RC$it") }

        repeat(ROUNDS) { round ->
            val classId = classes.save(CourseClass("RC18-$round", "2026-2027", "301", gv.id!!, clock.instant(), schedule = ALL_WEEK_SCHEDULE)).id!!
            members.saveAll(students.map { ClassMember(classId, it.id!!) })
            val oldSession = json<Int>(post("/api/classes/$classId/sessions", body, login("gv01")).andExpect(status().isCreated), "$.id").toLong()
            clock.advance(Duration.ofMinutes(20)) // phiên cũ hết hạn nhưng chưa ai đóng
            val token = login("gv01") // token cũ đã hết hạn theo đồng hồ test

            val pool = Executors.newFixedThreadPool(2)
            val newSessionStatus: Int
            try {
                val go = CountDownLatch(1)
                val closer = pool.submit(Callable { go.await(); sessionService.closeExpired() })
                val opener = pool.submit(Callable { go.await(); post("/api/classes/$classId/sessions", body, token).andReturn().response.status })
                go.countDown()
                closer.get(60, TimeUnit.SECONDS)
                newSessionStatus = opener.get(60, TimeUnit.SECONDS)
            } finally {
                pool.shutdownNow()
            }

            assertThat(newSessionStatus).describedAs("vòng $round: mở phiên mới").isEqualTo(201)
            assertThat(jdbc.queryForObject("SELECT closed_at IS NOT NULL FROM attendance_sessions WHERE id = ?", Boolean::class.java, oldSession)).isTrue()
            assertThat(count("SELECT count(*) FROM attendance_records WHERE session_id = ? AND status = 'ABSENT'", oldSession))
                .describedAs("vòng $round: mỗi sinh viên đúng một bản ghi ABSENT").isEqualTo(students.size.toLong())
            assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'SESSION_CLOSED' AND target_id = ?", oldSession))
                .describedAs("vòng $round: phiên cũ đóng đúng một lần").isEqualTo(1)
            assertThat(count("SELECT count(*) FROM attendance_sessions WHERE class_id = ? AND closed_at IS NULL", classId)).isEqualTo(1)
        }
        assertThat(auditService.verifyChain().valid).isTrue()
    }

    private fun count(sql: String, vararg args: Any) = jdbc.queryForObject(sql, Long::class.java, *args)!!

    private companion object {
        const val ROUNDS = 12
    }
}
