package vn.edu.actvn.kstudy.api.common

import jakarta.servlet.FilterChain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import vn.edu.actvn.kstudy.api.config.AppProperties
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// T3, tầng THEO NGƯỜI DÙNG của UploadConcurrencyFilter ở mức đơn vị (tất định, không Tomcat). UploadConcurrencyFilterTest chỉ kiểm tầng toàn hệ thống; UploadPerUserLimitTest kiểm
// đường đi thành công. Còn thiếu: các đường trả chỗ. Mutation "lượt bị từ chối ở tầng toàn hệ thống không trả lại chỗ theo người" từng xanh ở mọi test: người dùng bị từ chối một lần vì
// hết chỗ chung thì chỗ riêng của họ bị rò, từ đó mọi lượt upload của họ nhận 429 mãi dù không có upload nào đang chạy.
class UploadPerUserFilterTest {
    private fun filter(global: Int, perUser: Int) = UploadConcurrencyFilter(
        AppProperties(
            jwt = AppProperties.Jwt("x"), crypto = AppProperties.Crypto("x", "x"), qr = AppProperties.Qr("x"),
            storage = AppProperties.Storage(maxConcurrentUploads = global, maxConcurrentUploadsPerUser = perUser),
        ),
    )

    private fun multipart() = MockHttpServletRequest("POST", "/api/classes/1/leave-requests").apply { contentType = "multipart/form-data; boundary=abc" }

    private fun asUser(id: Long) {
        val jwt = Jwt.withTokenValue("t").header("alg", "none").subject(id.toString()).claim("usr", "u$id").claim("role", "STUDENT").build()
        SecurityContextHolder.getContext().authentication = JwtAuthenticationToken(jwt)
    }

    @AfterEach
    fun clearContext() = SecurityContextHolder.clearContext()

    // Chạy một upload của người dùng `id` trên luồng riêng, giữ chỗ cho tới khi `release` mở
    private fun hold(filter: UploadConcurrencyFilter, id: Long, inside: CountDownLatch, release: CountDownLatch, pool: java.util.concurrent.ExecutorService) = pool.submit {
        asUser(id)
        filter.doFilter(multipart(), MockHttpServletResponse(), FilterChain { _, _ -> inside.countDown(); release.await(30, TimeUnit.SECONDS) })
    }

    private fun attempt(filter: UploadConcurrencyFilter, id: Long): Pair<MockHttpServletResponse, MockFilterChain> {
        asUser(id)
        val response = MockHttpServletResponse()
        val chain = MockFilterChain()
        filter.doFilter(multipart(), response, chain)
        return response to chain
    }

    @Test
    fun `bi tu choi vi het cho toan he thong thi cho theo nguoi cua luot do duoc tra lai, het cho chung roi thi nguoi do upload duoc`() {
        val filter = filter(global = 1, perUser = 1)
        val pool = Executors.newSingleThreadExecutor()
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            val holder = hold(filter, 1, inside, release, pool)
            assertThat(inside.await(10, TimeUnit.SECONDS)).isTrue()

            // Người dùng 2 chưa có upload nào nhưng chỗ chung đã hết: bị 429 (đúng), và KHÔNG được giữ chỗ riêng sau khi bị từ chối
            val (rejected, chain) = attempt(filter, 2)
            assertThat(rejected.status).isEqualTo(429)
            assertThat(chain.request).isNull()

            release.countDown()
            holder.get(10, TimeUnit.SECONDS)
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
        assertThat(filter.availablePermits).isEqualTo(1)
        // Không còn upload nào chạy: người dùng 2 phải vào được. Nếu chỗ riêng bị rò thì lượt này nhận 429 (trần theo người dùng = 1)
        val (response, chain) = attempt(filter, 2)
        assertThat(response.status).describedAs("chỗ riêng của người dùng 2 phải được trả lại sau lần bị từ chối").isEqualTo(200)
        assertThat(chain.request).isNotNull()
    }

    @Test
    fun `cung mot nguoi mo luot 2 thi 429 (chi theo nguoi), khong giu them cho toan he thong, nguoi khac van vao duoc`() {
        val filter = filter(global = 5, perUser = 1)
        val pool = Executors.newSingleThreadExecutor()
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            val holder = hold(filter, 1, inside, release, pool)
            assertThat(inside.await(10, TimeUnit.SECONDS)).isTrue()
            assertThat(filter.availablePermits).isEqualTo(4)

            val (rejected, chain) = attempt(filter, 1)
            assertThat(rejected.status).isEqualTo(429)
            assertThat(rejected.getHeader("Retry-After")).isEqualTo("3")
            assertThat(rejected.contentAsString).contains("\"code\":\"RATE_LIMITED\"")
            assertThat(chain.request).isNull()
            assertThat(filter.availablePermits).describedAs("lượt bị từ chối theo người dùng không được giữ chỗ chung").isEqualTo(4)

            val (other, otherChain) = attempt(filter, 2)
            assertThat(other.status).isEqualTo(200)
            assertThat(otherChain.request).isNotNull()

            release.countDown()
            holder.get(10, TimeUnit.SECONDS)
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
        assertThat(filter.availablePermits).isEqualTo(5)
        assertThat(attempt(filter, 1).first.status).describedAs("xong lượt 1 thì người dùng 1 upload lại được").isEqualTo(200)
    }

    @Test
    fun `chain nem loi thi ca cho chung lan cho theo nguoi deu duoc nha, lap lai nhieu lan van upload duoc`() {
        val filter = filter(global = 1, perUser = 1)
        asUser(7)
        repeat(5) {
            runCatching { filter.doFilter(multipart(), MockHttpServletResponse(), FilterChain { _, _ -> throw java.io.IOException("client ngắt") }) }
        }
        assertThat(filter.availablePermits).isEqualTo(1)
        assertThat(attempt(filter, 7).first.status).describedAs("nếu chỗ riêng bị rò sau lỗi, lượt này bị 429").isEqualTo(200)
    }

    @Test
    fun `khong co nguoi dung (khong nam trong thiet ke) thi chi con tran toan he thong`() {
        val filter = filter(global = 1, perUser = 1)
        SecurityContextHolder.clearContext()
        val response = MockHttpServletResponse()
        val chain = MockFilterChain()
        filter.doFilter(multipart(), response, chain)
        assertThat(response.status).isEqualTo(200)
        assertThat(chain.request).isNotNull()
    }
}
