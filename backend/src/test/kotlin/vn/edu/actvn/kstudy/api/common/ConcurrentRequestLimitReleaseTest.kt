package vn.edu.actvn.kstudy.api.common

import jakarta.servlet.FilterChain
import jakarta.servlet.ServletException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.context.TestPropertySource
import vn.edu.actvn.kstudy.api.leave.LeaveAttackTestBase
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// T2: ConcurrentRequestLimitFilter phải NHẢ chỗ trong mọi đường kết thúc, nếu không IP đó bị 429 vĩnh viễn (rò chỗ = tự DoS). ConcurrentRequestLimitTest (Tomcat thật) chỉ
// thấy đường bình thường. Ở đây gọi thẳng bean thật của bộ lọc với request/response giả (tất định, không sleep): đường lỗi (chain ném ngoại lệ), đường bất đồng bộ
// (chain gọi startAsync rồi trả về: chỗ nhả NGAY, theo thiết kế ghi trong mã), và tính đúng của trần 8 / lượt thứ 9.
@TestPropertySource(properties = ["app.limits.max-concurrent-requests-per-ip=8"])
class ConcurrentRequestLimitReleaseTest : LeaveAttackTestBase() {
    @Autowired lateinit var filter: ConcurrentRequestLimitFilter

    private fun request(ip: String) = MockHttpServletRequest("GET", "/api/x").apply { remoteAddr = ip; isAsyncSupported = true }

    @Test
    fun `chain nem ngoai le thi cho van duoc nha (khong ro ri), lap lai nhieu hon tran van khong bi 429`() {
        repeat(20) { // 20 > trần 8: nếu mỗi lần lỗi rò một chỗ thì từ lần 9 sẽ bị 429 thay vì nhận lại đúng ngoại lệ của chain
            assertThatThrownBy {
                filter.doFilter(request("10.20.0.1"), MockHttpServletResponse(), FilterChain { _, _ -> throw ServletException("lỗi giả") })
            }.isInstanceOf(ServletException::class.java).hasMessage("lỗi giả")
        }
        assertThat(filter.activeRequests).isZero()
    }

    @Test
    fun `request chuyen sang bat dong bo (startAsync roi tra ve) thi cho duoc nha ngay, khong giu toi khi async xong`() {
        repeat(20) {
            val response = MockHttpServletResponse()
            filter.doFilter(request("10.20.0.2"), response, FilterChain { req, _ -> req.startAsync() })
            assertThat(response.status).describedAs("lần $it không được bị 429").isEqualTo(200)
        }
        assertThat(filter.activeRequests).describedAs("async đã bắt đầu thì chỗ phải về 0 (luồng Tomcat đã được trả)").isZero()
    }

    @Test
    fun `dang giu dung 1 cho trong luc chain chay, nha sau khi chain tra ve`() {
        var during = -1
        filter.doFilter(request("10.20.0.3"), MockHttpServletResponse(), FilterChain { _, _ -> during = filter.activeRequests })
        assertThat(during).isEqualTo(1)
        assertThat(filter.activeRequests).isZero()
    }

    @Test
    fun `8 request dong thoi cung IP deu qua, thu 9 nhan 429 kem Retry-After 1 va chain khong bi goi, IP khac khong anh huong, nha thi qua lai`() {
        val pool = Executors.newFixedThreadPool(8)
        val inside = CountDownLatch(8)
        val release = CountDownLatch(1)
        try {
            val running = List(8) {
                pool.submit {
                    filter.doFilter(request("10.20.0.4"), MockHttpServletResponse(), FilterChain { _, _ -> inside.countDown(); release.await(30, TimeUnit.SECONDS) })
                }
            }
            assertThat(inside.await(30, TimeUnit.SECONDS)).describedAs("8 request cùng IP đều phải vào được").isTrue()
            assertThat(filter.activeRequests).isEqualTo(8)

            var chainCalled = false
            val ninth = MockHttpServletResponse()
            filter.doFilter(request("10.20.0.4"), ninth, FilterChain { _, _ -> chainCalled = true })
            assertThat(ninth.status).isEqualTo(429)
            assertThat(ninth.getHeader("Retry-After")).isEqualTo("1")
            assertThat(ninth.contentAsString).contains("\"code\":\"RATE_LIMITED\"")
            assertThat(chainCalled).describedAs("request bị từ chối không được chạm tới chain (không đọc thân)").isFalse()
            assertThat(filter.activeRequests).describedAs("lượt bị từ chối không giữ chỗ").isEqualTo(8)

            var otherIpServed = false
            filter.doFilter(request("10.20.0.5"), MockHttpServletResponse(), FilterChain { _, _ -> otherIpServed = true })
            assertThat(otherIpServed).describedAs("IP khác không bị ảnh hưởng").isTrue()

            release.countDown()
            running.forEach { it.get(30, TimeUnit.SECONDS) }
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
        assertThat(filter.activeRequests).isZero()
        var again = false
        filter.doFilter(request("10.20.0.4"), MockHttpServletResponse(), FilterChain { _, _ -> again = true })
        assertThat(again).describedAs("nhả hết thì IP đó qua lại bình thường").isTrue()
    }

    @Test
    fun `tai tep minh chung (async) nhieu hon tran 8 lan lien tiep cung IP khong bi 429 va khong ro ri cho`() {
        val id = createRequest(student, session(openSession()), file("a.png", png))
        val att = jdbc.queryForObject("SELECT id FROM leave_request_attachments WHERE leave_request_id = ?", Long::class.java, id)!!
        repeat(20) {
            val r = get("/api/leave-requests/$id/attachments/$att", student).reply()
            assertThat(r.status).describedAs("lần tải $it: ${r}").isEqualTo(200)
        }
        assertThat(filter.activeRequests).isZero()
    }
}
