package vn.edu.actvn.kstudy.api.classroom

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.config.AppProperties
import vn.edu.actvn.kstudy.api.user.Role
import java.time.Duration

// Mỗi lần gọi overview đọc phiên và bản ghi của cả trang lớp: có hạn mức riêng THEO NGƯỜI DÙNG, 30 lần/phút (app.rate-limit.overview-per-minute), cộng thêm trần chung.
// application-test.yml nới rất cao cho các test thường; ở đây đặt lại giá trị THẬT của hợp đồng.
@TestPropertySource(properties = ["app.rate-limit.overview-per-minute=30"])
class AttendanceOverviewRateLimitTest : IntegrationTest() {
    @Test
    fun `mac dinh hop dong la 30 lan moi phut`() {
        assertThat(AppProperties.RateLimit().overviewPerMinute).isEqualTo(30)
    }

    @Test
    fun `vuot 30 lan moi phut thi 429 kem Retry-After, nguoi khac va endpoint khac khong bi anh huong, qua phut moi goi lai duoc`() {
        createUser("sv01", Role.STUDENT, "AT1"); createUser("sv02", Role.STUDENT, "AT2"); createUser("admin", Role.ADMIN)
        val sv1 = login("sv01"); val sv2 = login("sv02"); val admin = login("admin")
        repeat(30) { get("/api/attendance/overview", sv1).andExpect(status().isOk) }
        val blocked = get("/api/attendance/overview", sv1).andExpect(status().isTooManyRequests).andExpect(jsonPath("$.code").value("RATE_LIMITED")).andReturn().response
        assertThat(blocked.getHeader("Retry-After")!!.toLong()).isBetween(1, 60)
        get("/api/attendance/overview", sv1).andExpect(status().isTooManyRequests)
        // Bộ đếm theo người dùng: người khác không bị; cùng người dùng gọi endpoint khác vẫn được; admin có bộ đếm riêng
        get("/api/attendance/overview", sv2).andExpect(status().isOk)
        get("/api/me", sv1).andExpect(status().isOk)
        get("/api/attendance/overview", admin).andExpect(status().isOk)
        // Sang cửa sổ phút mới
        clock.advance(Duration.ofMinutes(1))
        get("/api/attendance/overview", sv1).andExpect(status().isOk)
    }
}
