package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.classroom.ClassMember
import vn.edu.actvn.kstudy.api.user.Role
import java.time.LocalDate

// Tranh chấp đồng thời: khóa dòng (SELECT ... FOR UPDATE) khi duyệt, chỉ mục UNIQUE một phần khi gửi đơn,
// khóa advisory của audit hash chain. Mọi assert là bất biến đúng với MỌI thứ tự xen kẽ, nên không phụ thuộc thời gian.
class LeaveRaceConditionTest : LeaveAttackTestBase() {

    @Test
    fun `nhieu yeu cau duyet va tu choi cung luc cung mot don thi chi mot yeu cau thang, audit khong ghi doi`() {
        var approvedRounds = 0
        repeat(ROUNDS) { round ->
            val sessionId = openSession()
            val id = createRequest(student, session(sessionId))

            val tasks = buildList<() -> Reply> {
                // 6 yêu cầu của đúng giảng viên (3 duyệt, 3 từ chối, mỗi cái một ghi chú riêng) + 2 của giảng viên lớp khác
                repeat(3) { n -> add { post("/api/leave-requests/$id/approve", mapOf("note" to "duyet-$round-$n"), teacher).reply() } }
                repeat(3) { n -> add { post("/api/leave-requests/$id/reject", mapOf("note" to "tuchoi-$round-$n"), teacher).reply() } }
                add { post("/api/leave-requests/$id/approve", token = otherTeacher).reply() }
                add { post("/api/leave-requests/$id/reject", mapOf("note" to "x"), otherTeacher).reply() }
            }
            val replies = runConcurrently(tasks)
            val own = replies.take(6)
            val foreign = replies.drop(6)

            // Giảng viên lớp khác luôn nhận 404, kể cả khi đơn đang bị khóa
            assertThat(foreign.map { it.status }).containsOnly(404)
            // Đúng một người thắng; những người còn lại nhận 409 LEAVE_NOT_PENDING (không có 500, không có hai thắng)
            val winners = own.filter { it.status == 200 }
            assertThat(winners).describedAs("kết quả: $own").hasSize(1)
            assertThat(own.filter { it.status != 200 }).allSatisfy {
                assertThat(it.status).isEqualTo(409)
                assertThat(it.code).isEqualTo("LEAVE_NOT_PENDING")
            }

            val winner = winners.single()
            val finalStatus = JsonPathStatus.of(winner.body)
            assertThat(requestStatus(id)).isEqualTo(finalStatus)
            // Ghi chú trong DB là của người thắng, không bị bên thua ghi đè
            val shown = get("/api/leave-requests/$id", teacher).andExpect(status().isOk).bodyMap()
            assertThat(shown["status"]).isEqualTo(finalStatus)
            assertThat(shown["reviewNote"]).isEqualTo(JsonPathStatus.note(winner.body))
            assertThat(shown["reviewedBy"]).isEqualTo(teacherId.toInt())

            // Audit: đúng một dòng xử lý cho đơn này
            assertThat(
                count("SELECT count(*) FROM audit_logs WHERE target_type = 'LEAVE_REQUEST' AND target_id = ? AND action IN ('LEAVE_APPROVED','LEAVE_REJECTED')", id)
            ).isEqualTo(1)
            // Điểm danh: chỉ đổi khi thắng bằng duyệt, và chỉ một bản ghi
            if (finalStatus == "APPROVED") {
                approvedRounds++
                assertThat(attendanceStatus(sessionId, studentId)).isEqualTo("EXCUSED")
            } else {
                assertThat(attendanceStatus(sessionId, studentId)).isNotEqualTo("EXCUSED")
            }
            assertThat(count("SELECT count(*) FROM attendance_records WHERE session_id = ? AND student_id = ?", sessionId, studentId))
                .isEqualTo(if (finalStatus == "APPROVED") 1 else 0)
        }
        // Tổng kết sau mọi vòng: không dòng audit nào bị ghi đôi, hash chain còn nguyên
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'LEAVE_REQUESTED'")).isEqualTo(ROUNDS.toLong())
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action IN ('LEAVE_APPROVED','LEAVE_REJECTED')")).isEqualTo(ROUNDS.toLong())
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'LEAVE_APPROVED'")).isEqualTo(approvedRounds.toLong())
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'ATTENDANCE_EDITED'")).isEqualTo(approvedRounds.toLong())
        val chain = auditService.verifyChain()
        assertThat(chain.valid).describedAs("hash chain gãy tại dòng ${chain.firstBrokenId}").isTrue()
    }

    @Test
    fun `hai yeu cau duyet cung luc thi chi mot lan doi diem danh, ghi chu khong tron lan`() {
        val sessionId = openSession()
        post("/api/sessions/$sessionId/close", token = teacher).andExpect(status().isOk) // sv01 thành ABSENT
        val id = createRequest(student, session(sessionId))

        val replies = runConcurrently(List(6) { n -> { post("/api/leave-requests/$id/approve", mapOf("note" to "ghi-chu-$n"), teacher).reply() } })

        assertThat(replies.count { it.status == 200 }).describedAs("kết quả: $replies").isEqualTo(1)
        assertThat(replies.filter { it.status != 200 }.map { it.status }).containsOnly(409)
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'ATTENDANCE_EDITED'")).isEqualTo(1)
        // Chỉ một dòng ATTENDANCE_EDITED và giá trị cũ là ABSENT (không phải EXCUSED -> EXCUSED do lần duyệt thứ hai)
        val edited = jdbc.queryForObject("SELECT details FROM audit_logs WHERE action = 'ATTENDANCE_EDITED'", String::class.java)!!
        assertThat(edited).contains("\"from\":\"ABSENT\"", "\"to\":\"EXCUSED\"")
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'LEAVE_APPROVED'")).isEqualTo(1)
        assertThat(attendanceStatus(sessionId, studentId)).isEqualTo("EXCUSED")
    }

    @Test
    fun `nhieu yeu cau gui don cung luc cho cung mot phien chi tao mot don cho duyet`() {
        val sessionId = openSession()
        val replies = runConcurrently(List(8) { n -> { submit(classId, session(sessionId), student, file("a$n.png", png)).reply() } })

        // Đúng một đơn được tạo. Lượt đến sau nhận 409: LEAVE_SUBMIT_IN_PROGRESS (khóa theo sinh viên đang bận, không xếp hàng - R7)
        // hoặc LEAVE_ALREADY_PENDING (lượt đầu đã commit rồi).
        assertThat(replies.count { it.status == 201 }).describedAs("kết quả: $replies").isEqualTo(1)
        assertThat(replies.filter { it.status != 201 }).allSatisfy {
            assertThat(it.status).isEqualTo(409)
            assertThat(it.code).isIn("LEAVE_ALREADY_PENDING", "LEAVE_SUBMIT_IN_PROGRESS")
        }
        assertThat(count("SELECT count(*) FROM leave_requests")).isEqualTo(1)
        assertThat(count("SELECT count(*) FROM leave_requests WHERE status = 'PENDING'")).isEqualTo(1)
        // Bên thua không để lại tệp mồ côi hay bản ghi tệp
        assertThat(count("SELECT count(*) FROM leave_request_attachments")).isEqualTo(1)
        assertThat(filesOnDisk()).hasSize(1)
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'LEAVE_REQUESTED'")).isEqualTo(1)
    }

    @Test
    fun `nhieu yeu cau gui don cung luc cho cung mot ngay chi tao mot don cho duyet`() {
        val date = LocalDate.now(clock).plusDays(3).toString()
        val replies = runConcurrently(
            List(8) { { submit(classId, mapOf("reason" to reason, "leaveDate" to date), student).reply() } }
        )

        assertThat(replies.count { it.status == 201 }).describedAs("kết quả: $replies").isEqualTo(1)
        assertThat(replies.filter { it.status != 201 }.map { it.status to it.code }.toSet())
            .isSubsetOf(setOf(409 to "LEAVE_ALREADY_PENDING", 409 to "LEAVE_SUBMIT_IN_PROGRESS"))
        assertThat(count("SELECT count(*) FROM leave_requests WHERE status = 'PENDING'")).isEqualTo(1)
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'LEAVE_REQUESTED'")).isEqualTo(1)
    }

    @Test
    fun `hai sinh vien khac nhau gui cung luc cho cung mot phien deu thanh cong, moi nguoi dung mot don`() {
        val sessionId = openSession()
        val tasks = buildList<() -> Reply> {
            repeat(4) { add { submit(classId, session(sessionId), student).reply() } }
            repeat(4) { add { submit(classId, session(sessionId), classmate).reply() } }
        }
        val replies = runConcurrently(tasks)

        assertThat(replies.take(4).count { it.status == 201 }).describedAs("kết quả: $replies").isEqualTo(1)
        assertThat(replies.drop(4).count { it.status == 201 }).describedAs("kết quả: $replies").isEqualTo(1)
        assertThat(replies.filter { it.status != 201 }.map { it.status }).containsOnly(409)
        assertThat(count("SELECT count(*) FROM leave_requests WHERE student_id = ?", studentId)).isEqualTo(1)
        assertThat(count("SELECT count(*) FROM leave_requests WHERE student_id = ?", classmateId)).isEqualTo(1)
    }

    @Test
    fun `duyet song song nhieu don cua cung mot phien thi tat ca thanh cong va audit hash chain khong gay`() {
        val sessionId = openSession()
        val tokens = mutableListOf(student, classmate)
        repeat(4) { n ->
            val user = createUser("svx$n", Role.STUDENT, "AX$n")
            members.save(ClassMember(classId, user.id!!))
            tokens += login("svx$n")
        }
        val ids = tokens.map { createRequest(it, session(sessionId)) }

        val replies = runConcurrently(ids.map { id -> { post("/api/leave-requests/$id/approve", token = teacher).reply() } })

        assertThat(replies.map { it.status }).describedAs("kết quả: $replies").containsOnly(200)
        assertThat(count("SELECT count(*) FROM attendance_records WHERE session_id = ? AND status = 'EXCUSED'", sessionId)).isEqualTo(6)
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'LEAVE_APPROVED'")).isEqualTo(6)
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'ATTENDANCE_EDITED'")).isEqualTo(6)
        // Không hai dòng audit nào cùng nối vào một "dòng trước"
        assertThat(count("SELECT count(*) FROM (SELECT prev_hash FROM audit_logs GROUP BY prev_hash HAVING count(*) > 1) d")).isZero()
        val chain = auditService.verifyChain()
        assertThat(chain.valid).describedAs("hash chain gãy tại dòng ${chain.firstBrokenId}").isTrue()
        assertThat(chain.checkedEntries).isEqualTo(count("SELECT count(*) FROM audit_logs"))
    }

    private object JsonPathStatus {
        fun of(body: String): String = com.jayway.jsonpath.JsonPath.read(body, "$.status")
        fun note(body: String): String? = com.jayway.jsonpath.JsonPath.read(body, "$.reviewNote")
    }

    private companion object {
        const val ROUNDS = 5
    }
}
