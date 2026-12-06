package vn.edu.actvn.kstudy.api.common

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.user.Role
import java.time.Duration

// V3: trước đây request mang token sai/hết hạn (hoặc không token) tới endpoint ĐÃ XÁC THỰC chỉ còn trần IP chung (1200/phút) và luôn tốn một lượt giải mã JWT. Nay mỗi IP có bộ đếm RIÊNG
// các phản hồi 401 của endpoint đã xác thực (app.rate-limit.unauthorized-per-minute, mặc định 60; ở đây hạ xuống 5 để chạm nhanh): vượt thì request kế tiếp từ IP đó tới endpoint cần xác thực nhận 429
// RATE_LIMITED + Retry-After cho tới hết cửa sổ 1 phút. 401 của đăng nhập sai (BAD_CREDENTIALS) và các endpoint chưa xác thực KHÔNG vào bộ đếm này (đã có trần AUTH/TOKEN riêng).
// Dải NAT tin cậy được nhân hệ số như nhóm GENERAL: cả lớp sau một IP NAT cùng hết hạn token một lúc, mỗi máy sinh 401 hợp lệ trước khi làm mới.
// Bộ đếm sống trong RAM của context dùng chung giữa các test: mỗi test dùng IP nguồn riêng.
@TestPropertySource(properties = ["app.rate-limit.unauthorized-per-minute=5", "app.rate-limit.trusted-nat-cidrs=10.88.0.0/16", "app.rate-limit.trusted-nat-multiplier=4"])
class UnauthorizedRateLimitTest : IntegrationTest() {
    private fun badToken(ip: String): ResultActions = getFrom("/api/classes", ip, token = "token.khong.hop.le")

    private fun ResultActions.expectLimited() {
        andExpect(status().isTooManyRequests)
        val response = andReturn().response
        assertThat(JsonPath.read<String>(response.getContentAsString(Charsets.UTF_8), "$.code")).isEqualTo("RATE_LIMITED")
        assertThat(response.getHeader("Retry-After")!!.toLong()).isBetween(1, 60)
    }

    @Test
    fun `token sai vuot tran 401 theo IP thi request ke tiep toi endpoint da xac thuc bi 429, IP khac khong bi anh huong`() {
        val ip = "192.0.2.101"
        repeat(5) { badToken(ip).andExpect(status().isUnauthorized) }
        badToken(ip).expectLimited()
        // Không token cũng 429 (cùng bộ đếm, chặn cả thăm dò không token)
        getFrom("/api/classes", ip).expectLimited()
        // IP khác vẫn bình thường
        badToken("192.0.2.102").andExpect(status().isUnauthorized)
    }

    @Test
    fun `IP da bi chan 401 van dang nhap va lam moi token duoc (endpoint chua xac thuc co tran rieng), de app tu phuc hoi`() {
        createUser("sv01", Role.STUDENT, "UN1")
        val ip = "192.0.2.103"
        repeat(5) { badToken(ip).andExpect(status().isUnauthorized) }
        badToken(ip).expectLimited()

        val login = postFrom("/api/auth/login", mapOf("username" to "sv01", "password" to PASSWORD), ip).andExpect(status().isOk)
        val refresh = json<String>(login, "$.refreshToken")
        postFrom("/api/auth/refresh", mapOf("refreshToken" to refresh), ip).andExpect(status().isOk)
    }

    @Test
    fun `dang nhap sai (401 BAD_CREDENTIALS) va cac request thanh cong KHONG tinh vao bo dem 401`() {
        createUser("sv01", Role.STUDENT, "UN2")
        val ip = "192.0.2.104"
        // Tên không tồn tại: 401 BAD_CREDENTIALS mà không khóa tài khoản sv01 của bài test
        repeat(8) { postFrom("/api/auth/login", mapOf("username" to "khong-co-nguoi-nay", "password" to "Sai-mat-khau-1"), ip).andExpect(status().isUnauthorized) }
        val token = login("sv01")
        repeat(8) { getFrom("/api/me", ip, token = token).andExpect(status().isOk) }
        // Chưa có lượt 401 nào của endpoint đã xác thực: 5 lượt đầu vẫn là 401 chứ không phải 429
        repeat(5) { badToken(ip).andExpect(status().isUnauthorized) }
        badToken(ip).expectLimited()
    }

    @Test
    fun `sang cua so moi thi het chan`() {
        val ip = "192.0.2.105"
        repeat(5) { badToken(ip).andExpect(status().isUnauthorized) }
        badToken(ip).expectLimited()
        clock.advance(Duration.ofMinutes(2))
        badToken(ip).andExpect(status().isUnauthorized)
    }

    @Test
    fun `token da bi thu hoi (401 TOKEN_REVOKED) cung tinh vao bo dem`() {
        val sv = createUser("sv01", Role.STUDENT, "UN3")
        val token = login("sv01")
        jdbc.update("UPDATE users SET enabled = FALSE, token_version = token_version + 1 WHERE id = ?", sv.id)
        val ip = "192.0.2.106"
        repeat(5) { getFrom("/api/me", ip, token = token).andExpect(status().isUnauthorized) }
        // Đã chạm trần: request không có token hợp lệ từ IP này bị 429 (token thu hồi vẫn đúng chữ ký nên không bị chặn ở bước này, mà bị TokenRevocationFilter trả 401 như cũ)
        badToken(ip).expectLimited()
        getFrom("/api/me", ip, token = token).andExpect(status().isUnauthorized)
    }

    // M2: chặn của bộ đếm 401 không được lan sang người dùng hợp lệ cùng IP (kẻ cùng Wi-Fi gửi 60 request không token mỗi phút là chặn được cả lớp điểm danh)
    @Test
    fun `IP da cham tran 401 nhung request mang token hop le van qua, chi request khong token hoac token gia bi 429`() {
        createUser("sv01", Role.STUDENT, "UN4")
        val ip = "192.0.2.107"
        val good = login("sv01")
        repeat(5) { getFrom("/api/classes", ip).andExpect(status().isUnauthorized) }
        getFrom("/api/classes", ip).expectLimited()
        badToken(ip).expectLimited()
        getFrom("/api/me", ip, token = good).andExpect(status().isOk)
        getFrom("/api/classes", ip, token = good).andExpect(status().isOk)
    }

    @Test
    fun `IP trong dai NAT tin cay duoc nhan he so cho bo dem 401, IP ngoai dai thi khong`() {
        val nat = "10.88.4.7"
        repeat(20) { badToken(nat).andExpect(status().isUnauthorized) } // 5 x 4
        badToken(nat).expectLimited()

        val outside = "10.89.4.7"
        repeat(5) { badToken(outside).andExpect(status().isUnauthorized) }
        badToken(outside).expectLimited()
    }
}
