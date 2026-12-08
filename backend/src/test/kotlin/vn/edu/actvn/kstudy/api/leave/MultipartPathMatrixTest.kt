package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.LocalDate

// T3, phía đường dẫn: multipart chỉ được nhận ở ĐÚNG `POST /api/classes/{số}/leave-requests`. RequestBodyGuardFilter khớp đường dẫn THÔ bằng một biểu thức chính quy
// neo hai đầu (^...$), nên mọi biến thể (dấu / cuối, đoạn thừa, tham số ;x=1, id không phải số, method khác, loại nội dung viết hoa/multipart/mixed) phải bị 415 NGAY, không tới
// Spring Security hay controller (không ghi audit). Một biến thể lọt qua là đường mở lại lỗ hổng T3 (chưa đăng nhập vẫn giữ chỗ upload qua đường permitAll).
class MultipartPathMatrixTest : LeaveAttackTestBase() {
    private fun multipartTo(url: String, method: HttpMethod = HttpMethod.POST, token: String? = student, contentType: String? = null) = mockMvc.perform(
        MockMvcRequestBuilders.multipart(method, url)
            .file(MockMultipartFile("data", null, "application/json", """{"a":1}""".toByteArray()))
            .apply { if (contentType != null) contentType(contentType) }
            .apply { if (token != null) header("Authorization", "Bearer $token") }
    )

    @Test
    fun `moi bien the duong dan khong khop dung bi 415 MULTIPART_NOT_ALLOWED kem Connection close, khong ghi audit`() {
        val before = count("SELECT count(*) FROM audit_logs")
        val variants = listOf(
            "/api/auth/login", "/api/auth/refresh", "/api/auth/register", "/api/me", "/api/classes", "/api/classes/$classId",
            "/api/classes/$classId/leave-requests/",            // dấu / cuối
            "/api/classes/$classId/leave-requests/extra",       // đoạn thừa
            "/api/classes/$classId/leave-requests;x=1",         // tham số đường dẫn
            "/api/classes/abc/leave-requests",                  // id không phải số
            "/api/classes/${"9".repeat(19)}/leave-requests",    // 19 chữ số: vượt \d{1,18}
            "/api/classes//leave-requests",                     // id rỗng
            "/api/leave-requests/1/approve", "/api/leave-requests/1/attachments/1",
            "/api/classes/$classId/sessions", "/api/sessions/1/close", "/actuator/health",
        )
        variants.forEach { url ->
            multipartTo(url).andExpect(status().isUnsupportedMediaType)
                .andExpect(jsonPath("$.code").value("MULTIPART_NOT_ALLOWED"))
                .andExpect(header().string("Connection", "close"))
        }
        // Không token cũng 415 (bộ lọc đứng trước Security): không phân biệt được tồn tại hay không
        variants.forEach { url -> multipartTo(url, token = null).andExpect(status().isUnsupportedMediaType) }
        assertThat(count("SELECT count(*) FROM audit_logs")).describedAs("415 không ghi audit").isEqualTo(before)
    }

    @Test
    fun `method khac POST toi dung duong dan upload cung bi 415`() {
        listOf(HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE).forEach {
            multipartTo("/api/classes/$classId/leave-requests", it).andExpect(status().isUnsupportedMediaType)
        }
        assertThat(count("SELECT count(*) FROM leave_requests")).isZero()
    }

    @Test
    fun `loai noi dung viet hoa hay multipart mixed khong lach duoc bo loc (so khop khong phan biet hoa thuong, theo tien to multipart)`() {
        multipartTo("/api/auth/login", contentType = "MULTIPART/FORM-DATA; boundary=x").andExpect(status().isUnsupportedMediaType)
        multipartTo("/api/auth/login", contentType = "Multipart/Mixed; boundary=x").andExpect(status().isUnsupportedMediaType)
        multipartTo("/api/auth/login", contentType = "multipart/byteranges; boundary=x").andExpect(status().isUnsupportedMediaType)
    }

    @Test
    fun `dung duong dan, dung method, co token sinh vien thi van len duoc (bo loc khong chan nham)`() {
        val data = """{"reason":"$reason","leaveDate":"${LocalDate.now(clock).plusDays(1)}"}"""
        mockMvc.perform(
            MockMvcRequestBuilders.multipart("/api/classes/$classId/leave-requests")
                .file(MockMultipartFile("data", null, "application/json", data.toByteArray()))
                .file(MockMultipartFile("files", "a.png", "image/png", png))
                .header("Authorization", "Bearer $student")
        ).andExpect(status().isCreated)
        // Đúng đường dẫn nhưng không token: tới được Security, nhận 401 (không phải 415)
        multipartTo("/api/classes/$classId/leave-requests", token = null).andExpect(status().isUnauthorized)
    }
}
