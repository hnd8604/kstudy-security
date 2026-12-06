package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doAnswer
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// R3 (phần rẻ): giới hạn số lượt tải tệp ĐỒNG THỜI bằng Semaphore (app.storage.max-concurrent-downloads), vì mỗi lượt giữ vài bản
// sao cả tệp trong RAM. Hết chỗ thì 429 ngay (không xếp hàng, không 500) và chỗ luôn được trả lại, kể cả khi lượt tải lỗi.
// Chặn lượt tải ở bước đọc tệp bằng spy trên AttachmentStorage.load (xác định, không phụ thuộc tốc độ máy).
@TestPropertySource(properties = ["app.storage.max-concurrent-downloads=2"])
class LeaveDownloadConcurrencyTest : LeaveAttackTestBase() {
    @MockitoSpyBean lateinit var storage: AttachmentStorage

    private fun attachmentPath(): Pair<Long, Path> {
        val stored = jdbc.queryForObject("SELECT stored_name FROM leave_request_attachments", String::class.java)!!
        return jdbc.queryForObject("SELECT id FROM leave_request_attachments", Long::class.java)!! to Path.of(storageDir).resolve(stored)
    }

    @Test
    fun `vuot so luot tai dong thoi thi mot phan bi 429 ngay, khong 500, khong audit, nha cho thi tai lai duoc`() {
        val id = createRequest(student, session(openSession()), file("a.png", png))
        val (att, _) = attachmentPath()

        val entered = CountDownLatch(2)
        val release = CountDownLatch(1)
        doAnswer { invocation ->
            entered.countDown()
            release.await(60, TimeUnit.SECONDS)
            invocation.callRealMethod()
        }.`when`(storage).load(org.mockito.ArgumentMatchers.anyString())

        val url = "/api/leave-requests/$id/attachments/$att"
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        try {
            // 2 lượt đầu chiếm hết 2 chỗ và treo ở bước đọc tệp. Dùng giảng viên + admin vì từ bước 10 (U8) sinh viên chỉ được dùng 1 trong 2 chỗ (chừa 1 cho nhân viên)
            val holding = listOf(teacher, admin).map { token -> pool.submit<Reply> { get(url, token).reply() } }
            assertThat(entered.await(30, TimeUnit.SECONDS)).describedAs("2 lượt đầu phải vào tới bước đọc tệp").isTrue()

            // 6 lượt đến sau, cùng lúc: tất cả bị từ chối NGAY (trong khi 2 lượt kia vẫn đang treo)
            val started = System.nanoTime()
            val rejected = (1..6).map { pool.submit<Reply> { get(url, teacher).reply() } }.map { it.get(10, TimeUnit.SECONDS) }
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).describedAs("từ chối ngay, không xếp hàng").isLessThan(5000)
            assertThat(holding.none { it.isDone }).isTrue()
            rejected.forEach {
                assertThat(it.status).describedAs(it.toString()).isEqualTo(429)
                assertThat(it.code).isEqualTo("RATE_LIMITED")
                assertThat(it.headers["Retry-After"]!!.toLong()).isBetween(1, 60)
            }
            // Chỉ 2 lượt thật sự vào xử lý mới có dòng audit "đã tải"; 6 lượt bị 429 không có (chưa tải được gì)
            assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'LEAVE_ATTACHMENT_DOWNLOADED'")).isEqualTo(2)

            release.countDown()
            holding.forEach {
                val r = it.get(30, TimeUnit.SECONDS)
                assertThat(r.status).describedAs(r.toString()).isEqualTo(200)
            }
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
        // Chỗ đã trả lại: sau đó lại tải được liên tục (nhiều hơn 2 lượt tuần tự)
        repeat(4) { assertThat(get(url, student).reply().status).isEqualTo(200) }
    }

    @Test
    fun `tep mat hoac giai ma loi van tra cho (khong ro ri), tai tuan tu nhieu lan hon so cho van khong bi 429`() {
        val id = createRequest(student, session(openSession()), file("a.png", png))
        val (att, path) = attachmentPath()
        val url = "/api/leave-requests/$id/attachments/$att"
        val original = Files.readAllBytes(path)

        // Tệp mất: 404. 5 lượt liên tiếp (nhiều hơn 2 chỗ): nếu lượt lỗi không nhả chỗ thì lượt thứ 3 trở đi sẽ bị 429
        Files.delete(path)
        assertThat((1..5).map { get(url, student).reply().status }).describedAs("tệp mất").containsOnly(404)

        // Tệp hỏng (sai thẻ xác thực GCM / không đúng định dạng): lỗi máy chủ, nhưng cũng phải nhả chỗ
        Files.write(path, "v1:KHONG-PHAI-DU-LIEU-MA-HOA".toByteArray())
        assertThat((1..5).map { get(url, student).reply().status }).describedAs("tệp hỏng").containsOnly(500)
        // Sửa một ký tự Ở GIỮA (cả 6 bit đều có nghĩa). Không sửa ký tự cuối: nhóm Base64 cuối có thể chứa bit đệm bị bỏ qua khi giải mã,
        // sửa ở đó có thể không đổi nội dung và test sẽ lúc xanh lúc đỏ theo IV ngẫu nhiên.
        val tampered = original.copyOf().also { it[it.size / 2] = if (it[it.size / 2] == 'A'.code.toByte()) 'B'.code.toByte() else 'A'.code.toByte() }
        Files.write(path, tampered)
        assertThat((1..5).map { get(url, student).reply().status }).describedAs("tệp bị sửa 1 ký tự").containsOnly(500)

        // Khôi phục tệp: tải lại bình thường, nghĩa là cả 15 lượt lỗi ở trên đều đã trả chỗ
        Files.write(path, original)
        val ok = get(url, student).reply()
        assertThat(ok.status).describedAs(ok.toString()).isEqualTo(200)
    }

    // Lỗi nặng (Error, không phải Exception) khi đọc tệp, ví dụ hết heap giữa chừng: khối finally vẫn phải nhả chỗ. Nếu chỉ bắt Exception
    // hoặc nhả chỗ ở nhánh thành công thì sau 2 lượt lỗi (bằng số chỗ) mọi lượt tải sau đều bị 429 vĩnh viễn: tự khóa chức năng tải.
    // Phần ghi response nằm NGOÀI service (controller), chỗ đã nhả từ trước, nên client hủy giữa chừng / lỗi lúc ghi không thể làm rò chỗ.
    @Test
    fun `loi nang OutOfMemoryError luc doc tep van nha cho, tai lai duoc nhieu hon so cho`() {
        val id = createRequest(student, session(openSession()), file("a.png", png))
        val (att, _) = attachmentPath()
        val url = "/api/leave-requests/$id/attachments/$att"

        val calls = AtomicInteger()
        doAnswer { invocation ->
            if (calls.incrementAndGet() <= 5) throw OutOfMemoryError("giả lập hết heap") else invocation.callRealMethod()
        }.`when`(storage).load(org.mockito.ArgumentMatchers.anyString())

        // Error được DispatcherServlet bọc thành ServletException rồi GlobalExceptionHandler trả 500 gọn (không lộ chi tiết)
        repeat(5) { n ->
            val r = get(url, student).reply()
            assertThat(r.status).describedAs("lượt $n phải là 500, không phải 429 (nếu là 429 thì chỗ đã bị rò): $r").isEqualTo(500)
            assertThat(r.code).isEqualTo("INTERNAL_ERROR")
            assertThat(r.body).doesNotContain("OutOfMemory", "heap")
        }
        // 5 lượt lỗi > 2 chỗ: nếu rò chỗ thì từ đây lượt nào cũng 429
        repeat(5) { n -> assertThat(get(url, student).reply().status).describedAs("lượt tải thật thứ $n").isEqualTo(200) }
    }

    @Test
    fun `nhieu luot dong thoi lon hon so cho, moi luot hoac 200 hoac 429, khong luot nao 500`() {
        val id = createRequest(student, session(openSession()), file("a.png", png))
        val (att, _) = attachmentPath()
        val url = "/api/leave-requests/$id/attachments/$att"
        val ok = AtomicInteger()

        val replies = runConcurrently(List(12) { { get(url, student).reply() } })
        replies.forEach {
            assertThat(it.status).describedAs(it.toString()).isIn(200, 429)
            if (it.status == 200) ok.incrementAndGet()
        }
        assertThat(ok.get()).describedAs("ít nhất một lượt tải được").isGreaterThanOrEqualTo(1)
        // Đủ chỗ trở lại sau khi xong hết
        assertThat(get(url, student).reply().status).isEqualTo(200)
    }
}
