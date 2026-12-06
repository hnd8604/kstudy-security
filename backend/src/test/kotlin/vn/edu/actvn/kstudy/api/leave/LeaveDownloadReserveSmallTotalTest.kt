package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// U8 (bước 10): với tổng chỗ tải nhỏ (2 hoặc 3), tổng/4 = 0 làm sinh viên dùng hết mọi chỗ và không chừa gì cho giảng viên. Sau khi sửa phần để dành là max(1, tổng/4) khi tổng >= 2.
@TestPropertySource(properties = ["app.storage.max-concurrent-downloads=2", "app.storage.max-concurrent-downloads-per-user=2"])
class LeaveDownloadReserveSmallTotalTest : LeaveAttackTestBase() {
    @MockitoSpyBean lateinit var storage: AttachmentStorage

    private val entered = AtomicInteger()
    private val release = CountDownLatch(1)

    @Test
    fun `tong 2 cho thi sinh vien chi duoc 1 cho, cho con lai danh cho giang vien`() {
        val s = openSession()
        val id = createRequest(student, session(s), file("a.png", png))
        val att = jdbc.queryForObject("SELECT id FROM leave_request_attachments WHERE leave_request_id = ?", Long::class.java, id)!!
        val url = "/api/leave-requests/$id/attachments/$att"
        doAnswer { invocation ->
            entered.incrementAndGet()
            release.await(60, TimeUnit.SECONDS)
            invocation.callRealMethod()
        }.`when`(storage).load(anyString())
        val pool = Executors.newFixedThreadPool(4)
        try {
            val first = pool.submit<Reply> { get(url, student).reply() }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (entered.get() < 1 && System.nanoTime() < deadline) Thread.sleep(20)
            assertThat(entered.get()).isEqualTo(1)

            // Sinh viên đã dùng hết phần của mình (1/1): lượt thứ hai (cùng người, chưa chạm hạn mức theo người = 2) bị 429 vì chỗ còn lại dành cho nhân viên
            val rejected = pool.submit<Reply> { get(url, student).reply() }.get(10, TimeUnit.SECONDS)
            assertThat(rejected.status).describedAs(rejected.toString()).isEqualTo(429)
            assertThat(entered.get()).isEqualTo(1)

            val staff = pool.submit<Reply> { get(url, teacher).reply() }
            val deadline2 = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (entered.get() < 2 && System.nanoTime() < deadline2) Thread.sleep(20)
            assertThat(entered.get()).describedAs("giảng viên phải vào được nhờ chỗ để dành").isEqualTo(2)

            release.countDown()
            assertThat(first.get(30, TimeUnit.SECONDS).status).isEqualTo(200)
            assertThat(staff.get(30, TimeUnit.SECONDS).status).isEqualTo(200)
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }
}

class StudentShareTest {
    @Test
    fun `phan cua sinh vien chua lai it nhat 1 cho cho nhan vien khi tong tu 2 tro len`() {
        assertThat(studentShare(1)).isEqualTo(1) // không chia được
        assertThat(studentShare(2)).isEqualTo(1)
        assertThat(studentShare(3)).isEqualTo(2)
        assertThat(studentShare(4)).isEqualTo(3)
        assertThat(studentShare(8)).isEqualTo(6)
        assertThat(studentShare(0)).isEqualTo(1)
    }
}
