package vn.edu.actvn.kstudy.api.user

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doReturn
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest

// Hai yêu cầu cùng mã sinh viên (khác hoa/thường) đua nhau: cả hai qua bước kiểm trùng rồi lượt sau vấp chỉ mục uq_users_student_code_upper (V9) lúc ghi.
// Dựng "lượt kiểm trùng đã qua" một cách tất định bằng spy repository (kiểm trùng trả "chưa có"), trong khi dòng kia ĐÃ có trong DB. Phải ra 409 đúng mã hợp đồng, không phải CONFLICT chung.
class StudentCodeRaceTest : IntegrationTest() {
    @MockitoSpyBean lateinit var repo: UserRepository

    private lateinit var admin: String

    @BeforeEach
    fun setUp() {
        createUser("admin", Role.ADMIN)
        admin = login("admin")
        createUser("holder", Role.STUDENT, "AT1801")
    }

    private fun code(username: String) = jdbc.queryForObject("SELECT student_code FROM users WHERE username = ?", String::class.java, username)

    @Test
    fun `tao tai khoan thua cuoc dua - 409 STUDENT_CODE_TAKEN, khong tao gi, khong audit USER_CREATED`() {
        doReturn(false).`when`(repo).existsByStudentCode(ArgumentMatchers.anyString())
        post("/api/admin/users", mapOf("username" to "sv02", "role" to "STUDENT", "fullName" to "Sinh Viên", "studentCode" to "at1801"), admin)
            .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("STUDENT_CODE_TAKEN"))
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE username = 'sv02'", Long::class.java)).isZero()
        assertThat(auditActions()).doesNotContain("USER_CREATED")
    }

    @Test
    fun `admin sua ma thua cuoc dua - 409 DUPLICATE_STUDENT_CODE, ma cu giu nguyen, khong audit USER_UPDATED`() {
        val other = createUser("sv02", Role.STUDENT, "AT1802").id!!
        doReturn(null).`when`(repo).findByStudentCode(ArgumentMatchers.anyString())
        put("/api/admin/users/$other", mapOf("fullName" to "Sinh Viên", "studentCode" to "at1801"), admin)
            .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("DUPLICATE_STUDENT_CODE"))
        assertThat(code("sv02")).isEqualTo("AT1802")
        assertThat(auditActions()).doesNotContain("USER_UPDATED")
    }

    @Test
    fun `import thua cuoc dua - IMPORT_CONFLICT kem dung dong, khong tao tai khoan nao`() {
        // Lần kiểm trùng đầu (trước khi ghi) "không thấy" mã đã có; lần kiểm lại sau khi vấp chỉ mục thấy đúng mã đã có (không gọi được phương thức thật của spy trên interface repository)
        doReturn(emptyList<String>(), listOf("AT1801")).`when`(repo).findStudentCodesIn(ArgumentMatchers.anyCollection())
        post(
            "/api/admin/users/import",
            mapOf("students" to listOf(mapOf("username" to "nv1", "fullName" to "Nhập Một", "studentCode" to "XY1"), mapOf("username" to "nv2", "fullName" to "Nhập Hai", "studentCode" to "at1801"))),
            admin,
        ).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("IMPORT_CONFLICT"))
            .andExpect(jsonPath("$.fields['students[1].studentCode']").exists()).andExpect(jsonPath("$.fields['students[0].studentCode']").doesNotExist())
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE username IN ('nv1', 'nv2')", Long::class.java)).isZero()
    }
}
