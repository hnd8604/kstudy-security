package vn.edu.actvn.kstudy.api.user

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.classroom.ClassMember
import vn.edu.actvn.kstudy.api.classroom.ClassMemberRepository
import vn.edu.actvn.kstudy.api.classroom.CourseClass
import vn.edu.actvn.kstudy.api.classroom.CourseClassRepository
import vn.edu.actvn.kstudy.api.audit.AuditService

// Bước 15: nhập hàng loạt sinh viên (tất cả hoặc không) và thống kê admin. Giới hạn 3 lần/phút/admin: UserImportRateLimitTest.
class UserImportTest : IntegrationTest() {
    @Autowired lateinit var classes: CourseClassRepository
    @Autowired lateinit var members: ClassMemberRepository
    @Autowired lateinit var auditService: AuditService

    private lateinit var admin: String
    private lateinit var student: String
    private lateinit var teacher: String
    private var classId = 0L

    @BeforeEach
    fun setUp() {
        createUser("admin", Role.ADMIN)
        val gv = createUser("gv01", Role.TEACHER)
        createUser("sv00", Role.STUDENT, "AT000")
        classId = classes.save(CourseClass("AT18A", "2026-2027", "301", gv.id!!, clock.instant(), schedule = ALL_WEEK_SCHEDULE)).id!!
        admin = login("admin"); student = login("sv00"); teacher = login("gv01")
    }

    private fun row(i: Int, extra: Map<String, Any?> = emptyMap()) = mapOf(
        "username" to "imp$i", "fullName" to "Sinh viên $i", "studentCode" to "IM$i", "email" to "imp$i@example.com", "phone" to "09123456${10 + i}",
        "gender" to "FEMALE", "dateOfBirth" to "2003-0${1 + i % 9}-15", "address" to "Hà Nội $i", "major" to "ATTT", "className" to "AT19A",
    ) + extra

    private fun userCount() = jdbc.queryForObject("SELECT count(*) FROM users", Long::class.java)!!

    @Test
    fun `nhap thanh cong tao sinh vien kem mat khau tam, them vao lop, ghi audit khong co mat khau`() {
        val r = post("/api/admin/users/import", mapOf("students" to listOf(row(1), row(2)), "classId" to classId), admin)
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.created.length()").value(2))
            .andExpect(jsonPath("$.created[0].user.username").value("imp1"))
            .andExpect(jsonPath("$.created[0].user.role").value("STUDENT"))
            .andExpect(jsonPath("$.created[0].user.mustChangePassword").value(true))
            .andExpect(jsonPath("$.created[0].user.major").value("ATTT"))
            .andExpect(jsonPath("$.created[0].temporaryPassword").isString)
        val pw1: String = json(r, "$.created[0].temporaryPassword")
        val pw2: String = json(r, "$.created[1].temporaryPassword")
        assertThat(pw1).isNotEqualTo(pw2).hasSizeGreaterThanOrEqualTo(10)
        assertThat(userCount()).isEqualTo(5)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM class_members WHERE class_id = ?", Long::class.java, classId)).isEqualTo(2)
        // DB: mật khẩu chỉ lưu băm; ngày sinh/địa chỉ/email mã hóa
        assertThat(jdbc.queryForObject("SELECT password_hash FROM users WHERE username = 'imp1'", String::class.java)).startsWith("$2").doesNotContain(pw1)
        assertThat(jdbc.queryForObject("SELECT date_of_birth_enc FROM users WHERE username = 'imp1'", String::class.java)).startsWith("v1:")
        assertThat(jdbc.queryForObject("SELECT address_enc FROM users WHERE username = 'imp1'", String::class.java)).startsWith("v1:").doesNotContain("Hà Nội")
        // Mật khẩu tạm đăng nhập được
        post("/api/auth/login", mapOf("username" to "imp1", "password" to pw1)).andExpect(status().isOk).andExpect(jsonPath("$.accessToken").exists())
        // Audit: số lượng + lớp, không có mật khẩu/tên
        val details = jdbc.queryForObject("SELECT details FROM audit_logs WHERE action = 'USERS_IMPORTED'", String::class.java)!!
        assertThat(details).contains("\"count\":2").contains("\"classId\":$classId").doesNotContain(pw1, pw2, "imp1", "IM1", "example.com")
        assertThat(auditService.verifyChain().valid).isTrue()
    }

    @Test
    fun `nhap khong kem lop thi khong them thanh vien`() {
        post("/api/admin/users/import", mapOf("students" to listOf(row(1))), admin).andExpect(status().isCreated)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM class_members", Long::class.java)).isZero()
    }

    @Test
    fun `trung trong chinh tep la 409 IMPORT_CONFLICT va khong tao tai khoan nao`() {
        val rows = listOf(row(1), row(2), row(3, mapOf("username" to "imp1", "studentCode" to "IM2", "email" to "IMP2@example.com")))
        val before = userCount()
        post("/api/admin/users/import", mapOf("students" to rows, "classId" to classId), admin)
            .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("IMPORT_CONFLICT"))
            .andExpect(jsonPath("$.fields['students[2].username']").exists())
            .andExpect(jsonPath("$.fields['students[2].studentCode']").exists())
            .andExpect(jsonPath("$.fields['students[2].email']").exists())
            .andExpect(jsonPath("$.fields['students[0].username']").doesNotExist())
        assertThat(userCount()).isEqualTo(before)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM class_members", Long::class.java)).isZero()
        assertThat(auditActions()).doesNotContain("USERS_IMPORTED")
    }

    @Test
    fun `trung voi co so du lieu la 409 IMPORT_CONFLICT dung dong va khong tao tai khoan nao, ke ca cac dong hop le`() {
        val taken = createUser("da.co", Role.STUDENT, "DACO")
        put("/api/admin/users/${taken.id}", mapOf("fullName" to "Đã có", "studentCode" to "DACO", "email" to "da.co@example.com"), admin).andExpect(status().isOk)
        val before = userCount()
        val rows = listOf(row(1), row(2, mapOf("username" to "da.co")), row(3, mapOf("studentCode" to "DACO")), row(4, mapOf("email" to "Da.Co@Example.com")), row(5))
        post("/api/admin/users/import", mapOf("students" to rows), admin)
            .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("IMPORT_CONFLICT"))
            .andExpect(jsonPath("$.fields['students[1].username']").exists())
            .andExpect(jsonPath("$.fields['students[2].studentCode']").exists())
            .andExpect(jsonPath("$.fields['students[3].email']").exists())
        assertThat(userCount()).isEqualTo(before)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE username IN ('imp1', 'imp5')", Long::class.java)).isZero()
    }

    @Test
    fun `qua 200 dong la 400 IMPORT_TOO_LARGE, dung 200 dong duoc nhan (toi buoc kiem trung)`() {
        val many = (1..201).map { row(it) }
        post("/api/admin/users/import", mapOf("students" to many), admin).andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("IMPORT_TOO_LARGE"))
        assertThat(userCount()).isEqualTo(3)
        // 200 dòng không bị chặn vì số dòng: dòng cuối trùng sinh viên có sẵn nên dừng ở 409 (không tốn bcrypt)
        val rows = (1..199).map { row(it) } + row(200, mapOf("studentCode" to "AT000"))
        post("/api/admin/users/import", mapOf("students" to rows), admin).andExpect(status().isConflict)
            .andExpect(jsonPath("$.fields['students[199].studentCode']").exists())
        assertThat(userCount()).isEqualTo(3)
    }

    @Test
    fun `du lieu dong sai la 400 VALIDATION_FAILED voi truong dang students-i-field, danh sach rong la 400`() {
        post("/api/admin/users/import", mapOf("students" to listOf(row(1), row(2, mapOf("username" to "Viết Hoa!", "dateOfBirth" to "2999-01-01")))), admin)
            .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
            .andExpect(jsonPath("$.fields['students[1].username']").exists()).andExpect(jsonPath("$.fields['students[1].dateOfBirth']").exists())
        post("/api/admin/users/import", mapOf("students" to emptyList<Any>()), admin).andExpect(status().isBadRequest)
        post("/api/admin/users/import", mapOf("students" to listOf(row(1, mapOf("studentCode" to "")))), admin).andExpect(status().isBadRequest)
        post("/api/admin/users/import", mapOf("students" to listOf(row(1, mapOf("fullName" to "a\u0000b")))), admin).andExpect(status().isBadRequest)
        assertThat(userCount()).isEqualTo(3)
    }

    @Test
    fun `lop khong ton tai hoac da xoa mem thi 404 va khong tao gi`() {
        post("/api/admin/users/import", mapOf("students" to listOf(row(1)), "classId" to 99999), admin).andExpect(status().isNotFound)
        jdbc.update("UPDATE classes SET archived_at = now() WHERE id = ?", classId)
        post("/api/admin/users/import", mapOf("students" to listOf(row(1)), "classId" to classId), admin).andExpect(status().isNotFound)
        assertThat(userCount()).isEqualTo(3)
    }

    @Test
    fun `sinh vien va giang vien goi import la 403, khong tao gi`() {
        post("/api/admin/users/import", mapOf("students" to listOf(row(1))), student).andExpect(status().isForbidden)
        post("/api/admin/users/import", mapOf("students" to listOf(row(1))), teacher).andExpect(status().isForbidden)
        post("/api/admin/users/import", mapOf("students" to listOf(row(1)))).andExpect(status().isUnauthorized)
        assertThat(userCount()).isEqualTo(3)
    }

    // ---------------- thống kê ----------------

    @Test
    fun `thong ke admin chi dem tai khoan dang bat, lop chua xoa va phien dang mo`() {
        val s1 = createUser("sv01", Role.STUDENT, "AT1")
        val s2 = createUser("sv02", Role.STUDENT, "AT2")
        createUser("gv02", Role.TEACHER)
        members.saveAll(listOf(ClassMember(classId, s1.id!!), ClassMember(classId, s2.id!!)))
        jdbc.update("UPDATE users SET enabled = FALSE WHERE id = ?", s2.id)
        val archivedClass = classes.save(CourseClass("CU", "2025-2026", "1", users.findByUsername("gv01")!!.id!!, clock.instant(), schedule = ALL_WEEK_SCHEDULE)).id!!
        jdbc.update("UPDATE classes SET archived_at = now() WHERE id = ?", archivedClass)
        post("/api/classes/$classId/sessions", mapOf("durationMinutes" to 15, "requireLocation" to false), teacher).andExpect(status().isCreated)

        val r = get("/api/admin/stats", admin).andExpect(status().isOk)
            .andExpect(jsonPath("$.students").value(2)) // sv00, sv01 (sv02 đã khóa)
            .andExpect(jsonPath("$.teachers").value(2))
            .andExpect(jsonPath("$.classes").value(1))
            .andExpect(jsonPath("$.activeSessions.length()").value(1))
            .andExpect(jsonPath("$.activeSessions[0].classId").value(classId))
            .andExpect(jsonPath("$.activeSessions[0].className").value("AT18A"))
            .andExpect(jsonPath("$.activeSessions[0].sessionId").isNumber)
            .andExpect(jsonPath("$.activeSessions[0].openedAt").exists())
        assertThat(r.andReturn().response.contentAsString).doesNotContain("password", "email")
        // Phiên hết hạn (chưa đóng) không còn là "đang mở"
        clock.advance(java.time.Duration.ofMinutes(20))
        get("/api/admin/stats", login("admin")).andExpect(jsonPath("$.activeSessions.length()").value(0))
    }

    @Test
    fun `thong ke chi danh cho admin`() {
        get("/api/admin/stats", student).andExpect(status().isForbidden)
        get("/api/admin/stats", teacher).andExpect(status().isForbidden)
        get("/api/admin/stats").andExpect(status().isUnauthorized)
    }
}
