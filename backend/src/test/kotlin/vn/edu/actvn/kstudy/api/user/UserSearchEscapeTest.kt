package vn.edu.actvn.kstudy.api.user

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest

// X5 (bước 12, sửa lần 6): ký tự đại diện của LIKE trong ô tìm kiếm của admin (`%`, `_`, `\`) phải được coi là ký tự thường. Không phải SQL injection (giá trị vẫn là tham số),
// nhưng q="_" từng khớp MỌI người dùng và q kết thúc bằng `\` làm LIKE của Postgres báo lỗi (500).
class UserSearchEscapeTest : IntegrationTest() {
    private lateinit var admin: String

    @BeforeEach
    fun setUp() {
        createUser("admin", Role.ADMIN)
        createUser("alice", Role.STUDENT, "SE1")
        createUser("bob", Role.STUDENT, "SE2")
        createUser("x_y", Role.STUDENT, "SE3")      // có dấu gạch dưới thật
        createUser("p50%", Role.STUDENT, "SE4")     // có dấu phần trăm thật
        createUser("back\\slash", Role.STUDENT, "SE5") // có dấu gạch chéo ngược thật
        admin = login("admin")
    }

    private fun search(q: String, role: String? = null): List<String> {
        val req = MockMvcRequestBuilders.get("/api/admin/users").param("q", q).header("Authorization", "Bearer $admin")
        if (role != null) req.param("role", role)
        val result = mockMvc.perform(req).andExpect(status().isOk)
        return json<List<String>>(result, "$[*].username")
    }

    @Test
    fun `X5 q la dau gach duoi chi khop username co gach duoi that, khong tra moi nguoi dung`() {
        assertThat(search("_")).containsExactly("x_y")
        assertThat(search("_", role = "STUDENT")).containsExactly("x_y")
    }

    @Test
    fun `X5 q la dau phan tram chi khop ky tu phan tram that`() {
        assertThat(search("%")).containsExactly("p50%")
        assertThat(search("50%")).containsExactly("p50%")
    }

    @Test
    fun `X5 q la dau gach cheo nguoc khong gay loi 500 va khop ky tu that`() {
        assertThat(search("\\")).containsExactly("back\\slash")
        assertThat(search("k\\s")).containsExactly("back\\slash")
    }

    @Test
    fun `X5 tim kiem thuong van hoat dong, khong phan biet hoa thuong`() {
        assertThat(search("ALI")).containsExactly("alice")
        assertThat(search("x_")).containsExactly("x_y")
    }
}
