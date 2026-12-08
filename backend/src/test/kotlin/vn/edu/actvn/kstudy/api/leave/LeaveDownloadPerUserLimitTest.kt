package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// T5: một người dùng không được chiếm hết các chỗ tải, và một phần chỗ phải để dành cho giảng viên/admin.
//  - app.storage.max-concurrent-downloads-per-user: mỗi người tối đa N lượt tải đồng thời (vượt thì 429 ngay).
//  - Sinh viên chỉ được dùng max - max/4 chỗ (ở đây 4 - 1 = 3); chỗ còn lại dành cho nhân viên, nên một nhóm sinh viên đọc chậm không chặn được giảng viên duyệt đơn.
// Giữ lượt tải ở bước đọc tệp bằng spy trên AttachmentStorage.load (xác định, không phụ thuộc tốc độ máy).
@TestPropertySource(properties = ["app.storage.max-concurrent-downloads=4", "app.storage.max-concurrent-downloads-per-user=2"])
class LeaveDownloadPerUserLimitTest : LeaveAttackTestBase() {
    @MockitoSpyBean lateinit var storage: AttachmentStorage

    private val entered = AtomicInteger()
    private val release = CountDownLatch(1)

    private fun blockLoads() {
        doAnswer { invocation ->
            entered.incrementAndGet()
            release.await(60, TimeUnit.SECONDS)
            invocation.callRealMethod()
        }.`when`(storage).load(anyString())
    }

    private fun awaitEntered(n: Int) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (entered.get() < n && System.nanoTime() < deadline) Thread.sleep(20)
        assertThat(entered.get()).describedAs("số lượt tải đã vào tới bước đọc tệp").isEqualTo(n)
    }

    // Trả về (đơn, tệp) của đơn vừa tạo
    private fun requestWithFile(token: String, sessionId: Long): String {
        val id = createRequest(token, session(sessionId), file("a.png", png))
        val att = jdbc.queryForObject("SELECT id FROM leave_request_attachments WHERE leave_request_id = ?", Long::class.java, id)!!
        return "/api/leave-requests/$id/attachments/$att"
    }

    private fun hold(pool: ExecutorService, url: String, token: String) = pool.submit<Reply> { get(url, token).reply() }

    @Test
    fun `moi nguoi toi da 2 luot tai dong thoi, luot thu 3 bi 429 ngay, nguoi khac khong bi anh huong, nha cho thi tai lai duoc`() {
        val s = openSession()
        val urlA = requestWithFile(student, s)
        val urlB = requestWithFile(classmate, s)
        blockLoads()
        val pool = Executors.newFixedThreadPool(6)
        try {
            val holding = List(2) { hold(pool, urlA, student) }
            awaitEntered(2)

            // Lượt thứ 3 của CÙNG người: 429 ngay, chưa vào bước đọc tệp, không ghi audit "đã tải"
            val rejected = hold(pool, urlA, student).get(10, TimeUnit.SECONDS)
            assertThat(rejected.status).describedAs(rejected.toString()).isEqualTo(429)
            assertThat(rejected.code).isEqualTo("RATE_LIMITED")
            assertThat(rejected.headers["Retry-After"]!!.toLong()).isBetween(1, 60)
            assertThat(entered.get()).isEqualTo(2)
            assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'LEAVE_ATTACHMENT_DOWNLOADED'")).isEqualTo(2)

            // Người khác vẫn vào được (hạn mức tính theo người dùng, không phải toàn máy chủ)
            val other = hold(pool, urlB, classmate)
            awaitEntered(3)

            release.countDown()
            (holding + other).forEach { assertThat(it.get(30, TimeUnit.SECONDS).status).isEqualTo(200) }
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
        // Chỗ đã trả lại: tải tuần tự nhiều hơn hạn mức vẫn được
        repeat(4) { assertThat(get(urlA, student).reply().status).isEqualTo(200) }
    }

    @Test
    fun `sinh vien chi duoc dung 3 trong 4 cho tai, cho con lai danh cho giang vien`() {
        val s = openSession()
        val urlA = requestWithFile(student, s)
        val urlB = requestWithFile(classmate, s)
        blockLoads()
        val pool = Executors.newFixedThreadPool(8)
        try {
            // sv01 giữ 2 chỗ (đủ hạn mức theo người), sv02 giữ 1: sinh viên đã dùng 3/3 phần của mình
            val holding = List(2) { hold(pool, urlA, student) } + hold(pool, urlB, classmate)
            awaitEntered(3)

            // Còn 1 chỗ toàn hệ thống nhưng là chỗ dành cho nhân viên: sinh viên (chưa chạm hạn mức theo người) vẫn bị 429
            val studentRejected = hold(pool, urlB, classmate).get(10, TimeUnit.SECONDS)
            assertThat(studentRejected.status).describedAs(studentRejected.toString()).isEqualTo(429)
            assertThat(entered.get()).isEqualTo(3)

            // Giảng viên vào được nhờ chỗ để dành
            val staff = hold(pool, urlA, teacher)
            awaitEntered(4)

            release.countDown()
            (holding + staff).forEach { assertThat(it.get(30, TimeUnit.SECONDS).status).isEqualTo(200) }
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
        // Sau khi nhả hết, sinh viên tải lại được
        assertThat(get(urlB, classmate).reply().status).isEqualTo(200)
    }
}
