package vn.edu.actvn.kstudy.api.user

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.crypto.CryptoService

// Bước 15: hồ sơ mở rộng (giới tính, ngày sinh, địa chỉ mã hóa; trường học vụ chỉ admin sửa), PUT /api/admin/users/{id}, tạo người dùng với trường mới.
class UserProfileStep15Test : IntegrationTest() {
    @Autowired lateinit var crypto: CryptoService

    private var studentId = 0L
    private var otherStudentId = 0L
    private var teacherId = 0L
    private lateinit var admin: String
    private lateinit var student: String
    private lateinit var otherStudent: String
    private lateinit var teacher: String

    private val dob = "1999-05-20"
    private val address = "Số 141 Chiến Thắng, Tân Triều, Hà Nội"

    @BeforeEach
    fun setUp() {
        createUser("admin", Role.ADMIN)
        studentId = createUser("sv01", Role.STUDENT, "AT1").id!!
        otherStudentId = createUser("sv02", Role.STUDENT, "AT2").id!!
        teacherId = createUser("gv01", Role.TEACHER).id!!
        admin = login("admin"); student = login("sv01"); otherStudent = login("sv02"); teacher = login("gv01")
    }

    private fun count(sql: String, vararg args: Any): Long = jdbc.queryForObject(sql, Long::class.java, *args)!!

    private fun raw(column: String, id: Long): String? = jdbc.queryForObject("SELECT $column FROM users WHERE id = ?", String::class.java, id)

    private fun profile(extra: Map<String, Any?> = emptyMap()) =
        mapOf("fullName" to "Lê Văn An", "email" to "an@example.com", "phone" to "0912345678", "gender" to "MALE", "dateOfBirth" to dob, "address" to address) + extra

    // ---------------- PUT /api/me ----------------

    @Test
    fun `nguoi dung tu sua gioi tinh ngay sinh dia chi, DB luu dang ma hoa AES-GCM`() {
        put("/api/me", profile(), student).andExpect(status().isOk)
            .andExpect(jsonPath("$.gender").value("MALE")).andExpect(jsonPath("$.dateOfBirth").value(dob)).andExpect(jsonPath("$.address").value(address))
        get("/api/me", student).andExpect(jsonPath("$.dateOfBirth").value(dob)).andExpect(jsonPath("$.address").value(address)).andExpect(jsonPath("$.gender").value("MALE"))

        // Đọc cột THÔ bằng JDBC: không có bản rõ, đúng định dạng v1:, giải mã ra đúng giá trị
        val dobRaw = raw("date_of_birth_enc", studentId)!!
        val addressRaw = raw("address_enc", studentId)!!
        assertThat(dobRaw).startsWith("v1:").doesNotContain(dob).isNotEqualTo(dob)
        assertThat(addressRaw).startsWith("v1:").doesNotContain("Chiến Thắng").doesNotContain("Hà Nội")
        assertThat(crypto.decrypt(dobRaw)).isEqualTo(dob)
        assertThat(crypto.decrypt(addressRaw)).isEqualTo(address)
        // Mỗi lần mã hóa dùng IV mới: lưu lại cùng giá trị cho ciphertext khác
        put("/api/me", profile(mapOf("fullName" to "Lê Văn An B")), student).andExpect(status().isOk)
        // (cột không đổi vì giá trị không đổi nên Hibernate không ghi lại; đổi giá trị thì ciphertext mới)
        put("/api/me", profile(mapOf("address" to "Địa chỉ khác")), student).andExpect(status().isOk)
        assertThat(raw("address_enc", studentId)).isNotEqualTo(addressRaw)
        assertThat(jdbc.queryForObject("SELECT gender FROM users WHERE id = ?", String::class.java, studentId)).isEqualTo("MALE")
    }

    @Test
    fun `PUT me chi ghi audit PROFILE_UPDATED cho truong thuc su doi, khong doi gi thi khong ghi`() {
        fun audits() = jdbc.queryForList("SELECT details FROM audit_logs WHERE action = 'PROFILE_UPDATED' ORDER BY id", String::class.java)
        put("/api/me", profile(), student).andExpect(status().isOk)
        val before = audits().size
        // Lượt y hệt: không đổi gì, không audit
        put("/api/me", profile(), student).andExpect(status().isOk)
        assertThat(audits()).hasSize(before)
        // Đổi đúng một trường: audit chỉ có tên trường đó, không có giá trị cá nhân
        put("/api/me", profile(mapOf("phone" to "0987654321")), student).andExpect(status().isOk)
        val last = audits().last()
        assertThat(audits()).hasSize(before + 1)
        assertThat(last).contains("phone").doesNotContain("fullName", "email", "gender", "dateOfBirth", "address", "0987654321")
    }

    @Test
    fun `PUT me bo trong thi xoa gia tri, truong hoc vu bi bo qua, khong tu nang quyen`() {
        put("/api/me", profile(), student).andExpect(status().isOk)
        put(
            "/api/me",
            mapOf(
                "fullName" to "Lê Văn An", "major" to "Hacker", "className" to "LOP-GIA", "department" to "Phòng giả", "degree" to "Tiến sĩ", "subject" to "Môn giả",
                "studentCode" to "HACK999", "role" to "ADMIN", "enabled" to true,
            ),
            student,
        ).andExpect(status().isOk).andExpect(jsonPath("$.dateOfBirth").doesNotExist()).andExpect(jsonPath("$.address").doesNotExist())
            .andExpect(jsonPath("$.major").doesNotExist()).andExpect(jsonPath("$.studentCode").value("AT1")).andExpect(jsonPath("$.role").value("STUDENT"))
        assertThat(raw("date_of_birth_enc", studentId)).isNull()
        assertThat(raw("address_enc", studentId)).isNull()
        assertThat(raw("major", studentId)).isNull()
        assertThat(raw("class_name", studentId)).isNull()
        assertThat(raw("department", studentId)).isNull()
        assertThat(raw("degree", studentId)).isNull()
        assertThat(raw("subject", studentId)).isNull()
        assertThat(raw("student_code", studentId)).isEqualTo("AT1")
    }

    @Test
    fun `PUT me kiem tra ngay sinh, dia chi, gioi tinh`() {
        put("/api/me", profile(mapOf("dateOfBirth" to "2999-01-01")), student).andExpect(status().isBadRequest).andExpect(jsonPath("$.fields.dateOfBirth").exists())
        put("/api/me", profile(mapOf("dateOfBirth" to "1899-12-31")), student).andExpect(status().isBadRequest).andExpect(jsonPath("$.fields.dateOfBirth").exists())
        put("/api/me", profile(mapOf("dateOfBirth" to "1900-01-01")), student).andExpect(status().isBadRequest) // phải SAU 1900-01-01
        put("/api/me", profile(mapOf("dateOfBirth" to "1900-01-02")), student).andExpect(status().isOk)
        put("/api/me", profile(mapOf("dateOfBirth" to "khong-phai-ngay")), student).andExpect(status().isBadRequest)
        put("/api/me", profile(mapOf("address" to "x".repeat(201))), student).andExpect(status().isBadRequest).andExpect(jsonPath("$.fields.address").exists())
        put("/api/me", profile(mapOf("address" to "dòng 1\ndòng 2")), student).andExpect(status().isBadRequest)
        put("/api/me", profile(mapOf("address" to "x\u0000y")), student).andExpect(status().isBadRequest)
        put("/api/me", profile(mapOf("gender" to "ROBOT")), student).andExpect(status().isBadRequest)
        put("/api/me", profile(mapOf("gender" to "FEMALE")), student).andExpect(status().isOk).andExpect(jsonPath("$.gender").value("FEMALE"))
        put("/api/me", profile(mapOf("gender" to "OTHER")), student).andExpect(status().isOk)
    }

    @Test
    fun `nguoi dung khong sua duoc ho so cua nguoi khac qua PUT me, id lay tu token`() {
        put("/api/me", profile(mapOf("id" to otherStudentId, "userId" to otherStudentId)), student).andExpect(status().isOk)
        assertThat(raw("date_of_birth_enc", otherStudentId)).isNull()
        assertThat(raw("date_of_birth_enc", studentId)).isNotNull()
    }

    // ---------------- PUT /api/admin/users/{id} ----------------

    private fun adminBody(extra: Map<String, Any?> = emptyMap()) = mapOf(
        "fullName" to "Lê Văn An (đã sửa)", "studentCode" to "AT100", "email" to "An.New@Example.com", "phone" to "0987654321", "gender" to "MALE",
        "dateOfBirth" to dob, "address" to address, "major" to "An toàn thông tin", "className" to "AT18A", "department" to "Khoa ATTT", "degree" to "Đại học", "subject" to "Mật mã",
    ) + extra

    @Test
    fun `admin sua ho so day du, audit USER_UPDATED chi ghi ten truong khong ghi gia tri ca nhan`() {
        put("/api/admin/users/$studentId", adminBody(), admin).andExpect(status().isOk)
            .andExpect(jsonPath("$.fullName").value("Lê Văn An (đã sửa)")).andExpect(jsonPath("$.studentCode").value("AT100"))
            .andExpect(jsonPath("$.email").value("an.new@example.com")).andExpect(jsonPath("$.major").value("An toàn thông tin"))
            .andExpect(jsonPath("$.className").value("AT18A")).andExpect(jsonPath("$.department").value("Khoa ATTT"))
            .andExpect(jsonPath("$.degree").value("Đại học")).andExpect(jsonPath("$.subject").value("Mật mã"))
            .andExpect(jsonPath("$.dateOfBirth").value(dob)).andExpect(jsonPath("$.address").value(address)).andExpect(jsonPath("$.username").value("sv01"))
        assertThat(raw("date_of_birth_enc", studentId)).startsWith("v1:").doesNotContain(dob)
        assertThat(raw("address_enc", studentId)).startsWith("v1:").doesNotContain("Chiến Thắng")
        assertThat(raw("email_enc", studentId)).startsWith("v1:").doesNotContain("example")
        val details = jdbc.queryForObject("SELECT details FROM audit_logs WHERE action = 'USER_UPDATED'", String::class.java)!!
        assertThat(details).contains("fullName", "studentCode", "email", "dateOfBirth", "address", "major")
        assertThat(details).doesNotContain("Lê Văn An", "AT100", "example.com", dob, "Chiến Thắng", "An toàn thông tin", "0987654321")
        // Không đổi username/role/mật khẩu/token
        assertThat(jdbc.queryForObject("SELECT role FROM users WHERE id = ?", String::class.java, studentId)).isEqualTo("STUDENT")
        get("/api/me", student).andExpect(status().isOk) // token cũ vẫn dùng được: sửa hồ sơ không thu hồi token
    }

    @Test
    fun `admin sua ho so khong doi gi thi khong ghi audit, chi ghi truong da doi`() {
        put("/api/admin/users/$studentId", adminBody(), admin).andExpect(status().isOk)
        val before = count("SELECT count(*) FROM audit_logs WHERE action = 'USER_UPDATED'")
        put("/api/admin/users/$studentId", adminBody(), admin).andExpect(status().isOk)
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'USER_UPDATED'")).isEqualTo(before)
        put("/api/admin/users/$studentId", adminBody(mapOf("major" to "Khác")), admin).andExpect(status().isOk)
        val last = jdbc.queryForList("SELECT details FROM audit_logs WHERE action = 'USER_UPDATED' ORDER BY id DESC", String::class.java).first()
        assertThat(last).contains("major").doesNotContain("fullName", "email")
    }

    @Test
    fun `admin sua trung ma sinh vien hoac email la 409`() {
        put("/api/admin/users/$studentId", adminBody(mapOf("studentCode" to "AT2")), admin).andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("DUPLICATE_STUDENT_CODE"))
        put("/api/admin/users/$otherStudentId", adminBody(mapOf("studentCode" to "AT2", "email" to "an.new@example.com")), admin).andExpect(status().isOk)
        put("/api/admin/users/$studentId", adminBody(mapOf("studentCode" to "AT1", "email" to "AN.NEW@example.com")), admin).andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("DUPLICATE_EMAIL"))
        // Giữ nguyên mã/email của chính mình thì không phải trùng
        put("/api/admin/users/$otherStudentId", adminBody(mapOf("studentCode" to "AT2", "email" to "an.new@example.com")), admin).andExpect(status().isOk)
        assertThat(raw("student_code", studentId)).isEqualTo("AT1")
    }

    @Test
    fun `admin sua ho so quy tac ma sinh vien theo vai tro, id khong ton tai la 404`() {
        put("/api/admin/users/$studentId", adminBody(mapOf("studentCode" to null)), admin).andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("STUDENT_CODE_REQUIRED"))
        put("/api/admin/users/$teacherId", adminBody(mapOf("studentCode" to "GV001")), admin).andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED")).andExpect(jsonPath("$.fields.studentCode").exists())
        put("/api/admin/users/$teacherId", adminBody(mapOf("studentCode" to null, "department" to "Bộ môn A")), admin).andExpect(status().isOk)
            .andExpect(jsonPath("$.department").value("Bộ môn A"))
        put("/api/admin/users/99999", adminBody(), admin).andExpect(status().isNotFound)
        put("/api/admin/users/$studentId", adminBody(mapOf("fullName" to " ")), admin).andExpect(status().isBadRequest)
        put("/api/admin/users/$studentId", adminBody(mapOf("major" to "x".repeat(101))), admin).andExpect(status().isBadRequest)
        put("/api/admin/users/$studentId", adminBody(mapOf("subject" to "a\nb")), admin).andExpect(status().isBadRequest)
        put("/api/admin/users/$studentId", adminBody(mapOf("email" to "khong-phai-email")), admin).andExpect(status().isBadRequest)
    }

    @Test
    fun `sinh vien va giang vien khong goi duoc PUT admin users, 403, du lieu khong doi`() {
        for (token in listOf(student, otherStudent, teacher)) {
            put("/api/admin/users/$studentId", adminBody(), token).andExpect(status().isForbidden)
            put("/api/admin/users/$studentId", adminBody()).andExpect(status().isUnauthorized)
        }
        assertThat(raw("major", studentId)).isNull()
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'USER_UPDATED'")).isZero()
    }

    @Test
    fun `admin tao nguoi dung voi truong ho so moi, luu ma hoa`() {
        val created = post(
            "/api/admin/users",
            mapOf(
                "username" to "sv99", "role" to "STUDENT", "fullName" to "Trần Thị Bình", "studentCode" to "AT99", "gender" to "FEMALE", "dateOfBirth" to "2003-02-01",
                "address" to "Hà Nội", "major" to "ATTT", "className" to "AT19B", "department" to "Khoa A", "degree" to "Đại học", "subject" to "Mạng",
            ),
            admin,
        ).andExpect(status().isCreated).andExpect(jsonPath("$.user.gender").value("FEMALE")).andExpect(jsonPath("$.user.dateOfBirth").value("2003-02-01"))
            .andExpect(jsonPath("$.user.major").value("ATTT")).andExpect(jsonPath("$.user.className").value("AT19B"))
            .andExpect(jsonPath("$.user.address").value("Hà Nội")).andExpect(jsonPath("$.temporaryPassword").exists())
        val id = json<Int>(created, "$.user.id").toLong()
        assertThat(raw("date_of_birth_enc", id)).startsWith("v1:").doesNotContain("2003")
        assertThat(raw("address_enc", id)).startsWith("v1:").doesNotContain("Hà Nội")
        post("/api/admin/users", mapOf("username" to "sv98", "role" to "STUDENT", "fullName" to "A B", "studentCode" to "AT98", "dateOfBirth" to "2999-01-01"), admin)
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `GET admin users tra ca tai khoan da khoa va co truong ho so moi`() {
        put("/api/admin/users/$studentId", adminBody(), admin).andExpect(status().isOk)
        put("/api/admin/users/$studentId/enabled", mapOf("enabled" to false), admin).andExpect(status().isOk)
        val body = get("/api/admin/users?role=STUDENT", admin).andExpect(status().isOk).andReturn().response.contentAsString
        assertThat(com.jayway.jsonpath.JsonPath.read<List<Boolean>>(body, "$[?(@.username=='sv01')].enabled")).containsExactly(false)
        assertThat(com.jayway.jsonpath.JsonPath.read<List<String>>(body, "$[?(@.username=='sv01')].major")).containsExactly("An toàn thông tin")
    }
}
