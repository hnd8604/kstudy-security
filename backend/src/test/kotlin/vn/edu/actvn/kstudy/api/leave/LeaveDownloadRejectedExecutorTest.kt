package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.core.task.SimpleAsyncTaskExecutor
import org.springframework.core.task.TaskRejectedException
import org.springframework.test.context.TestPropertySource
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.Future

// T9: chỗ tải tệp phải được nhả cả khi vòng đời async KẾT THÚC MÀ LUỒNG GHI KHÔNG BAO GIỜ CHẠY (executor từ chối việc). Lúc đó lambda của
// StreamingResponseBody không chạy nên `file.use {}` không bao giờ đóng phiếu; chỉ ReleaseLeaseInterceptor (afterCompletion) nhả được chỗ.
// Cần Tomcat THẬT (RANDOM_PORT): MockMvc không gọi các callback hoàn tất của AsyncContext nên không chứng minh được gì ở đây.
// Hạn mức theo người = 1: nếu một lượt từ chối làm RÒ chỗ thì lượt kế tiếp của cùng người bị 429 (và số chỗ toàn hệ thống không về đủ).
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(LeaveDownloadRejectedExecutorTest.RejectingExecutorConfig::class)
@TestPropertySource(properties = ["app.storage.max-concurrent-downloads-per-user=1"])
class LeaveDownloadRejectedExecutorTest : LeaveAttackTestBase() {
    @Value("\${local.server.port}") var port = 0
    @Autowired lateinit var service: LeaveRequestService

    // Thay executor mặc định của Spring MVC bằng một executor từ chối MỌI việc (giống hàng đợi đầy)
    @TestConfiguration(proxyBeanMethods = false)
    class RejectingExecutorConfig {
        @Bean(name = ["applicationTaskExecutor"])
        fun applicationTaskExecutor() = object : SimpleAsyncTaskExecutor("test-reject-") {
            override fun execute(task: Runnable) = throw TaskRejectedException("Test: executor từ chối việc")
            override fun execute(task: Runnable, startTimeout: Long) = throw TaskRejectedException("Test: executor từ chối việc")
            override fun submit(task: Runnable): Future<*> = throw TaskRejectedException("Test: executor từ chối việc")
            override fun <T : Any?> submit(task: Callable<T>): Future<T> = throw TaskRejectedException("Test: executor từ chối việc")
        }
    }

    @Test
    fun `executor tu choi viec thi cho tai van duoc nha, tai lai nhieu lan khong bi 429`() {
        val id = createRequest(student, session(openSession()), file("a.png", png))
        val att = jdbc.queryForObject("SELECT id FROM leave_request_attachments WHERE leave_request_id = ?", Long::class.java, id)!!
        val total = service.availableDownloadPermits
        val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
        val request = HttpRequest.newBuilder(URI("http://127.0.0.1:$port/api/leave-requests/$id/attachments/$att"))
            .header("Authorization", "Bearer $student").timeout(Duration.ofSeconds(20)).GET().build()

        val statuses = List(4) { client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() }

        // Mọi lượt đều thất bại vì executor từ chối (không phải 200), nhưng KHÔNG lượt nào bị 429 do lượt trước làm rò chỗ
        assertThat(statuses).describedAs("các mã trạng thái $statuses").doesNotContain(200, 429)
        assertThat(waitForPermits(total)).describedAs("số chỗ tải toàn hệ thống phải về đủ").isEqualTo(total)
    }

    private fun waitForPermits(expected: Int): Int {
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (service.availableDownloadPermits != expected && System.nanoTime() < deadline) Thread.sleep(50)
        return service.availableDownloadPermits
    }
}
