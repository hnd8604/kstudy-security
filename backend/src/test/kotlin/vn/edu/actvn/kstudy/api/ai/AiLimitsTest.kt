package vn.edu.actvn.kstudy.api.ai

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.user.Role
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// Hết thời gian chờ Gemini -> AI_BUSY; trần số lượt gọi Gemini đồng thời (không để AI chiếm hết luồng Tomcat) -> AI_BUSY ngay, không xếp hàng.
@TestPropertySource(properties = ["app.ai.timeout=1s", "app.ai.max-concurrent=1"])
class AiLimitsTest : AiTestBase() {
    private lateinit var student: String
    private lateinit var teacher: String

    @BeforeEach
    fun setUp() {
        createUser("sv01", Role.STUDENT, "AT1"); createUser("gv01", Role.TEACHER)
        student = login("sv01"); teacher = login("gv01")
    }

    @Test
    fun `Gemini tra loi qua han 1 giay thi 503 AI_BUSY, chi cho dung han muc thoi gian`() {
        gemini.handler = { Thread.sleep(2500); 200 to FakeGemini.answer("muộn") }
        val started = System.nanoTime()
        post("/api/ai/chat", mapOf("message" to "Xin chào"), student).andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.code").value("AI_BUSY"))
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertThat(tookMs).describedAs("phải dừng chờ sau ~1 giây, không đợi hết 2,5 giây").isLessThan(2300)
        gemini.handler = { 200 to FakeGemini.answer("kịp") }
        // Chỗ đồng thời đã được nhả sau lỗi: lượt kế tiếp chạy bình thường
        post("/api/ai/chat", mapOf("message" to "Xin chào"), student).andExpect(status().isOk).andExpect(jsonPath("$.answer").value("kịp"))
    }

    @Test
    fun `het cho goi Gemini dong thoi thi AI_BUSY ngay, khong xep hang va khong goi them`() {
        val release = CountDownLatch(1)
        val inFlight = CountDownLatch(1)
        gemini.handler = { inFlight.countDown(); release.await(0, TimeUnit.SECONDS); Thread.sleep(600); 200 to FakeGemini.answer("xong") }
        val pool = Executors.newSingleThreadExecutor()
        try {
            val first = pool.submit<Int> { post("/api/ai/chat", mapOf("message" to "Lượt 1"), student).andReturn().response.status }
            assertThat(inFlight.await(5, TimeUnit.SECONDS)).isTrue()
            // Lượt 1 đang giữ chỗ duy nhất: người khác bị từ chối ngay
            val started = System.nanoTime()
            post("/api/ai/chat", mapOf("message" to "Lượt 2"), teacher).andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.code").value("AI_BUSY"))
            assertThat((System.nanoTime() - started) / 1_000_000).describedAs("không được xếp hàng chờ").isLessThan(400)
            assertThat(gemini.requests).hasSize(1)
            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(200)
        } finally {
            pool.shutdownNow()
        }
        post("/api/ai/chat", mapOf("message" to "Lượt 3"), teacher).andExpect(status().isOk)
    }
}
