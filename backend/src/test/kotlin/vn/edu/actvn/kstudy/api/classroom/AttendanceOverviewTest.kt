package vn.edu.actvn.kstudy.api.classroom

import com.jayway.jsonpath.JsonPath
import jakarta.persistence.EntityManagerFactory
import org.assertj.core.api.Assertions.assertThat
import org.hibernate.SessionFactory
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpMethod
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.leave.LeaveAttackTestBase
import vn.edu.actvn.kstudy.api.crypto.CryptoService
import vn.edu.actvn.kstudy.api.user.Role
import org.mockito.ArgumentMatchers
import org.mockito.Mockito
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean

// Bước 16: GET /api/attendance/overview. Khung dữ liệu của LeaveAttackTestBase: lớp A (gv01): sv01, sv02; lớp B (gv02): sv04; sv03 không học lớp nào.
// Mỗi lớp có một phiên đã đóng (thành viên chưa điểm danh thành ABSENT) nên có bản ghi để kiểm phạm vi nhìn thấy.
class AttendanceOverviewTest : LeaveAttackTestBase() {
    @Autowired lateinit var emf: EntityManagerFactory
    @MockitoSpyBean lateinit var crypto: CryptoService

    @BeforeEach
    fun sessions() {
        val a = openSession(classId, teacher)
        post("/api/sessions/$a/close", token = teacher).andExpect(status().isOk)
        val b = openSession(otherClassId, otherTeacher)
        post("/api/sessions/$b/close", token = otherTeacher).andExpect(status().isOk)
    }

    private fun overview(token: String?, query: String = "") = get("/api/attendance/overview$query", token)

    private fun names(res: org.springframework.test.web.servlet.ResultActions): List<String> =
        JsonPath.read(res.andReturn().response.getContentAsString(Charsets.UTF_8), "$.items[*].class.name")

    // ---------------- phạm vi nhìn thấy ----------------

    @Test
    fun `sinh vien chi thay lop cua minh va chi co ban ghi cua minh, khong thay sinh vien khac`() {
        val res = overview(student).andExpect(status().isOk).andExpect(jsonPath("$.totalItems").value(1)).andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].class.id").value(classId)).andExpect(jsonPath("$.items[0].students.length()").value(1))
            .andExpect(jsonPath("$.items[0].students[0].id").value(studentId)).andExpect(jsonPath("$.items[0].sessions.length()").value(1))
            .andExpect(jsonPath("$.items[0].records.length()").value(1)).andExpect(jsonPath("$.items[0].records[0].studentId").value(studentId))
        val body = res.andReturn().response.getContentAsString(Charsets.UTF_8)
        assertThat(body).doesNotContain("sv02", "sv04", "AT18B").doesNotContain("\"studentId\":$classmateId")
        // Sinh viên lớp B chỉ thấy lớp B; sinh viên không học lớp nào: trang rỗng
        assertThat(names(overview(otherStudent))).containsExactly("AT18B")
        overview(outsider).andExpect(status().isOk).andExpect(jsonPath("$.totalItems").value(0)).andExpect(jsonPath("$.items.length()").value(0))
    }

    @Test
    fun `giang vien chi thay lop minh day, day du sinh vien va ban ghi cua lop do`() {
        overview(teacher).andExpect(status().isOk).andExpect(jsonPath("$.totalItems").value(1)).andExpect(jsonPath("$.items[0].class.id").value(classId))
            .andExpect(jsonPath("$.items[0].students.length()").value(2)).andExpect(jsonPath("$.items[0].records.length()").value(2))
        assertThat(names(overview(otherTeacher))).containsExactly("AT18B")
        val body = overview(teacher).andReturn().response.getContentAsString(Charsets.UTF_8)
        assertThat(body).doesNotContain("AT18B", "sv04")
    }

    @Test
    fun `admin thay moi lop chua xoa, sap theo ten`() {
        overview(admin).andExpect(status().isOk).andExpect(jsonPath("$.totalItems").value(2))
        assertThat(names(overview(admin))).containsExactly("AT18A", "AT18B")
    }

    @Test
    fun `lop da xoa mem khong xuat hien o bat ky vai tro nao, tong so giam theo`() {
        call(HttpMethod.DELETE, "/api/admin/classes/$otherClassId", admin).andExpect(status().isNoContent)
        assertThat(names(overview(admin))).containsExactly("AT18A")
        overview(admin).andExpect(jsonPath("$.totalItems").value(1))
        overview(otherTeacher).andExpect(status().isOk).andExpect(jsonPath("$.totalItems").value(0)).andExpect(jsonPath("$.items.length()").value(0))
        overview(otherStudent).andExpect(status().isOk).andExpect(jsonPath("$.totalItems").value(0))
        // Lớp còn lại không bị ảnh hưởng, và truy cập thẳng lớp đã xóa vẫn 404
        assertThat(names(overview(student))).containsExactly("AT18A")
        get("/api/classes/$otherClassId/attendance", otherStudent).andExpect(status().isNotFound)
    }

    @Test
    fun `khong co token thi 401`() {
        overview(null).andExpect(status().isUnauthorized)
    }

    @Test
    fun `moi phan tu giong het GET classes id attendance cua cung nguoi goi`() {
        for (token in listOf(student, teacher, admin)) {
            val ov = JsonPath.parse(overview(token).andReturn().response.getContentAsString(Charsets.UTF_8))
            val ids = ov.read<List<Int>>("$.items[*].class.id")
            assertThat(ids).isNotEmpty()
            ids.forEachIndexed { i, id ->
                val single = get("/api/classes/$id/attendance", token).andExpect(status().isOk).andReturn().response.getContentAsString(Charsets.UTF_8)
                assertThat(ov.read<Map<String, Any?>>("$.items[$i]")).isEqualTo(JsonPath.read<Map<String, Any?>>(single, "$"))
            }
        }
    }

    // ---------------- phân trang ----------------

    private fun addClasses(n: Int) {
        val gv = users.findByUsername("gv01")!!.id!!
        repeat(n) { i ->
            val c = classes.save(CourseClass("Lop %02d".format(i), "2026-2027", "1", gv, clock.instant(), schedule = ALL_WEEK_SCHEDULE))
            members.save(ClassMember(c.id!!, studentId))
        }
    }

    @Test
    fun `tran size theo vai tro - admin va giang vien toi da 10 (size 50 bi ke ve 10, phan trang theo size da ke), sinh vien giu 50`() {
        addClasses(60) // admin: 62 lớp; sinh viên sv01: 61 lớp (lớp A + 60 lớp mới); gv01: 61 lớp
        // Admin: mặc định 20 bị kẹp về 10; size=50 và size=500 cũng về 10; trang tính theo size đã kẹp
        overview(admin).andExpect(status().isOk).andExpect(jsonPath("$.size").value(10)).andExpect(jsonPath("$.items.length()").value(10))
            .andExpect(jsonPath("$.page").value(0)).andExpect(jsonPath("$.totalItems").value(62))
        overview(admin, "?size=50").andExpect(jsonPath("$.size").value(10)).andExpect(jsonPath("$.items.length()").value(10))
        overview(admin, "?size=500&page=6").andExpect(jsonPath("$.size").value(10)).andExpect(jsonPath("$.page").value(6)).andExpect(jsonPath("$.items.length()").value(2))
        overview(admin, "?size=50&page=7").andExpect(jsonPath("$.items.length()").value(0))
        // Giảng viên cũng 10
        overview(teacher, "?size=50").andExpect(jsonPath("$.size").value(10)).andExpect(jsonPath("$.items.length()").value(10)).andExpect(jsonPath("$.totalItems").value(61))
        // Sinh viên: giữ 50 (chỉ có dữ liệu của mình)
        overview(student, "?size=50").andExpect(jsonPath("$.size").value(50)).andExpect(jsonPath("$.items.length()").value(50)).andExpect(jsonPath("$.totalItems").value(61))
        overview(student, "?size=500").andExpect(jsonPath("$.size").value(50)).andExpect(jsonPath("$.items.length()").value(50))
        overview(student).andExpect(jsonPath("$.size").value(20)).andExpect(jsonPath("$.items.length()").value(20))
        overview(student, "?size=50&page=1").andExpect(jsonPath("$.items.length()").value(11))
    }

    @Test
    fun `size nho hon 1 ve 1, trang am ve 0, trang qua lon la 400 INVALID_PAGE`() {
        addClasses(12)
        overview(admin, "?size=0").andExpect(jsonPath("$.size").value(1)).andExpect(jsonPath("$.items.length()").value(1))
        overview(admin, "?size=-5&page=-3").andExpect(status().isOk).andExpect(jsonPath("$.page").value(0)).andExpect(jsonPath("$.size").value(1))
        overview(admin, "?page=10001").andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_PAGE"))
        overview(admin, "?page=abc").andExpect(status().isBadRequest)
        overview(admin, "?page=999999999999").andExpect(status().isBadRequest)
        overview(admin, "?page=5000").andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(0))
    }

    @Test
    fun `cac trang khong chong lan va hop lai du moi lop dung mot lan`() {
        addClasses(30) // admin: 32 lớp
        val seen = (0..3).flatMap { p ->
            JsonPath.read<List<Int>>(overview(admin, "?size=10&page=$p").andReturn().response.getContentAsString(Charsets.UTF_8), "$.items[*].class.id")
        }
        assertThat(seen).hasSize(32).doesNotHaveDuplicates()
        assertThat(seen.map { it.toLong() }.toSet()).isEqualTo(jdbc.queryForList("SELECT id FROM classes", Long::class.java).toSet())
    }

    @Test
    fun `so truy van trong mot trang khong phu thuoc so lop (khong N+1)`() {
        addClasses(30)
        val stats = emf.unwrap(SessionFactory::class.java).statistics
        stats.isStatisticsEnabled = true
        try {
            fun statements(token: String, size: Int): Long {
                overview(token, "?size=$size") // làm nóng
                stats.clear()
                overview(token, "?size=$size").andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(size))
                return stats.prepareStatementCount
            }
            // Cùng trang ĐẦY (cùng chạy truy vấn đếm) nhưng số lớp khác nhau
            // Admin trần 10 lớp/trang, sinh viên 50: so trang nhỏ với trang lớn nhất mỗi vai trò (cùng trang ĐẦY nên cùng chạy truy vấn đếm)
            for ((token, bigSize) in listOf(admin to 10, student to 25)) {
                val small = statements(token, 2)
                val big = statements(token, bigSize)
                assertThat(big).describedAs("$bigSize lớp phải dùng đúng số truy vấn như 2 lớp").isEqualTo(small)
                assertThat(big).isLessThan(15)
            }
        } finally {
            stats.isStatisticsEnabled = false
        }
    }

    // ---------------- projection nhẹ ----------------

    @Test
    fun `danh sach sinh vien va ten giang vien lay bang projection, khong giai ma email dien thoai ngay sinh dia chi`() {
        // Cho mọi sinh viên/giảng viên có dữ liệu mã hóa, rồi kiểm không có lần giải mã nào trong lúc gọi overview và dữ liệu điểm danh theo lớp
        for (u in users.findAll()) {
            u.email = "${u.username}@example.com"; u.phone = "0912345678"; u.address = "Hà Nội"; u.dateOfBirth = java.time.LocalDate.of(2003, 5, 6)
            users.save(u)
        }
        Mockito.clearInvocations(crypto)
        for (token in listOf(admin, teacher, student)) {
            overview(token).andExpect(status().isOk)
            get("/api/classes/$classId/attendance", token).andExpect(status().isOk)
        }
        Mockito.verify(crypto, Mockito.never()).decrypt(ArgumentMatchers.anyString())
        // Phản hồi vẫn đủ dữ liệu hiển thị
        overview(teacher).andExpect(jsonPath("$.items[0].students[0].username").value("sv01")).andExpect(jsonPath("$.items[0].students[0].fullName").exists())
            .andExpect(jsonPath("$.items[0].class.teacherName").exists())
    }
}
