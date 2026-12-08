package vn.edu.actvn.kstudy.api.user

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.core.io.ClassPathResource
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest

// Bước 16: mã sinh viên không phân biệt hoa/thường. Server chuẩn hóa về CHỮ HOA ở mọi đường ghi (tạo, admin PUT, import); trùng khác hoa/thường là 409;
// chỉ mục duy nhất trên upper(student_code) (V9) chặn cả đường ghi quên chuẩn hóa. Test cuối chạy lại các câu lệnh dữ liệu của V9 trên dữ liệu cũ bị trùng.
class StudentCodeCaseTest : IntegrationTest() {
    private lateinit var admin: String

    @BeforeEach
    fun setUp() {
        createUser("admin", Role.ADMIN)
        admin = login("admin")
    }

    private fun create(username: String, code: String?, role: String = "STUDENT") = post(
        "/api/admin/users", mapOf("username" to username, "role" to role, "fullName" to "Sinh Viên $username", "studentCode" to code), admin,
    )

    private fun importRows(vararg codes: Pair<String, String>) = post(
        "/api/admin/users/import",
        mapOf("students" to codes.map { (u, c) -> mapOf("username" to u, "fullName" to "Nhập $u", "studentCode" to c) }),
        admin,
    )

    private fun codeOf(username: String) = jdbc.queryForObject("SELECT student_code FROM users WHERE username = ?", String::class.java, username)

    // ---------------- tạo ----------------

    @Test
    fun `tao tai khoan voi ma viet thuong thi luu va tra ve chu hoa`() {
        create("sv01", "at1801").andExpect(status().isCreated).andExpect(jsonPath("$.user.studentCode").value("AT1801"))
        assertThat(codeOf("sv01")).isEqualTo("AT1801")
    }

    @Test
    fun `tao tai khoan voi ma trung khac hoa thuong la 409 STUDENT_CODE_TAKEN, theo ca hai chieu`() {
        create("sv01", "AT1801").andExpect(status().isCreated)
        create("sv02", "at1801").andExpect(status().isConflict).andExpect(jsonPath("$.code").value("STUDENT_CODE_TAKEN"))
        create("sv03", "At1801").andExpect(status().isConflict).andExpect(jsonPath("$.code").value("STUDENT_CODE_TAKEN"))
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE username IN ('sv02', 'sv03')", Long::class.java)).isZero()
    }

    // ---------------- sửa ----------------

    @Test
    fun `admin sua ma sang ma trung khac hoa thuong la 409 DUPLICATE_STUDENT_CODE, sua ve chinh ma cua minh khac hoa thuong thi khong doi gi`() {
        create("sv01", "AT1801").andExpect(status().isCreated)
        val second = json<Int>(create("sv02", "AT1802").andExpect(status().isCreated), "$.user.id")
        val first = users.findByUsername("sv01")!!.id!!
        fun body(code: String) = mapOf("fullName" to "Sinh Viên", "studentCode" to code)
        put("/api/admin/users/$second", body("at1801"), admin).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("DUPLICATE_STUDENT_CODE"))
        assertThat(codeOf("sv02")).isEqualTo("AT1802")
        // Sửa mã thành chữ thường của chính mình: chuẩn hóa về cùng giá trị, không phải xung đột và không ghi audit trường studentCode
        put("/api/admin/users/$first", body("at1801").plus("fullName" to "Sinh Viên sv01"), admin).andExpect(status().isOk).andExpect(jsonPath("$.studentCode").value("AT1801"))
        val details = jdbc.queryForList("SELECT details FROM audit_logs WHERE action = 'USER_UPDATED'", String::class.java)
        assertThat(details.joinToString()).doesNotContain("studentCode")
        // Đổi sang mã mới viết thường: lưu chữ hoa
        put("/api/admin/users/$second", body("at1899"), admin).andExpect(status().isOk).andExpect(jsonPath("$.studentCode").value("AT1899"))
        assertThat(codeOf("sv02")).isEqualTo("AT1899")
    }

    // ---------------- import ----------------

    @Test
    fun `import voi ma trung DB khac hoa thuong la 409 IMPORT_CONFLICT dung dong, khong tao tai khoan nao`() {
        create("sv01", "AT1801").andExpect(status().isCreated)
        importRows("nv1" to "AT1900", "nv2" to "at1801").andExpect(status().isConflict).andExpect(jsonPath("$.code").value("IMPORT_CONFLICT"))
            .andExpect(jsonPath("$.fields['students[1].studentCode']").exists()).andExpect(jsonPath("$.fields['students[0].studentCode']").doesNotExist())
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE username IN ('nv1', 'nv2')", Long::class.java)).isZero()
    }

    @Test
    fun `import voi hai dong trung nhau khac hoa thuong trong cung tep la 409 o dong sau`() {
        importRows("nv1" to "xy100", "nv2" to "XY100", "nv3" to "Xy100").andExpect(status().isConflict).andExpect(jsonPath("$.code").value("IMPORT_CONFLICT"))
            .andExpect(jsonPath("$.fields['students[1].studentCode']").exists()).andExpect(jsonPath("$.fields['students[2].studentCode']").exists())
            .andExpect(jsonPath("$.fields['students[0].studentCode']").doesNotExist())
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE username LIKE 'nv%'", Long::class.java)).isZero()
    }

    @Test
    fun `import thanh cong luu ma chu hoa`() {
        importRows("nv1" to "ab100", "nv2" to "Cd200").andExpect(status().isCreated).andExpect(jsonPath("$.created[0].user.studentCode").value("AB100"))
        assertThat(codeOf("nv1")).isEqualTo("AB100")
        assertThat(codeOf("nv2")).isEqualTo("CD200")
    }

    // ---------------- chỉ mục duy nhất (V9) ----------------

    @Test
    fun `chi muc duy nhat tren upper(student_code) chan ca ghi truc tiep khac hoa thuong`() {
        createUser("sv01", Role.STUDENT, "AT7")
        val ex = org.junit.jupiter.api.assertThrows<DataIntegrityViolationException> {
            jdbc.update("INSERT INTO users (username, password_hash, role, full_name, student_code, created_at) VALUES ('sv02', 'x', 'STUDENT', 'X', 'at7', now())")
        }
        assertThat(ex.message).contains("uq_users_student_code_upper")
    }

    @Test
    fun `V9 dua du lieu cu ve chu hoa, ban trung khac hoa thuong chi giu ma cua id nho nhat, cac ban con lai bi NULL`() {
        // Dựng dữ liệu cũ (trước V9): bỏ chỉ mục mới, chèn các mã trùng khi bỏ hoa/thường (UNIQUE của V1 phân biệt hoa/thường nên cho phép)
        jdbc.execute("DROP INDEX uq_users_student_code_upper")
        jdbc.update("DELETE FROM student_code_conflicts") // bảng không nằm trong danh sách TRUNCATE của test
        fun insert(username: String, code: String?) =
            jdbc.update("INSERT INTO users (username, password_hash, role, full_name, student_code, created_at) VALUES (?, 'x', 'STUDENT', 'X', ?, now())", username, code)
        insert("a1", "at9"); insert("a2", "AT9"); insert("a3", "At9"); insert("b1", "mixed1"); insert("c1", "KEEP2"); insert("d1", null); insert("d2", null)
        // Chạy lại đúng các câu lệnh dữ liệu và chỉ mục của V9 (bỏ dòng chú thích và câu ALTER TABLE/UPDATE hạn mật khẩu)
        val sql = ClassPathResource("db/migration/V9__step16_temp_password_expiry_student_code.sql").inputStream.use { String(it.readAllBytes(), Charsets.UTF_8) }
        val statements = sql.lines().filterNot { it.trimStart().startsWith("--") }.joinToString("\n").split(";").map { it.trim() }
            .filter { it.startsWith("INSERT INTO student_code_conflicts") || it.startsWith("UPDATE users SET student_code") || it.startsWith("CREATE UNIQUE INDEX") }
        assertThat(statements).hasSize(4) // ghi lại mã bị gỡ, đặt NULL bản trùng, chuẩn hóa chữ hoa, tạo chỉ mục
        statements.forEach(jdbc::execute)

        assertThat(codeOf("a1")).describedAs("id nhỏ nhất giữ mã (đã chữ hoa)").isEqualTo("AT9")
        assertThat(codeOf("a2")).isNull()
        assertThat(codeOf("a3")).isNull()
        assertThat(codeOf("b1")).isEqualTo("MIXED1")
        assertThat(codeOf("c1")).isEqualTo("KEEP2")
        assertThat(codeOf("d1")).isNull()
        // Mã bị gỡ được lưu lại để admin nhập lại: đúng hai bản a2, a3 (mã gốc, có phân biệt hoa/thường), không có bản giữ mã
        val saved = jdbc.queryForList("SELECT user_id, old_code FROM student_code_conflicts ORDER BY user_id")
        assertThat(saved.map { it["old_code"] }).containsExactly("AT9", "At9")
        val ids = listOf("a2", "a3").map { jdbc.queryForObject("SELECT id FROM users WHERE username = ?", Long::class.java, it) }
        assertThat(saved.map { (it["user_id"] as Number).toLong() }).containsExactlyElementsOf(ids)
        // Chỉ mục đã được tạo lại: hai tài khoản không mã (NULL) vẫn cùng tồn tại, mã trùng thì bị chặn
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_indexes WHERE indexname = 'uq_users_student_code_upper'", Long::class.java)).isEqualTo(1)
    }
}
