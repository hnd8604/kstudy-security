package vn.edu.actvn.kstudy.api.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import vn.edu.actvn.kstudy.api.IntegrationTest
import java.net.URI

// R2: RateLimitFilter phân loại theo đường dẫn THÔ trong khi Spring khớp theo đường dẫn đã giải mã/chuẩn hóa, nên
// "/api/%61uth/login" (= /api/auth/login) từng né hoàn toàn giới hạn đăng nhập/điểm danh/tải tệp.
// Cách sửa: mọi đường dẫn có ký tự '%' bị 400 ngay; phần còn lại phân loại sau khi chuẩn hóa (bỏ ";...", gộp "//", xử lý "." và "..").
// Ngưỡng 3 lần/phút cho từng loại; mỗi biến thể dùng IP riêng để bộ đếm không dây sang nhau.
@TestPropertySource(properties = [
    "app.rate-limit.auth-per-minute=3", "app.rate-limit.check-in-per-minute=3", "app.rate-limit.download-per-minute=3",
])
class RateLimitPathEvasionTest : IntegrationTest() {
    private val body = """{"username":"khong-co-ai","password":"SaiMatKhau1"}"""

    private fun send(method: String, rawPath: String, ip: String): Int {
        // URI.create("//api/...") hiểu "api" là tên máy chủ, nên với đường dẫn bắt đầu bằng "//" phải đặt thẳng requestURI
        val uri = if (rawPath.startsWith("//")) URI.create("/") else URI.create(rawPath)
        val builder = if (method == "GET") MockMvcRequestBuilders.get(uri) else MockMvcRequestBuilders.post(uri)
        if (rawPath.startsWith("//")) builder.with { it.also { r -> r.requestURI = rawPath } }
        builder.contentType(MediaType.APPLICATION_JSON).content(body).from(ip)
        return mockMvc.perform(builder).andReturn().response.status
    }

    private fun statuses(method: String, rawPath: String, ip: String, times: Int = 6) = (1..times).map { send(method, rawPath, ip) }

    @Test
    fun `duong dan ma hoa phan tram bi 400, khong lot vao bo dem va khong toi duoc controller`() {
        val variants = listOf(
            "POST" to "/api/%61uth/login",
            "POST" to "/api/auth/%6Cogin",
            "POST" to "/%61pi/auth/login",
            "POST" to "/api/attendance/check-%69n",
            "GET" to "/api/leave-requests/1/%61ttachments/1",
            "GET" to "/api/leave-requests/1/attachments/%31",
            "POST" to "/api/auth/login%00",
        )
        variants.forEachIndexed { i, (method, path) ->
            val result = statuses(method, path, "198.51.100.${10 + i}")
            assertThat(result).describedAs("$method $path").containsOnly(400)
        }
        val reply = mockMvc.perform(MockMvcRequestBuilders.post(URI.create("/api/%61uth/login")).from("198.51.100.99")).andReturn().response
        assertThat(reply.getContentAsString(Charsets.UTF_8)).contains("\"code\":\"INVALID_PATH\"")
    }

    @Test
    fun `duong dan sach van bi gioi han dung, dau phan tram trong query khong bi chan`() {
        val result = statuses("POST", "/api/auth/login", "198.51.100.30")
        assertThat(result.take(3)).containsOnly(401)
        assertThat(result.drop(3)).containsOnly(429)

        // '%' trong query string (không phải path) là bình thường
        assertThat(send("POST", "/api/auth/login?returnTo=%2Fhome", "198.51.100.31")).isEqualTo(401)
    }

    @Test
    fun `bien the gach cheo doi, dau cham, jsessionid va thu muc cha van bi tinh dung gioi han hoac bi 400`() {
        val variants = listOf(
            "POST" to "/api//auth/login",
            "POST" to "/api/./auth/login",
            "POST" to "/api/auth/login;jsessionid=abc",
            "POST" to "/api/auth;x=1/login",
            "POST" to "/api/x/../auth/login",
            "POST" to "//api/auth/login",
            "POST" to "/api/attendance//check-in",
            "POST" to "/api/attendance/./check-in",
            "POST" to "/api/attendance/check-in;a=b",
            "GET" to "/api/leave-requests/1//attachments/1",
            "GET" to "/api/leave-requests/1/./attachments/1",
            "GET" to "/api/leave-requests/1/attachments;a=b/1",
        )
        variants.forEachIndexed { i, (method, path) ->
            // 10 lần liên tiếp từ một IP: sau ngưỡng 3 chỉ được phép là 429 (bị đếm đúng loại) hoặc 400 (firewall từ chối đường dẫn lạ)
            val result = statuses(method, path, "198.51.100.${40 + i}", 10)
            assertThat(result.drop(3)).describedAs("$method $path -> $result").allMatch { it == 429 || it == 400 }
        }
    }
}
