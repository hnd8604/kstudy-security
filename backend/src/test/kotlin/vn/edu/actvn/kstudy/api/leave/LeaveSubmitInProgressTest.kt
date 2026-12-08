package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.sql.Connection
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

// R7: khóa theo sinh viên khi gửi đơn dùng pg_try_advisory_xact_lock: nếu khóa đang bận (lượt gửi trước của CHÍNH sinh viên đó chưa xong)
// thì 409 LEAVE_SUBMIT_IN_PROGRESS NGAY, không xếp hàng giữ connection DB. Giữ khóa bằng một connection riêng trong test để xác định được
// (không phụ thuộc tốc độ máy). Khóa khác sinh viên không ảnh hưởng nhau.
class LeaveSubmitInProgressTest : LeaveAttackTestBase() {

    // Cùng công thức khóa với LeaveRequestService.lockStudent (vùng tên 4_173_002)
    private fun holdLock(studentId: Long): Connection {
        val conn = jdbc.dataSource!!.connection
        conn.autoCommit = false
        conn.prepareStatement("SELECT pg_advisory_xact_lock(?, ?)").use {
            it.setInt(1, 4_173_002)
            it.setInt(2, (studentId xor (studentId ushr 32)).toInt())
            it.execute()
        }
        return conn
    }

    @Test
    fun `khoa cua sinh vien dang ban thi gui don bi 409 LEAVE_SUBMIT_IN_PROGRESS ngay, sinh vien khac va sau khi nha khoa van gui duoc`() {
        val day = mapOf("reason" to reason, "leaveDate" to java.time.LocalDate.now(clock).plusDays(2).toString())
        val held = holdLock(studentId)
        val pool = Executors.newSingleThreadExecutor()
        try {
            // Gửi đơn ở thread riêng với hạn chờ: nếu code chính quay về khóa CHỜ (pg_advisory_xact_lock) thì request sẽ treo vì
            // khóa do chính test giữ, và test phải ĐỎ trong vài giây chứ không được treo vĩnh viễn.
            val started = System.nanoTime()
            val future = pool.submit<Reply> { submit(classId, day, student).reply() }
            val reply = try {
                future.get(8, TimeUnit.SECONDS)
            } catch (e: TimeoutException) {
                held.rollback() // nhả khóa để request treo kia kết thúc, rồi mới báo lỗi
                future.get(60, TimeUnit.SECONDS)
                fail<Reply>("Gửi đơn bị CHỜ khóa của chính sinh viên thay vì 409 ngay (lockStudent phải dùng pg_try_advisory_xact_lock)")
            }
            assertThat(reply.status).describedAs(reply.toString()).isEqualTo(409)
            assertThat(reply.code).isEqualTo("LEAVE_SUBMIT_IN_PROGRESS")
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).describedAs("không chờ khóa").isLessThan(3000)
            assertThat(count("SELECT count(*) FROM leave_requests")).isZero()
            assertThat(filesOnDisk()).isEmpty()
            assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'LEAVE_REQUESTED'")).isZero()

            // Sinh viên khác (khóa khác) không bị ảnh hưởng
            submit(classId, day, classmate).andExpect(status().isCreated)
        } finally {
            pool.shutdownNow()
            runCatching { held.rollback() }
            held.close()
        }
        // Khóa đã nhả: gửi được bình thường
        submit(classId, day, student, file("a.png", png)).andExpect(status().isCreated)
        assertThat(count("SELECT count(*) FROM leave_requests WHERE student_id = ?", studentId)).isEqualTo(1)
    }
}
