package vn.edu.actvn.kstudy.api.user

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import java.time.Duration

// Giới hạn riêng của nhập hàng loạt: 3 lần/phút/admin (bcrypt tốn CPU). application-test.yml nới rất cao, ở đây đặt lại giá trị THẬT của hợp đồng.
@TestPropertySource(properties = ["app.rate-limit.import-per-minute=3"])
class UserImportRateLimitTest : IntegrationTest() {
    private fun row(i: Int) = mapOf("username" to "rl$i", "fullName" to "Sinh viên $i", "studentCode" to "RL$i")

    @Test
    fun `gioi han 3 lan moi phut moi admin, admin khac khong bi anh huong, qua phut moi dung lai duoc`() {
        createUser("admin", Role.ADMIN)
        createUser("admin2", Role.ADMIN)
        val admin = login("admin")
        val admin2 = login("admin2")
        repeat(3) { post("/api/admin/users/import", mapOf("students" to listOf(row(10 + it))), admin).andExpect(status().isCreated) }
        val blocked = post("/api/admin/users/import", mapOf("students" to listOf(row(20))), admin).andExpect(status().isTooManyRequests)
            .andExpect(jsonPath("$.code").value("RATE_LIMITED"))
        assertThat(blocked.andReturn().response.getHeader("Retry-After")).isNotNull()
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE username = 'rl20'", Long::class.java)).isZero()
        // Admin khác có bộ đếm riêng; các endpoint admin khác của chính admin bị chặn không bị ảnh hưởng
        post("/api/admin/users/import", mapOf("students" to listOf(row(21))), admin2).andExpect(status().isCreated)
        get("/api/admin/stats", admin).andExpect(status().isOk)
        // Sang cửa sổ phút mới
        clock.advance(Duration.ofMinutes(1))
        val fresh = login("admin")
        post("/api/admin/users/import", mapOf("students" to listOf(row(22))), fresh).andExpect(status().isCreated)
    }
}
