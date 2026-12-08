package vn.edu.actvn.kstudy.api.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.leave.LeaveAttackTestBase
import java.time.LocalDate

// T1, lớp phòng thủ thứ hai (JacksonLimitsConfig) kiểm ĐẦU-CUỐI qua endpoint thật. RequestBodyLimitMockMvcTest chỉ gọi ObjectMapper trực tiếp, nên bỏ
// JacksonLimitsConfig thì chỉ một test đỏ ở mức bean và không có test nào cho thấy request thật vẫn bị 413 (mutation T1: bỏ JacksonLimitsConfig).
// Chuỗi 20.000 ký tự nằm TRONG trần 64 KB của bộ lọc kích thước, nên chỉ bộ đọc JSON mới chặn được: không có StreamReadConstraints thì request rơi xuống @Size và nhận 400.
class JsonLimitsEndToEndTest : LeaveAttackTestBase() {
    private fun loginWithUsername(length: Int) = mockMvc.perform(
        MockMvcRequestBuilders.post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
            .content("""{"username":"${"a".repeat(length)}","password":"x"}""")
    )

    private fun loginAudits() = count("SELECT count(*) FROM audit_logs WHERE action LIKE 'LOGIN%'")

    @Test
    fun `chuoi JSON 20000 ky tu (duoi tran 64 KB cua bo loc) van bi 413 BODY_TOO_LARGE do Jackson, khong toi code dang nhap`() {
        val before = loginAudits()
        loginWithUsername(20_000)
            .andExpect(status().isContentTooLarge)
            .andExpect(jsonPath("$.code").value("BODY_TOO_LARGE"))
            .andExpect(jsonPath("$.message").value("Dữ liệu gửi lên quá lớn"))
            .andExpect(header().string("Connection", "close"))
        assertThat(loginAudits()).describedAs("thân bị chặn trước khi tới AuthService").isEqualTo(before)
    }

    @Test
    fun `bien chuoi JSON - 16000 ky tu qua Jackson (roi xuong kiem tra do dai 400), 16001 ky tu bi 413`() {
        loginWithUsername(16_000).andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        loginWithUsername(16_001).andExpect(status().isContentTooLarge).andExpect(jsonPath("$.code").value("BODY_TOO_LARGE"))
    }

    @Test
    fun `phan data JSON cua multipart co chuoi qua dai cung bi chan (khong 500, khong tao don)`() {
        val before = count("SELECT count(*) FROM leave_requests")
        val data = mapOf("reason" to "x".repeat(20_000), "leaveDate" to LocalDate.now(clock).plusDays(1).toString())
        val reply = submit(classId, data, student, file("a.png", png, "image/png")).reply()
        assertThat(reply.status).describedAs(reply.toString()).isIn(400, 413)
        assertThat(reply.body).doesNotContain("Exception", "StreamConstraints", "jackson")
        assertThat(count("SELECT count(*) FROM leave_requests")).isEqualTo(before)
    }
}
