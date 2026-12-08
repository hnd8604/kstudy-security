package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doAnswer
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.web.multipart.MultipartFile
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// M1 + R7, phiên bản XÁC ĐỊNH (không dựa vào may rủi xen kẽ): các test song song trong LeaveLimitsTest/LeaveQuotaIsolationTest/LeaveRaceConditionTest
// chỉ kiểm bất biến "không vượt hạn mức, tạo được 1..hạn mức đơn" (vì có thể có 409 LEAVE_SUBMIT_IN_PROGRESS), nên một lượt chạy may mắn
// vẫn xanh dù khóa advisory theo sinh viên đã bị bỏ. Ở đây lượt gửi thứ nhất bị giữ cứng tại LeaveRequestService -> AttachmentStorage.inspect
// (sau mọi kiểm tra hạn mức, trước khi ghi đơn) và lượt thứ hai của CÙNG sinh viên chạy xen vào đúng lúc đó:
//   - Có khóa: lượt hai bị 409 LEAVE_SUBMIT_IN_PROGRESS ngay; sau khi lượt một xong thì hạn mức còn đúng.
//   - Bỏ khóa: lượt hai thấy "còn chỗ" (lượt một chưa commit) và cũng được tạo, tức vượt hạn mức.
@TestPropertySource(properties = ["app.leave.max-pending-per-class=4", "app.storage.max-bytes-per-student-in-window=250"])
class LeaveSubmitLockDeterministicTest : LeaveAttackTestBase() {
    @MockitoSpyBean lateinit var storage: AttachmentStorage

    private fun pngOf(n: Int, name: String = "a.png") = file(name, png + ByteArray(n - png.size))

    private fun day(n: Long) = mapOf("reason" to reason, "leaveDate" to LocalDate.now(clock).plusDays(n).toString())

    // Lượt gọi inspect ĐẦU TIÊN báo "đã vào" rồi đứng chờ release; các lượt sau chạy bình thường
    private fun holdFirstInspect(entered: CountDownLatch, release: CountDownLatch) {
        val calls = AtomicInteger()
        doAnswer { invocation ->
            if (calls.incrementAndGet() == 1) {
                entered.countDown()
                release.await(60, TimeUnit.SECONDS)
            }
            invocation.callRealMethod()
        }.`when`(storage).inspect(ArgumentMatchers.any(MultipartFile::class.java) ?: MockMultipartFile("x", ByteArray(0)))
    }

    private fun interleave(first: () -> Reply, second: () -> Reply, entered: CountDownLatch, release: CountDownLatch): Pair<Reply, Reply> {
        val pool = Executors.newSingleThreadExecutor()
        try {
            val firstFuture = pool.submit<Reply> { first() }
            assertThat(entered.await(30, TimeUnit.SECONDS)).describedAs("lượt một phải vào tới bước đọc tệp").isTrue()
            val secondReply = try {
                second() // chạy ở thread của test trong lúc lượt một còn đang giữ khóa
            } finally {
                release.countDown()
            }
            return firstFuture.get(60, TimeUnit.SECONDS) to secondReply
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun `luot gui thu hai cua cung sinh vien chay xen luc luot mot giu khoa thi bi 409 va khong vuot han muc so don`() {
        (1L..3L).forEach { createRequest(student, day(it)) } // đã có 3/4 đơn chờ
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        holdFirstInspect(entered, release)

        val (first, second) = interleave(
            { submit(classId, day(4), student, pngOf(100)).reply() },
            { submit(classId, day(5), student, pngOf(100, "b.png")).reply() },
            entered, release,
        )

        assertThat(first.status).describedAs(first.toString()).isEqualTo(201)
        assertThat(second.status).describedAs("lượt hai chạy xen: $second").isEqualTo(409)
        assertThat(second.code).isEqualTo("LEAVE_SUBMIT_IN_PROGRESS")
        assertThat(count("SELECT count(*) FROM leave_requests WHERE student_id = ? AND status = 'PENDING'", studentId)).describedAs("không vượt 4 đơn chờ").isEqualTo(4)
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'LEAVE_REQUESTED'")).isEqualTo(4)
        assertThat(filesOnDisk()).hasSize(1)

        // Khóa đã nhả: gửi lại thì nhận đúng lỗi hạn mức chứ không còn "đang xử lý"
        submit(classId, day(5), student, pngOf(100, "b.png")).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict)
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("LEAVE_PENDING_LIMIT"))
    }

    @Test
    fun `luot gui thu hai chay xen thi khong vuot han muc dung luong, lan gui lai sau do bi tu choi vi het dung luong`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        holdFirstInspect(entered, release)

        // Lượt một: 2 tệp x 100 = 200 byte (<= 250). Lượt hai xen vào: thêm 100 byte, nếu không có khóa sẽ thấy "đã dùng 0" và được qua (tổng 300 > 250)
        val (first, second) = interleave(
            { submit(classId, day(1), student, pngOf(100, "a.png"), pngOf(100, "b.png")).reply() },
            { submit(classId, day(2), student, pngOf(100, "c.png")).reply() },
            entered, release,
        )

        assertThat(first.status).describedAs(first.toString()).isEqualTo(201)
        assertThat(second.status).describedAs("lượt hai chạy xen: $second").isEqualTo(409)
        assertThat(second.code).isEqualTo("LEAVE_SUBMIT_IN_PROGRESS")
        assertThat(count("SELECT coalesce(sum(size_bytes), 0) FROM leave_request_attachments")).describedAs("tổng byte đã lưu").isEqualTo(200)
        assertThat(filesOnDisk()).hasSize(2)

        val retry = submit(classId, day(2), student, pngOf(100, "c.png")).reply()
        assertThat(retry.status).isEqualTo(409)
        assertThat(retry.code).describedAs("200 + 100 > 250").isEqualTo("LEAVE_STORAGE_QUOTA")
    }

    @Test
    fun `sinh vien khac gui xen vao luc mot sinh vien dang giu khoa thi van duoc, khoa chi theo tung sinh vien`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        holdFirstInspect(entered, release)

        val (first, second) = interleave(
            { submit(classId, day(1), student, pngOf(100)).reply() },
            { submit(classId, day(1), classmate, pngOf(100)).reply() },
            entered, release,
        )
        assertThat(first.status).describedAs(first.toString()).isEqualTo(201)
        assertThat(second.status).describedAs("sinh viên khác không bị khóa của người kia chặn: $second").isEqualTo(201)
    }
}
