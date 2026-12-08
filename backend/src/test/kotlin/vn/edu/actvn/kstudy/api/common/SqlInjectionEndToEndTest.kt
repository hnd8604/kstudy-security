package vn.edu.actvn.kstudy.api.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.user.Role

// Chuỗi SQL injection đi qua các endpoint THẬT (tìm kiếm có `q` ghép vào LIKE, đăng nhập, tạo lớp, thân JSON) phải chỉ là dữ liệu: không đổi kết quả truy vấn (không trả mọi dòng),
// không làm hỏng/xóa bảng, không 500, không lộ SQL trong thông báo lỗi. Truy vấn của ta toàn tham số hóa (Spring Data/JPQL có tham số); test này chứng minh bằng hành vi.
class SqlInjectionEndToEndTest : IntegrationTest() {
    private val payloads = listOf(
        "' OR '1'='1", "' OR 1=1 --", "\" OR \"\"=\"", "'; DROP TABLE users; --", "x' UNION SELECT password_hash FROM users --",
        "1; UPDATE users SET role='ADMIN' WHERE username='sv01'", "%' OR '%'='", "\\'; SELECT pg_sleep(5); --", "admin'--",
    )

    private fun tableCount(table: String) = jdbc.queryForObject("SELECT count(*) FROM $table", Long::class.java)!!

    @Test
    fun `tim kiem nguoi dung theo q va role voi chuoi SQL khong tra ve nguoi nao va khong hong bang`() {
        createUser("admin", Role.ADMIN)
        createUser("sv01", Role.STUDENT, "AT1")
        createUser("sv02", Role.STUDENT, "AT2")
        val admin = login("admin")
        val users = tableCount("users")
        // Đối chứng: tìm "sv" khớp đúng 2 sinh viên (xem ghi chú về lỗi GET không có q ở UserSearchWithoutQueryTest)
        val baseline = json<List<Any>>(mockMvc.perform(MockMvcRequestBuilders.get("/api/admin/users").param("q", "sv").header("Authorization", "Bearer $admin")).andExpect(status().isOk), "$").size
        assertThat(baseline).isEqualTo(2)
        payloads.forEach { payload ->
            val r = mockMvc.perform(MockMvcRequestBuilders.get("/api/admin/users").param("q", payload).header("Authorization", "Bearer $admin")).andReturn().response
            assertThat(r.status).describedAs("q=$payload -> ${r.contentAsString}").isIn(200, 400)
            if (r.status == 200) assertThat(com.jayway.jsonpath.JsonPath.read<List<Any>>(r.contentAsString, "$")).describedAs("q=$payload không được khớp mọi dòng").isEmpty()
            assertThat(r.contentAsString.lowercase()).doesNotContain("syntax", "postgres", "select ", "sqlstate", "hibernate")
        }
        assertThat(tableCount("users")).describedAs("bảng users còn nguyên").isEqualTo(users)
        assertThat(jdbc.queryForObject("SELECT role FROM users WHERE username = 'sv01'", String::class.java)).describedAs("không bị nâng quyền").isEqualTo("STUDENT")
    }

    @Test
    fun `dang nhap voi ten dang nhap va mat khau la chuoi SQL bi tu choi 401 hoac 400, khong vao duoc, khong 500`() {
        createUser("sv01", Role.STUDENT, "AT1")
        payloads.forEach { payload ->
            val asUser = post("/api/auth/login", mapOf("username" to payload, "password" to "Matkhau123")).andReturn().response
            assertThat(asUser.status).describedAs("username=$payload -> ${asUser.contentAsString}").isIn(400, 401)
            val asPassword = post("/api/auth/login", mapOf("username" to "sv01", "password" to payload)).andReturn().response
            assertThat(asPassword.status).describedAs("password=$payload").isEqualTo(401)
            assertThat(asUser.contentAsString + asPassword.contentAsString).doesNotContain("accessToken")
        }
        assertThat(tableCount("users")).isEqualTo(1)
        // Các lần sai mật khẩu bằng chuỗi SQL được tính như mọi lần sai khác (sau 5 lần tài khoản bị khóa): đó là hành vi đúng, không phải lỗi của test
        assertThat(jdbc.queryForObject("SELECT locked_until IS NOT NULL FROM users WHERE username = 'sv01'", Boolean::class.java)).isTrue()
    }

    @Test
    fun `tao lop va ghi thong tin voi chuoi SQL luu nguyen van nhu du lieu, khong thuc thi`() {
        createUser("admin", Role.ADMIN)
        val admin = login("admin")
        val name = "Lop'); DROP TABLE classes; --"
        val teacher = createUser("gv01", Role.TEACHER)
        post("/api/admin/classes", mapOf("name" to name, "academicYear" to "2026-2027", "room" to "301", "teacherId" to teacher.id, "schedule" to "Thứ 2 (07:30-09:00)"), admin).andExpect(status().isCreated)
        assertThat(jdbc.queryForObject("SELECT name FROM classes", String::class.java)).isEqualTo(name)
        assertThat(tableCount("classes")).isEqualTo(1)
        // Thân JSON có trường lạ chứa SQL: bị bỏ qua, không ảnh hưởng
        post("/api/auth/login", mapOf("username" to "x", "password" to "y", "role" to "ADMIN'; --")).andExpect(status().isUnauthorized)
    }
}

// F1 (bước 10): GET /api/admin/users KHÔNG có q (hoặc q rỗng/toàn khoảng trắng, hoặc chỉ có role) từng trả 500 INTERNAL_ERROR vì UserRepository.search dùng
// `(:q is null or lower(u.username) like lower(concat('%', :q, '%')))`: q = null Hibernate gửi tham số kiểu bytea ("function lower(bytea) does not exist").
// Đã sửa bằng cách tách thành bốn truy vấn không có tham số null (test từng ĐỎ trước khi sửa: 500 thay vì 200).
class UserSearchWithoutQueryTest : IntegrationTest() {
    private fun list(admin: String, vararg params: Pair<String, String>) =
        mockMvc.perform(
            MockMvcRequestBuilders.get("/api/admin/users").header("Authorization", "Bearer $admin")
                .also { req -> params.forEach { (k, v) -> req.param(k, v) } }
        ).andReturn().response

    private fun usernames(r: org.springframework.mock.web.MockHttpServletResponse): List<String> =
        com.jayway.jsonpath.JsonPath.read(r.contentAsString, "$[*].username")

    @Test
    fun `liet ke nguoi dung khong co tu khoa q tra 200 voi moi nguoi dung`() {
        createUser("admin", Role.ADMIN)
        createUser("sv01", Role.STUDENT, "AT1")
        val admin = login("admin")
        val all = mockMvc.perform(MockMvcRequestBuilders.get("/api/admin/users").header("Authorization", "Bearer $admin")).andReturn().response
        assertThat(all.status).describedAs(all.contentAsString).isEqualTo(200)
        assertThat(com.jayway.jsonpath.JsonPath.read<List<Any>>(all.contentAsString, "$")).hasSize(2)
        val byRole = mockMvc.perform(MockMvcRequestBuilders.get("/api/admin/users").param("role", "STUDENT").header("Authorization", "Bearer $admin")).andReturn().response
        assertThat(byRole.status).describedAs(byRole.contentAsString).isEqualTo(200)
        assertThat(com.jayway.jsonpath.JsonPath.read<List<Any>>(byRole.contentAsString, "$")).hasSize(1)
    }

    @Test
    fun `q rong hoac toan khoang trang coi nhu khong co q, ca bon to hop role va q deu tra 200 dung ket qua`() {
        createUser("admin", Role.ADMIN)
        createUser("gv01", Role.TEACHER)
        createUser("sv01", Role.STUDENT, "AT1")
        createUser("sv02", Role.STUDENT, "AT2")
        val admin = login("admin")
        assertThat(usernames(list(admin, "q" to ""))).hasSize(4)
        assertThat(usernames(list(admin, "q" to "   "))).hasSize(4)
        assertThat(usernames(list(admin, "q" to "", "role" to "STUDENT"))).containsExactly("sv01", "sv02")
        assertThat(usernames(list(admin, "q" to "SV"))).describedAs("không phân biệt hoa thường").containsExactly("sv01", "sv02")
        assertThat(usernames(list(admin, "q" to "sv02", "role" to "STUDENT"))).containsExactly("sv02")
        assertThat(usernames(list(admin, "q" to "sv02", "role" to "TEACHER"))).isEmpty()
        assertThat(usernames(list(admin, "q" to "gv"))).containsExactly("gv01")
        assertThat(list(admin, "role" to "KHONG_CO").status).describedAs("role không hợp lệ không được là 500").isIn(400)
    }
}
