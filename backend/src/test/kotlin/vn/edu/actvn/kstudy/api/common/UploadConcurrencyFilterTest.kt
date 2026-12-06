package vn.edu.actvn.kstudy.api.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doAnswer
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.web.multipart.MultipartFile
import vn.edu.actvn.kstudy.api.config.AppProperties
import vn.edu.actvn.kstudy.api.leave.AttachmentStorage
import vn.edu.actvn.kstudy.api.leave.LeaveAttackTestBase
import jakarta.servlet.FilterChain
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// R3 (phần còn lại): semaphore TOÀN CỤC cho upload multipart (thay limit_conn của Nginx). Hết chỗ thì 429 NGAY, không xếp hàng.
// Mức đơn vị: UploadConcurrencyFilter đứng riêng.
class UploadConcurrencyFilterTest {
    private fun filter(max: Int) = UploadConcurrencyFilter(
        AppProperties(
            jwt = AppProperties.Jwt("x"), crypto = AppProperties.Crypto("x", "x"), qr = AppProperties.Qr("x"),
            storage = AppProperties.Storage(maxConcurrentUploads = max),
        ),
    )

    private fun multipart() = MockHttpServletRequest("POST", "/api/classes/1/leave-requests").apply { contentType = "multipart/form-data; boundary=abc" }

    @Test
    fun `het cho thi 429 ngay co Retry-After, request khong phai multipart khong bi dem, nha cho thi vao lai duoc`() {
        val filter = filter(2)
        val release = CountDownLatch(1)
        val inside = CountDownLatch(2)
        val pool = Executors.newFixedThreadPool(3)
        try {
            val holding = List(2) {
                pool.submit {
                    filter.doFilter(multipart(), MockHttpServletResponse(), FilterChain { _, _ -> inside.countDown(); release.await(30, TimeUnit.SECONDS) })
                }
            }
            assertThat(inside.await(10, TimeUnit.SECONDS)).isTrue()
            assertThat(filter.availablePermits).isZero()

            val started = System.nanoTime()
            val rejected = MockHttpServletResponse()
            val chain = MockFilterChain()
            filter.doFilter(multipart(), rejected, chain)
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).describedAs("từ chối ngay, không xếp hàng").isLessThan(1000)
            assertThat(rejected.status).isEqualTo(429)
            assertThat(rejected.getHeader("Retry-After")!!.toLong()).isPositive()
            assertThat(rejected.contentAsString).contains("\"code\":\"RATE_LIMITED\"")
            assertThat(chain.request).describedAs("request bị từ chối không được đi tiếp tới controller").isNull()

            // Request không phải multipart (JSON, GET) không dùng chỗ upload nên không bị chặn
            val json = MockFilterChain()
            filter.doFilter(MockHttpServletRequest("POST", "/api/auth/login").apply { contentType = "application/json" }, MockHttpServletResponse(), json)
            assertThat(json.request).isNotNull()
            val get = MockFilterChain()
            filter.doFilter(MockHttpServletRequest("GET", "/api/classes"), MockHttpServletResponse(), get)
            assertThat(get.request).isNotNull()

            release.countDown()
            holding.forEach { it.get(10, TimeUnit.SECONDS) }
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
        assertThat(filter.availablePermits).isEqualTo(2)
        val again = MockFilterChain()
        filter.doFilter(multipart(), MockHttpServletResponse(), again)
        assertThat(again.request).isNotNull()
    }

    @Test
    fun `loi hoac client ngat giua chung van nha cho, khong ro ri`() {
        val filter = filter(1)
        repeat(5) {
            runCatching { filter.doFilter(multipart(), MockHttpServletResponse(), FilterChain { _, _ -> throw java.io.IOException("client ngắt") }) }
            runCatching { filter.doFilter(multipart(), MockHttpServletResponse(), FilterChain { _, _ -> throw OutOfMemoryError("giả lập") }) }
        }
        assertThat(filter.availablePermits).isEqualTo(1)
    }
}

// Mức tích hợp: bộ lọc nằm trong chuỗi filter thật (sau Spring Security), upload thứ hai trong lúc upload thứ nhất còn đang xử lý bị 429 từ bộ lọc.
// Lượt thứ nhất bị giữ ở AttachmentStorage.inspect (bên trong controller/service, tức SAU bộ lọc); lượt thứ hai của sinh viên KHÁC (khóa advisory
// theo sinh viên khác nhau) vẫn bị chặn vì chỗ upload là toàn cục. Không có bộ lọc thì lượt hai được 201.
@TestPropertySource(properties = ["app.storage.max-concurrent-uploads=1"])
class UploadConcurrencyWiringTest : LeaveAttackTestBase() {
    @MockitoSpyBean lateinit var storage: AttachmentStorage
    @Autowired lateinit var uploadFilter: UploadConcurrencyFilter

    private fun data(n: Long) = mapOf("reason" to reason, "leaveDate" to LocalDate.now(clock).plusDays(n).toString())

    @Test
    fun `upload thu hai cua nguoi khac bi 429 tu bo loc khi upload thu nhat con xu ly, xong thi upload lai duoc va cho da nha`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        doAnswer { invocation ->
            if (calls.incrementAndGet() == 1) {
                entered.countDown()
                release.await(60, TimeUnit.SECONDS)
            }
            invocation.callRealMethod()
        }.`when`(storage).inspect(ArgumentMatchers.any(MultipartFile::class.java) ?: org.springframework.mock.web.MockMultipartFile("x", ByteArray(0)))

        val pool = Executors.newSingleThreadExecutor()
        try {
            val first = pool.submit<Reply> { submit(classId, data(1), student, file("a.png", png)).reply() }
            assertThat(entered.await(30, TimeUnit.SECONDS)).describedAs("upload đầu phải vào tới bước kiểm tra tệp").isTrue()
            assertThat(uploadFilter.availablePermits).isZero()

            val second = submit(classId, data(2), classmate, file("b.png", png)).reply()
            assertThat(second.status).describedAs(second.toString()).isEqualTo(429)
            assertThat(second.code).isEqualTo("RATE_LIMITED")
            assertThat(second.headers["Retry-After"]).isNotNull()
            assertThat(count("SELECT count(*) FROM leave_requests")).describedAs("lượt bị 429 không tạo đơn").isZero()

            release.countDown()
            assertThat(first.get(60, TimeUnit.SECONDS).status).isEqualTo(201)
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
        assertThat(uploadFilter.availablePermits).describedAs("đã nhả chỗ").isEqualTo(1)
        assertThat(submit(classId, data(3), classmate, file("c.png", png)).reply().status).isEqualTo(201)
        // Request JSON (không multipart) không bị ảnh hưởng bởi chỗ upload
        assertThat(get("/api/leave-requests/me", student).reply().status).isEqualTo(200)
    }
}
