package vn.edu.actvn.kstudy.api.ai

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.user.Role

// Trần đọc thân phản hồi Gemini (chống phản hồi khổng lồ) và trần token đầu ra cấu hình được. Lớp riêng vì đổi cấu hình (ApplicationContext riêng).
@TestPropertySource(properties = ["app.ai.max-response-bytes=50000", "app.ai.max-output-tokens=1234"])
class AiResponseCapTest : AiTestBase() {
    private lateinit var student: String

    @BeforeEach
    fun setUp() {
        createUser("sv01", Role.STUDENT, "AT1")
        student = login("sv01")
    }

    private fun ask() = post("/api/ai/chat", mapOf("message" to "Tôi vắng mấy buổi?"), student)

    @Test
    fun `app ai max-output-tokens cau hinh duoc va duoc gui cho Gemini`() {
        ask().andExpect(status().isOk)
        assertThat(JsonPath.read<Int>(gemini.requests.single().body, "$.generationConfig.maxOutputTokens")).isEqualTo(1234)
    }

    @Test
    fun `phan hoi vuot tran byte thi 503 AI_BUSY, phan hoi trong tran van doc duoc`() {
        gemini.handler = { 200 to FakeGemini.answer("x".repeat(60_000)) }
        ask().andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.code").value("AI_BUSY"))
        gemini.handler = { 200 to FakeGemini.answer("x".repeat(30_000)) }
        ask().andExpect(status().isOk)
    }
}
