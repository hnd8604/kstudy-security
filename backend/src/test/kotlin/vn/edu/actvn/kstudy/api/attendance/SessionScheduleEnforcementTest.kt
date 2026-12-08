package vn.edu.actvn.kstudy.api.attendance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.classroom.CourseClass
import vn.edu.actvn.kstudy.api.classroom.CourseClassRepository
import vn.edu.actvn.kstudy.api.user.Role
import java.time.Instant

// Backend tự kiểm giờ học khi mở phiên (client chỉ bật/tắt nút). Đồng hồ test mặc định: thứ Sáu 2026-12-04 09:00 giờ Việt Nam.
class SessionScheduleEnforcementTest : IntegrationTest() {
    @Autowired lateinit var classes: CourseClassRepository

    private var classId = 0L
    private lateinit var teacher: String
    private lateinit var admin: String

    private val body = mapOf("durationMinutes" to 15, "lateAfterMinutes" to 10, "requireLocation" to false, "radiusMeters" to 100)

    @BeforeEach
    fun setUp() {
        val gv = createUser("gv01", Role.TEACHER)
        createUser("admin", Role.ADMIN)
        classId = classes.save(CourseClass("AT18A", "2026-2027", "301", gv.id!!, clock.instant())).id!!
        teacher = login("gv01")
        admin = login("admin")
    }

    private fun setSchedule(schedule: String?, startDate: String? = null, endDate: String? = null) {
        jdbc.update("UPDATE classes SET schedule = ?, start_date = ?::date, end_date = ?::date WHERE id = ?", schedule, startDate, endDate, classId)
    }

    private fun open(token: String = teacher): ResultActions = post("/api/classes/$classId/sessions", body, token)

    private fun sessionCount() = jdbc.queryForObject("SELECT count(*) FROM attendance_sessions", Int::class.java)!!

    private fun expectRejected(result: ResultActions) {
        result.andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("OUTSIDE_SCHEDULE"))
            .andExpect(jsonPath("$.message").value("Chỉ được mở phiên điểm danh trong giờ học của lớp"))
        assertThat(sessionCount()).isZero()
    }

    private fun setNow(instant: String) {
        clock.now = Instant.parse(instant)
    }

    @Test
    fun `mo phien trong gio hoc thi 201`() {
        setSchedule("Thứ 2, Thứ 6 (08:30-10:00)")
        open().andExpect(status().isCreated)
        assertThat(sessionCount()).isEqualTo(1)
    }

    @Test
    fun `mo phien ngoai gio hoc thi 409 OUTSIDE_SCHEDULE va khong tao phien`() {
        setSchedule("Thứ 6 (13:30-15:30)") // đồng hồ test: 09:00
        expectRejected(open())
        // admin cũng bị kiểm giờ như giảng viên
        expectRejected(open(admin))
    }

    @Test
    fun `sai ngay thi 409`() {
        setSchedule("Thứ 2, Thứ 5 (00:00-23:59)") // hôm nay là thứ Sáu
        expectRejected(open())
    }

    @Test
    fun `bien gio bat dau va ket thuc deu mo duoc, ngoai bien mot phut thi tu choi`() {
        setSchedule("Thứ 6 (09:00-10:00)")
        open().andExpect(status().isCreated) // đúng 09:00
        jdbc.update("DELETE FROM attendance_sessions")

        setSchedule("Thứ 6 (09:01-10:00)")
        expectRejected(open()) // 09:00 < 09:01

        setSchedule("Thứ 6 (08:00-09:00)")
        open().andExpect(status().isCreated) // đúng 09:00 là phút cuối
        jdbc.update("DELETE FROM attendance_sessions")

        setNow("2026-12-04T02:01:00Z") // 09:01
        expectRejected(open())
    }

    @Test
    fun `gio tinh theo mui gio Viet Nam chu khong phai UTC`() {
        // 2026-12-03T20:30Z = thứ Sáu 03:30 giờ Việt Nam (theo UTC vẫn là thứ Năm 20:30)
        setNow("2026-12-03T20:30:00Z")
        setSchedule("Thứ 6 (03:00-04:00)")
        open().andExpect(status().isCreated)
        jdbc.update("DELETE FROM attendance_sessions")

        setSchedule("Thứ 5 (20:00-21:00)") // nếu nhầm UTC thì sẽ mở được
        expectRejected(open())
    }

    @Test
    fun `ngoai startDate hoac endDate thi 409, ngay bien thi duoc`() {
        setSchedule("Thứ 6 (00:00-23:59)", startDate = "2026-12-05", endDate = "2027-01-15")
        expectRejected(open()) // chưa tới ngày bắt đầu

        setSchedule("Thứ 6 (00:00-23:59)", startDate = "2026-09-07", endDate = "2026-12-03")
        expectRejected(open()) // đã qua ngày kết thúc

        setSchedule("Thứ 6 (00:00-23:59)", startDate = "2026-12-04", endDate = "2026-12-04")
        open().andExpect(status().isCreated) // hôm nay đúng là ngày đầu và ngày cuối
    }

    @Test
    fun `lich rong, rac hoac khong phan tich duoc thi 409`() {
        for (schedule in listOf(null, "", "   ", "abc", "Thứ 6", "Thứ 6 (09:00)", "Thứ 6 (10:00-09:00)", "Thứ 9 (00:00-23:59)", "Thứ 6 (00:00-23:59) thừa")) {
            setSchedule(schedule)
            expectRejected(open())
        }
    }

    @Test
    fun `lop khac hoac khong co quyen van tra 404 truoc khi kiem gio`() {
        setSchedule("Thứ 2 (13:30-15:30)")
        createUser("gv02", Role.TEACHER)
        post("/api/classes/$classId/sessions", body, login("gv02")).andExpect(status().isNotFound)
    }

    @Test
    fun `phien dang mo trong gio hoc thi van tra SESSION_ALREADY_OPEN`() {
        setSchedule("Thứ 6 (08:00-10:00)")
        open().andExpect(status().isCreated)
        open().andExpect(status().isConflict).andExpect(jsonPath("$.code").value("SESSION_ALREADY_OPEN"))
    }

    @Test
    fun `lich cua DataSeeder duoc phan tich dung`() {
        // DataSeeder đặt "Thứ 2, Thứ 5 (07:30-09:00)": thứ Sáu 09:00 không mở được, thứ Năm 2026-12-03 09:00 mở được
        setSchedule("Thứ 2, Thứ 5 (07:30-09:00)", startDate = "2026-09-07", endDate = "2027-01-15")
        expectRejected(open())
        setNow("2026-12-03T02:00:00Z") // thứ Năm 09:00 giờ Việt Nam, đúng phút cuối của khung giờ
        open().andExpect(status().isCreated)
    }
}
