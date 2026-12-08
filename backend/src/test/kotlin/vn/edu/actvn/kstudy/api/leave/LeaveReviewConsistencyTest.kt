package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpStatus
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.common.ApiException
import vn.edu.actvn.kstudy.api.security.AuthUser
import vn.edu.actvn.kstudy.api.user.Role

class LeaveReviewConsistencyTest : LeaveAttackTestBase() {
    @Autowired lateinit var service: LeaveRequestService

    // Phòng thủ nhiều lớp: gọi THẲNG service (bỏ qua @PreAuthorize của controller) với người không phải giảng viên
    @Test
    fun `service tu kiem tra vai tro TEACHER, admin va sinh vien khong duyet duoc du vuot qua controller`() {
        val sessionId = openSession()
        val id = createRequest(student, session(sessionId))
        val adminId = jdbc.queryForObject("SELECT id FROM users WHERE username = 'admin'", Long::class.java)!!
        val auditBefore = auditActions()

        val attackers = listOf(AuthUser(adminId, "admin", Role.ADMIN), AuthUser(studentId, "sv01", Role.STUDENT), AuthUser(classmateId, "sv02", Role.STUDENT))
        for (who in attackers) {
            assertThatThrownBy { service.approve(id, null, who) }
                .describedAs("approve bởi ${who.role}").isInstanceOfSatisfying(ApiException::class.java) {
                    assertThat(it.status).isEqualTo(HttpStatus.FORBIDDEN)
                    assertThat(it.code).isEqualTo("FORBIDDEN")
                }
            assertThatThrownBy { service.reject(id, "không", who) }
                .describedAs("reject bởi ${who.role}").isInstanceOfSatisfying(ApiException::class.java) { assertThat(it.status).isEqualTo(HttpStatus.FORBIDDEN) }
        }
        assertThat(requestStatus(id)).isEqualTo("PENDING")
        assertThat(attendanceStatus(sessionId, studentId)).isNull()
        assertThat(auditActions()).isEqualTo(auditBefore)

        // Giảng viên đúng lớp vẫn duyệt được qua service; giảng viên lớp khác vẫn nhận 404
        assertThatThrownBy { service.approve(id, null, AuthUser(otherTeacherId, "gv02", Role.TEACHER)) }
            .isInstanceOfSatisfying(ApiException::class.java) { assertThat(it.status).isEqualTo(HttpStatus.NOT_FOUND) }
        assertThat(service.approve(id, null, AuthUser(teacherId, "gv01", Role.TEACHER)).status).isEqualTo(LeaveStatus.APPROVED)
    }

    // L5: duyệt đơn (đổi điểm danh thành EXCUSED) và giảng viên sửa tay cùng lúc trên MỘT bản ghi điểm danh.
    // Nhờ khóa dòng (PESSIMISTIC_WRITE) các thao tác chạy lần lượt: giá trị "from" của thao tác sau đúng bằng "to" của thao tác
    // trước, và trạng thái cuối cùng trong DB khớp dòng audit cuối. Không có khóa thì nhiều thao tác cùng đọc ABSENT (mất cập nhật).
    // 1 lần duyệt + 3 lần sửa tay xuất phát cùng lúc (CountDownLatch), lặp nhiều vòng: thiếu khóa thì gần như chắc chắn có vòng bị lệch.
    @Test
    fun `duyet don va sua tay cung luc tren mot ban ghi diem danh thi audit lien mach va khong mat cap nhat`() {
        repeat(ROUNDS) { round ->
            val sessionId = openSession()
            val id = createRequest(student, session(sessionId))
            post("/api/sessions/$sessionId/close", token = teacher).andExpect(status().isOk) // sv01 thành ABSENT
            assertThat(attendanceStatus(sessionId, studentId)).isEqualTo("ABSENT")

            fun edit(status: String) = { put("/api/sessions/$sessionId/records/$studentId", mapOf("status" to status, "reason" to "Giảng viên sửa tay $status"), teacher).reply() }
            val replies = runConcurrently(
                listOf({ post("/api/leave-requests/$id/approve", token = teacher).reply() }, edit("LATE"), edit("PRESENT"), edit("ABSENT"))
            )
            assertThat(replies.map { it.status }).describedAs("vòng $round: $replies").containsOnly(200)

            val edits = jdbc.queryForList(
                "SELECT details FROM audit_logs WHERE action = 'ATTENDANCE_EDITED' AND details::jsonb ->> 'sessionId' = ? ORDER BY id",
                String::class.java, sessionId.toString(),
            ).map { mapper.readTree(it) }
            assertThat(edits).describedAs("vòng $round: mỗi thao tác một dòng audit").hasSize(4)
            assertThat(edits[0]["from"].asString()).describedAs("vòng $round: bản đầu đọc ABSENT").isEqualTo("ABSENT")
            for (i in 1 until edits.size) {
                assertThat(edits[i]["from"].asString()).describedAs("vòng $round: bản $i phải đọc kết quả của bản ${i - 1}").isEqualTo(edits[i - 1]["to"].asString())
            }
            assertThat(attendanceStatus(sessionId, studentId)).describedAs("vòng $round: trạng thái cuối khớp audit").isEqualTo(edits.last()["to"].asString())
            assertThat(requestStatus(id)).isEqualTo("APPROVED")
            assertThat(count("SELECT count(*) FROM attendance_records WHERE session_id = ? AND student_id = ?", sessionId, studentId)).isEqualTo(1)
        }
        assertThat(auditService.verifyChain().valid).isTrue()
    }

    // Chưa có bản ghi điểm danh (phiên còn mở, sinh viên chưa điểm danh): không có dòng nào để khóa, hai thao tác cùng TẠO bản ghi.
    // UNIQUE (session_id, student_id) là chốt chặn: bên thua phải thấy lỗi 409 (rollback gọn), không bao giờ 500, không để hai bản ghi,
    // và audit không có dòng nào của bên thua (cùng transaction với việc ghi).
    @Test
    fun `duyet don va sua tay cung luc khi CHUA co ban ghi diem danh thi khong 500, mot ban ghi, audit khop trang thai cuoi`() {
        repeat(ROUNDS) { round ->
            val sessionId = openSession()
            val id = createRequest(student, session(sessionId))
            assertThat(attendanceStatus(sessionId, studentId)).describedAs("vòng $round: chưa có bản ghi").isNull()

            val replies = runConcurrently(
                listOf(
                    { post("/api/leave-requests/$id/approve", token = teacher).reply() },
                    { put("/api/sessions/$sessionId/records/$studentId", mapOf("status" to "LATE", "reason" to "Giảng viên sửa tay"), teacher).reply() },
                )
            )
            assertThat(replies.map { it.status }).describedAs("vòng $round: $replies").allSatisfy { assertThat(it).isIn(200, 409) }
            assertThat(replies.count { it.status == 200 }).describedAs("vòng $round: ít nhất một bên thắng: $replies").isGreaterThanOrEqualTo(1)

            assertThat(count("SELECT count(*) FROM attendance_records WHERE session_id = ? AND student_id = ?", sessionId, studentId)).isEqualTo(1)
            val edits = jdbc.queryForList(
                "SELECT details FROM audit_logs WHERE action = 'ATTENDANCE_EDITED' AND details::jsonb ->> 'sessionId' = ? ORDER BY id",
                String::class.java, sessionId.toString(),
            ).map { mapper.readTree(it) }
            assertThat(edits).describedAs("vòng $round: số dòng audit = số bên thắng").hasSize(replies.count { it.status == 200 })
            assertThat(edits[0]["from"].isNull).describedAs("vòng $round: bản đầu chưa có giá trị cũ").isTrue()
            for (i in 1 until edits.size) assertThat(edits[i]["from"].asString()).isEqualTo(edits[i - 1]["to"].asString())
            assertThat(attendanceStatus(sessionId, studentId)).describedAs("vòng $round").isEqualTo(edits.last()["to"].asString())
            // Đơn chỉ APPROVED nếu bên duyệt thắng; bên duyệt thua (409) thì đơn vẫn chờ, không "nửa duyệt"
            val approveWon = replies[0].status == 200
            assertThat(requestStatus(id)).isEqualTo(if (approveWon) "APPROVED" else "PENDING")
        }
        assertThat(auditService.verifyChain().valid).isTrue()
    }

    private companion object {
        const val ROUNDS = 12
    }
}
