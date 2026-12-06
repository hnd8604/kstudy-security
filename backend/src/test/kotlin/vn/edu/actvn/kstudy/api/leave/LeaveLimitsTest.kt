package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.classroom.ClassMember
import java.time.Duration
import java.time.LocalDate

// M1: hạn mức chống làm đầy đĩa. Ngưỡng nhỏ riêng cho lớp này (ApplicationContext riêng):
//   tối đa 4 đơn PENDING mỗi sinh viên mỗi lớp; tổng 250 byte tệp mỗi sinh viên trong 30 ngày.
@TestPropertySource(properties = ["app.leave.max-pending-per-class=4", "app.storage.max-bytes-per-student-in-window=250"])
class LeaveLimitsTest : LeaveAttackTestBase() {

    // Tệp PNG hợp lệ (đúng magic) có kích thước đúng n byte
    private fun pngOf(n: Int, name: String = "a.png") = file(name, png + ByteArray(n - png.size))

    private fun day(n: Long) = mapOf("reason" to reason, "leaveDate" to LocalDate.now(clock).plusDays(n).toString())

    private fun storedBytes() = count("SELECT coalesce(sum(size_bytes), 0) FROM leave_request_attachments")

    @Test
    fun `moi sinh vien chi co toi da 4 don cho moi lop, lop khac va nguoi khac khong bi anh huong, duoc xu ly thi gui tiep duoc`() {
        val ids = (1L..4L).map { createRequest(student, day(it)) }
        submit(classId, day(5), student).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("LEAVE_PENDING_LIMIT"))
        assertThat(count("SELECT count(*) FROM leave_requests WHERE student_id = ?", studentId)).isEqualTo(4)
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'LEAVE_REQUESTED'")).isEqualTo(4)

        // Hạn mức tính theo lớp: cùng sinh viên gửi cho lớp khác (nếu thuộc lớp đó) vẫn được
        members.save(ClassMember(otherClassId, studentId))
        createRequest(student, day(5), forClass = otherClassId)
        // Tính theo sinh viên: bạn cùng lớp không bị ảnh hưởng
        createRequest(classmate, day(5))

        // Giảng viên từ chối một đơn thì có chỗ trống, gửi tiếp được
        post("/api/leave-requests/${ids[0]}/reject", mapOf("note" to "Thiếu minh chứng"), teacher).andExpect(status().isOk)
        createRequest(student, day(5))
        submit(classId, day(6), student).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("LEAVE_PENDING_LIMIT"))

        // Đơn được DUYỆT cũng không còn chiếm chỗ
        post("/api/leave-requests/${ids[1]}/approve", token = teacher).andExpect(status().isOk)
        createRequest(student, day(6))
    }

    @Test
    fun `han muc dung luong - tong byte trong 30 ngay, tinh ca don da bi tu choi, het cua so thi duoc dung lai`() {
        // 2 tệp x 100 byte = 200 <= 250: được
        val first = createRequest(student, day(1), pngOf(100, "a.png"), pngOf(100, "b.png"))
        assertThat(storedBytes()).isEqualTo(200)

        // Thêm 100 byte nữa là 300 > 250: bị chặn, không tạo đơn, không ghi tệp, không ghi audit
        val auditBefore = auditActions()
        submit(classId, day(2), student, pngOf(100)).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("LEAVE_STORAGE_QUOTA"))
        assertThat(count("SELECT count(*) FROM leave_requests WHERE student_id = ?", studentId)).isEqualTo(1)
        assertThat(filesOnDisk()).hasSize(2)
        assertThat(auditActions()).isEqualTo(auditBefore)

        // Đơn không kèm tệp vẫn gửi được (0 byte)
        createRequest(student, day(2))

        // Đơn bị từ chối vẫn tính vào hạn mức (tệp vẫn nằm trên đĩa): không gửi-từ chối-gửi lại để làm đầy đĩa
        post("/api/leave-requests/$first/reject", mapOf("note" to "x"), teacher).andExpect(status().isOk)
        submit(classId, day(3), student, pngOf(100)).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("LEAVE_STORAGE_QUOTA"))

        // Một request nhiều tệp vượt hạn mức cùng lúc cũng bị chặn, không ghi tệp nào (3 x 100 > 250)
        submit(classId, day(4), classmate, pngOf(100, "1.png"), pngOf(100, "2.png"), pngOf(100, "3.png")).andExpect(status().isConflict)
        assertThat(filesOnDisk()).hasSize(2)

        // Bạn cùng lớp có hạn mức riêng
        createRequest(classmate, day(1), pngOf(100))

        // Qua 31 ngày: tệp cũ ra khỏi cửa sổ 30 ngày, dùng lại được (token cũ hết hạn nên đăng nhập lại)
        clock.advance(Duration.ofDays(31))
        val fresh = login("sv01")
        submit(classId, day(1), fresh, pngOf(100, "moi.png"), pngOf(100, "moi2.png")).andExpect(status().isCreated)
    }

    @Test
    fun `gui dong thoi khong vuot han muc so don cho duyet`() {
        val replies = runConcurrently(List(8) { i -> { submit(classId, day(i + 1L), student).reply() } })

        // Bất biến: KHÔNG BAO GIỜ vượt hạn mức 4 đơn. Số đơn tạo được là 1..4 (không phải đúng 4): từ R7 khóa theo sinh viên không xếp hàng,
        // lượt đến lúc khóa đang bận bị 409 LEAVE_SUBMIT_IN_PROGRESS thay vì chờ rồi thành công.
        val created = replies.count { it.status == 201 }
        assertThat(created).describedAs("kết quả: $replies").isBetween(1, 4)
        assertThat(replies.filter { it.status != 201 }.map { it.status to it.code }.toSet())
            .isSubsetOf(setOf(409 to "LEAVE_PENDING_LIMIT", 409 to "LEAVE_SUBMIT_IN_PROGRESS"))
        assertThat(count("SELECT count(*) FROM leave_requests WHERE student_id = ? AND status = 'PENDING'", studentId)).isEqualTo(created.toLong())
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'LEAVE_REQUESTED'")).isEqualTo(created.toLong())
    }

    @Test
    fun `gui dong thoi khong vuot han muc dung luong, khong de lai tep mo coi`() {
        val replies = runConcurrently(List(6) { i -> { submit(classId, day(i + 1L), student, pngOf(100)).reply() } })

        // 250 byte / 100 = tối đa 2 tệp (có thể ít hơn: lượt đến lúc khóa theo sinh viên đang bận bị 409 LEAVE_SUBMIT_IN_PROGRESS)
        val created = replies.count { it.status == 201 }
        assertThat(created).describedAs("kết quả: $replies").isBetween(1, 2)
        assertThat(replies.filter { it.status != 201 }.map { it.status to it.code }.toSet())
            .isSubsetOf(setOf(409 to "LEAVE_STORAGE_QUOTA", 409 to "LEAVE_SUBMIT_IN_PROGRESS"))
        assertThat(storedBytes()).isLessThanOrEqualTo(250)
        assertThat(count("SELECT count(*) FROM leave_request_attachments")).isEqualTo(created.toLong())
        assertThat(filesOnDisk()).hasSize(created)
    }

    @Test
    fun `don gan phien khong duoc cu hon 30 ngay`() {
        val sessionId = openSession()
        // Phiên mở cách đây 31 ngày: quá cũ. (Sửa thẳng trong DB để khỏi phải tua đồng hồ làm hết hạn token.)
        jdbc.update("UPDATE attendance_sessions SET opened_at = ?::timestamptz, expires_at = ?::timestamptz WHERE id = ?",
            clock.instant().minus(Duration.ofDays(31)).toString(), clock.instant().minus(Duration.ofDays(31)).plusSeconds(900).toString(), sessionId)
        submit(classId, session(sessionId), student).andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_DATE"))
        assertThat(count("SELECT count(*) FROM leave_requests")).isZero()

        // 29 ngày trước thì còn được
        jdbc.update("UPDATE attendance_sessions SET opened_at = ?::timestamptz, expires_at = ?::timestamptz WHERE id = ?",
            clock.instant().minus(Duration.ofDays(29)).toString(), clock.instant().minus(Duration.ofDays(29)).plusSeconds(900).toString(), sessionId)
        submit(classId, session(sessionId), student).andExpect(status().isCreated)
    }

    @Test
    fun `kiem tra trung va han muc dien ra TRUOC khi doc tep, nen tep sai cung khong duoc xu ly`() {
        val notAnImage = file("x.png", "day khong phai anh".toByteArray())

        // Trùng đơn chờ: trả 409, không phải 415 (nếu tệp được đọc/kiểm tra trước thì sẽ là 415)
        createRequest(student, day(1))
        submit(classId, day(1), student, notAnImage).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("LEAVE_ALREADY_PENDING"))

        // Đủ 4 đơn chờ: 409 LEAVE_PENDING_LIMIT
        (2L..4L).forEach { createRequest(student, day(it)) }
        submit(classId, day(5), student, notAnImage).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("LEAVE_PENDING_LIMIT"))

        // Vượt hạn mức dung lượng (tệp 300 byte > 250): 409 LEAVE_STORAGE_QUOTA, không phải 415
        val big = file("big.png", "khong phai anh".toByteArray() + ByteArray(300))
        submit(classId, day(5), classmate, big).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("LEAVE_STORAGE_QUOTA"))

        // Còn chỗ và còn dung lượng thì tệp sai mới bị kiểm tra: 415
        submit(classId, day(5), classmate, notAnImage).andExpect(status().isUnsupportedMediaType)
    }
}
