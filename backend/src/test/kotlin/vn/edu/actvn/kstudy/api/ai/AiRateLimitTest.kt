package vn.edu.actvn.kstudy.api.ai

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.user.Role
import java.time.Duration

// Giới hạn THẬT của hợp đồng: 10 lần/phút và 100 lần/ngày mỗi tài khoản (application-test.yml nới rất cao, ở đây đặt lại).
@TestPropertySource(properties = ["app.rate-limit.ai-per-minute=10", "app.rate-limit.ai-per-day=100"])
class AiRateLimitTest : AiTestBase() {
    private fun chat(token: String) = post("/api/ai/chat", mapOf("message" to "Tôi vắng mấy buổi?"), token)

    @BeforeEach
    fun setUp() {
        createUser("sv01", Role.STUDENT, "AT1"); createUser("sv02", Role.STUDENT, "AT2")
    }

    @Test
    fun `luot thu 11 trong mot phut la 429 RATE_LIMITED kem Retry-After, khong goi Gemini, nguoi khac khong bi anh huong`() {
        // Sang ngày riêng để không dồn với test kia (đồng hồ test đứng yên, id người dùng lặp lại)
        clock.advance(Duration.ofDays(10))
        val a = login("sv01"); val b = login("sv02")
        repeat(10) { chat(a).andExpect(status().isOk) }
        val r = chat(a).andExpect(status().isTooManyRequests).andExpect(jsonPath("$.code").value("RATE_LIMITED"))
        val retry = r.andReturn().response.getHeader("Retry-After")!!.toLong()
        assertThat(retry).isBetween(1L, 60L)
        assertThat(gemini.requests).describedAs("lượt bị chặn không tới Gemini").hasSize(10)
        chat(b).andExpect(status().isOk)
        // Sang phút mới thì dùng lại được
        clock.advance(Duration.ofSeconds(retry))
        chat(login("sv01")).andExpect(status().isOk)
    }

    @Test
    fun `luot thu 101 trong mot ngay la 429 du moi phut chi dung 10 luot`() {
        clock.advance(Duration.ofDays(20))
        var token = login("sv01")
        repeat(10) { minute ->
            repeat(10) { chat(token).andExpect(status().isOk) }
            clock.advance(Duration.ofMinutes(1)) // cửa sổ phút mới, cùng ngày
            if (minute == 4) token = login("sv01") // access token sống 15 phút
        }
        assertThat(gemini.requests).hasSize(100)
        val r = chat(token).andExpect(status().isTooManyRequests).andExpect(jsonPath("$.code").value("RATE_LIMITED"))
        assertThat(r.andReturn().response.getHeader("Retry-After")!!.toLong()).describedAs("phải chờ tới hết ngày, không chỉ một phút").isGreaterThan(600L)
        assertThat(gemini.requests).hasSize(100)
        // Tài khoản khác trong cùng ngày vẫn dùng được
        chat(login("sv02")).andExpect(status().isOk)
        // Sang ngày mới thì được dùng lại
        clock.advance(Duration.ofDays(1))
        chat(login("sv01")).andExpect(status().isOk)
    }
}
