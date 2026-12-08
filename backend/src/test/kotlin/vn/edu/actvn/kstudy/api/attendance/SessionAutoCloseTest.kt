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

// L5: closeExpired đóng từng phiên trong transaction RIÊNG
class SessionAutoCloseTest : IntegrationTest() {
    @Autowired lateinit var sessionService: SessionService
    @Autowired lateinit var classes: CourseClassRepository
    @Autowired lateinit var members: ClassMemberRepository
    @Autowired lateinit var auditService: AuditService

    private fun openSession(classId: Long, token: String): Long {
        val body = mapOf("durationMinutes" to 15, "lateAfterMinutes" to 10, "requireLocation" to false, "radiusMeters" to 100)
        return json<Int>(post("/api/classes/$classId/sessions", body, token).andExpect(status().isCreated), "$.id").toLong()
    }

    private fun isClosed(sessionId: Long) =
        jdbc.queryForObject("SELECT closed_at IS NOT NULL FROM attendance_sessions WHERE id = ?", Boolean::class.java, sessionId)!!

    private fun absentCount(sessionId: Long) =
        jdbc.queryForObject("SELECT count(*) FROM attendance_records WHERE session_id = ? AND status = 'ABSENT'", Long::class.java, sessionId)!!

    @Test
    fun `mot phien loi khi tu dong dong khong lam hong cac phien con lai, phien loi duoc thu lai o lan sau`() {
        val gv1 = createUser("gv01", Role.TEACHER)
        val gv2 = createUser("gv02", Role.TEACHER)
        val sv1 = createUser("sv01", Role.STUDENT, "AT1")
        val sv2 = createUser("sv02", Role.STUDENT, "AT2")
        val classA = classes.save(CourseClass("AT18A", "2026-2027", "301", gv1.id!!, clock.instant(), schedule = ALL_WEEK_SCHEDULE)).id!!
        val classB = classes.save(CourseClass("AT18B", "2026-2027", "302", gv2.id!!, clock.instant(), schedule = ALL_WEEK_SCHEDULE)).id!!
        members.saveAll(listOf(ClassMember(classA, sv1.id!!), ClassMember(classB, sv2.id!!)))
        val sessionA = openSession(classA, login("gv01"))
        val sessionB = openSession(classB, login("gv02"))
        clock.advance(Duration.ofMinutes(20)) // cả hai phiên đã hết hạn nhưng chưa ai đóng

        // Làm riêng phiên A lỗi khi đóng: chèn bản ghi ABSENT cho phiên A vi phạm ràng buộc CHECK
        jdbc.execute("ALTER TABLE attendance_records ADD CONSTRAINT tmp_fail_session CHECK (session_id <> $sessionA) NOT VALID")
        try {
            assertThat(sessionService.closeExpired()).describedAs("chỉ phiên B đóng được").isEqualTo(1)
            assertThat(isClosed(sessionB)).isTrue()
            assertThat(absentCount(sessionB)).isEqualTo(1)
            assertThat(isClosed(sessionA)).describedAs("phiên A rollback hoàn toàn").isFalse()
            assertThat(absentCount(sessionA)).isZero()
        } finally {
            jdbc.execute("ALTER TABLE attendance_records DROP CONSTRAINT tmp_fail_session")
        }

        // Hết lỗi: lần chạy sau đóng nốt phiên A; phiên B không bị đóng lại
        assertThat(sessionService.closeExpired()).isEqualTo(1)
        assertThat(isClosed(sessionA)).isTrue()
        assertThat(absentCount(sessionA)).isEqualTo(1)
        assertThat(sessionService.closeExpired()).isZero()
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE action = 'SESSION_CLOSED'", Long::class.java)).isEqualTo(2)
        assertThat(auditService.verifyChain().valid).isTrue()
    }
}
