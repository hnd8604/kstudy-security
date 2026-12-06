package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.classroom.ClassMember
import java.time.Duration
import java.time.LocalDate

// M1 (bổ sung cho LeaveLimitsTest): hạn mức dung lượng tính THEO SINH VIÊN, gộp mọi lớp, mọi trạng thái đơn.
// Ngưỡng nhỏ: 250 byte mỗi sinh viên trong 30 ngày; số đơn chờ không bị giới hạn ở đây (1000, như các test cũ).
@TestPropertySource(properties = ["app.storage.max-bytes-per-student-in-window=250"])
class LeaveQuotaIsolationTest : LeaveAttackTestBase() {

    private fun pngOf(n: Int, name: String = "a.png") = file(name, png + ByteArray(n - png.size))

    private fun day(n: Long) = mapOf("reason" to reason, "leaveDate" to LocalDate.now(clock).plusDays(n).toString())

    private fun storedBytes(student: Long) =
        count("SELECT coalesce(sum(a.size_bytes), 0) FROM leave_request_attachments a JOIN leave_requests r ON r.id = a.leave_request_id WHERE r.student_id = ?", student)

    @Test
    fun `gui dong thoi vao NHIEU lop khac nhau van khong vuot tong dung luong, sinh vien khac co han muc rieng`() {
        members.save(ClassMember(otherClassId, studentId)) // sv01 học cả hai lớp; sv04 chỉ học lớp B
        val tasks = buildList<() -> Reply> {
            // 8 yêu cầu của sv01, xen kẽ hai lớp, mỗi yêu cầu 100 byte, mỗi yêu cầu một ngày khác nhau: nếu hạn mức tính theo
            // từng lớp hay chỉ khóa theo lớp thì tổng sẽ vượt 250
            repeat(8) { i -> add { submit(if (i % 2 == 0) classId else otherClassId, day(i + 1L), student, pngOf(100)).reply() } }
            repeat(4) { i -> add { submit(otherClassId, day(i + 1L), otherStudent, pngOf(100)).reply() } }
        }
        val replies = runConcurrently(tasks)
        val mine = replies.take(8)
        val other = replies.drop(8)

        // 250 / 100 = tối đa 2 tệp mỗi người (không bao giờ vượt). Có thể ít hơn 2: từ R7 khóa theo sinh viên không xếp hàng, lượt đến lúc
        // khóa đang bận bị 409 LEAVE_SUBMIT_IN_PROGRESS. Người thua nhận 409 (không 500, không 201 thừa).
        val allowed = setOf(409 to "LEAVE_STORAGE_QUOTA", 409 to "LEAVE_SUBMIT_IN_PROGRESS")
        val mineCreated = mine.count { it.status == 201 }
        val otherCreated = other.count { it.status == 201 }
        assertThat(mineCreated).describedAs("sv01: $mine").isBetween(1, 2)
        assertThat(mine.filter { it.status != 201 }.map { it.status to it.code }.toSet()).isSubsetOf(allowed)
        assertThat(otherCreated).describedAs("sv04: $other").isBetween(1, 2)
        assertThat(other.filter { it.status != 201 }.map { it.status to it.code }.toSet()).isSubsetOf(allowed)

        assertThat(storedBytes(studentId)).isEqualTo(mineCreated * 100L)
        assertThat(storedBytes(otherStudentId)).isEqualTo(otherCreated * 100L)
        // Không còn tệp mồ côi: số tệp trên đĩa đúng bằng số bản ghi tệp
        assertThat(count("SELECT count(*) FROM leave_request_attachments")).isEqualTo((mineCreated + otherCreated).toLong())
        assertThat(filesOnDisk()).hasSize(mineCreated + otherCreated)
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'LEAVE_REQUESTED'")).isEqualTo((mineCreated + otherCreated).toLong())
    }

    @Test
    fun `dung het han muc o lop nay thi lop kia cung bi chan, don bi tu choi van tinh, nguoi khac khong bi anh huong, bien dung 250 byte`() {
        members.save(ClassMember(otherClassId, studentId))

        // Biên: đúng bằng hạn mức thì được; thêm 1 byte nữa thì bị chặn
        val first = createRequest(student, day(1), pngOf(250))
        assertThat(storedBytes(studentId)).isEqualTo(250)
        submit(classId, day(2), student, pngOf(png.size)).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("LEAVE_STORAGE_QUOTA"))
        // Lớp khác của cùng sinh viên cũng bị chặn: hạn mức không tính theo lớp
        submit(otherClassId, day(2), student, pngOf(png.size)).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("LEAVE_STORAGE_QUOTA"))

        // Đơn bị từ chối vẫn tính (tệp vẫn nằm trên đĩa): không gửi-từ chối-gửi lại để làm đầy đĩa, kể cả sang lớp khác
        post("/api/leave-requests/$first/reject", mapOf("note" to "Thiếu minh chứng"), teacher).andExpect(status().isOk)
        submit(otherClassId, day(3), student, pngOf(png.size)).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("LEAVE_STORAGE_QUOTA"))
        assertThat(filesOnDisk()).hasSize(1)

        // Đơn không kèm tệp vẫn gửi được (0 byte) dù hết hạn mức
        createRequest(student, day(4))

        // Sinh viên khác: vẫn được dùng đủ hạn mức của mình, và 251 byte thì bị chặn
        submit(otherClassId, day(1), otherStudent, pngOf(251)).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("LEAVE_STORAGE_QUOTA"))
        createRequest(otherStudent, day(1), pngOf(250), forClass = otherClassId)
        assertThat(storedBytes(otherStudentId)).isEqualTo(250)
        assertThat(storedBytes(studentId)).isEqualTo(250)
    }

    @Test
    fun `cua so hang muc tinh tu thoi diem tai tep len, dung 30 ngay van tinh, qua 30 ngay 1 giay thi duoc dung lai`() {
        createRequest(student, day(1), pngOf(250))

        clock.advance(Duration.ofDays(30)) // tệp vừa nằm đúng ở mép cửa sổ: created_at >= now - 30 ngày nên vẫn tính
        val atEdge = login("sv01")
        submit(classId, day(2), atEdge, pngOf(png.size)).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("LEAVE_STORAGE_QUOTA"))

        clock.advance(Duration.ofSeconds(1))
        val fresh = login("sv01")
        submit(classId, day(2), fresh, pngOf(250)).andExpect(status().isCreated)
    }
}
