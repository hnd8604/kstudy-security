package vn.edu.actvn.kstudy.api.ai

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.user.Role

// Cách xử lý phản hồi của Gemini: mô hình có "suy nghĩ" (token suy nghĩ tính vào trần đầu ra), câu trả lời bị cắt (MAX_TOKENS), chuỗi dài hơn trần JSON của request client.
class AiResponseParsingTest : AiTestBase() {
    private lateinit var student: String

    @BeforeEach
    fun setUp() {
        createUser("sv01", Role.STUDENT, "AT1")
        student = login("sv01")
    }

    private fun ask() = post("/api/ai/chat", mapOf("message" to "Tôi vắng mấy buổi?"), student)

    private fun parts(finish: String, vararg parts: String) =
        """{"candidates":[{"content":{"role":"model","parts":[${parts.joinToString(",")}]},"finishReason":"$finish"}]}"""

    private fun text(s: String, thought: Boolean = false) =
        """{"text":${FakeGemini.quote(s)}${if (thought) ""","thought":true""" else ""}}"""

    @Test
    fun `tran token dau ra mac dinh 8192 de token suy nghi khong an het cau tra loi`() {
        ask().andExpect(status().isOk)
        assertThat(JsonPath.read<Int>(gemini.requests.single().body, "$.generationConfig.maxOutputTokens")).isEqualTo(8192)
    }

    @Test
    fun `phan thought bi bo, chi ghep phan chu cua cau tra loi`() {
        gemini.handler = { 200 to parts("STOP", text("Tôi đang suy nghĩ: bí mật nội bộ", thought = true), text("Bạn vắng 2 buổi.")) }
        ask().andExpect(status().isOk).andExpect(jsonPath("$.answer").value("Bạn vắng 2 buổi."))
    }

    @Test
    fun `MAX_TOKENS ma van co chu thi tra phan chu da co`() {
        gemini.handler = { 200 to parts("MAX_TOKENS", text("suy nghĩ dài", thought = true), text("Bạn vắng 2 buổi, buổi thứ")) }
        ask().andExpect(status().isOk).andExpect(jsonPath("$.answer").value("Bạn vắng 2 buổi, buổi thứ"))
    }

    @Test
    fun `MAX_TOKENS ma khong co chu nao (chi co suy nghi) thi 503 AI_BUSY`() {
        gemini.handler = { 200 to parts("MAX_TOKENS", text("suy nghĩ ăn hết token", thought = true)) }
        ask().andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.code").value("AI_BUSY"))
        gemini.handler = { 200 to """{"candidates":[{"finishReason":"MAX_TOKENS"}]}""" }
        ask().andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.code").value("AI_BUSY"))
    }

    @Test
    fun `cau tra loi dai hon 16000 ky tu (tran JSON cua request client) van doc duoc, khong bi coi la loi`() {
        val long = "Điểm danh ".repeat(5000).trim() // 49.999 ký tự
        gemini.handler = { 200 to FakeGemini.answer(long) }
        val body = ask().andExpect(status().isOk).andReturn().response.getContentAsString(Charsets.UTF_8)
        assertThat(JsonPath.read<String>(body, "$.answer")).isEqualTo(long)
    }

    @Test
    fun `thoughtSignature dai hon 16000 ky tu khong lam hong phan hoi`() {
        val signature = "A".repeat(40_000)
        gemini.handler = { 200 to """{"candidates":[{"content":{"role":"model","parts":[{"text":"Xong","thoughtSignature":"$signature"}]},"finishReason":"STOP"}]}""" }
        ask().andExpect(status().isOk).andExpect(jsonPath("$.answer").value("Xong"))
    }

    @Test
    fun `phan hoi khong phai JSON hoac thieu candidates thi 503 AI_BUSY`() {
        gemini.handler = { 200 to "<html>loi</html>" }
        ask().andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.code").value("AI_BUSY"))
        gemini.handler = { 200 to "{}" }
        ask().andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.code").value("AI_BUSY"))
    }
}
