package vn.edu.actvn.kstudy.api.ai

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.config.AppProperties
import vn.edu.actvn.kstudy.api.user.Role

// Không cấu hình APP_GEMINI_API_KEY (mặc định của application-test.yml): trợ lý tắt, 503 AI_DISABLED, không có gì đi ra ngoài.
class AiDisabledTest : IntegrationTest() {
    @Autowired lateinit var props: AppProperties

    @Test
    fun `khong co khoa thi 503 AI_DISABLED cho moi vai tro`() {
        assertThat(props.ai.apiKey).isBlank()
        for ((name, role) in listOf("sv01" to Role.STUDENT, "gv01" to Role.TEACHER, "admin" to Role.ADMIN)) {
            createUser(name, role, if (role == Role.STUDENT) "AT1" else null)
            post("/api/ai/chat", mapOf("message" to "Xin chào"), login(name)).andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.code").value("AI_DISABLED"))
        }
        post("/api/ai/chat", mapOf("message" to "Xin chào")).andExpect(status().isUnauthorized)
    }

    @Test
    fun `toString cua cau hinh AI khong lo khoa`() {
        val withKey = AppProperties.Ai(apiKey = "KHOA-BI-MAT-XYZ")
        assertThat(withKey.toString()).doesNotContain("KHOA-BI-MAT-XYZ").contains("enabled=true")
    }
}
