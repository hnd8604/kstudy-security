package vn.edu.actvn.kstudy.api.attendance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime

// Bộ phân tích lịch học: hàm thuần, không cần Spring/Docker
class ClassScheduleTest {
    // 2026-12-04 là thứ Sáu
    private val friday = LocalDate.of(2026, 12, 4)
    private fun at(date: LocalDate, hour: Int, minute: Int, second: Int = 0) = date.atTime(hour, minute, second)
    private fun allowed(schedule: String?, now: LocalDateTime, start: LocalDate? = null, end: LocalDate? = null) =
        ClassSchedule.isOpenAllowed(schedule, start, end, now)

    @Test
    fun `phan tich dinh dang do app tao`() {
        val s = ClassSchedule.parse("Thứ 2, Thứ 5 (13:30-15:30)")!!
        assertThat(s.days).containsExactlyInAnyOrder(DayOfWeek.MONDAY, DayOfWeek.THURSDAY)
        assertThat(s.startMinute).isEqualTo(13 * 60 + 30)
        assertThat(s.endMinute).isEqualTo(15 * 60 + 30)
        assertThat(ClassSchedule.parse("Chủ Nhật (07:30-09:00)")!!.days).containsExactly(DayOfWeek.SUNDAY)
        assertThat(ClassSchedule.parse("Thứ 2, Thứ 3, Thứ 4, Thứ 5, Thứ 6, Thứ 7, Chủ Nhật (00:00-23:59)")!!.days).hasSize(7)
    }

    @Test
    fun `khung gio bat ky hop le deu duoc, khong chi bon khung cua app`() {
        val s = ClassSchedule.parse("Thứ 6 (06:05-21:45)")!!
        assertThat(s.startMinute).isEqualTo(6 * 60 + 5)
        assertThat(s.endMinute).isEqualTo(21 * 60 + 45)
        assertThat(allowed("Thứ 6 (06:05-21:45)", at(friday, 12, 0))).isTrue()
    }

    @Test
    fun `dung ngay dung gio thi cho phep, ten ngay khong phan biet hoa thuong va khoang trang thua`() {
        assertThat(allowed("Thứ 2, Thứ 6 (13:30-15:30)", at(friday, 14, 0))).isTrue()
        assertThat(allowed("  thứ 6 ,  THỨ 2   ( 13:30 - 15:30 )  ", at(friday, 14, 0))).isTrue()
    }

    @Test
    fun `bien start va end deu bao gom nhu app, het phut end la het gio`() {
        val schedule = "Thứ 6 (13:30-15:30)"
        assertThat(allowed(schedule, at(friday, 13, 29, 59))).isFalse()
        assertThat(allowed(schedule, at(friday, 13, 30, 0))).isTrue()
        assertThat(allowed(schedule, at(friday, 15, 30, 0))).isTrue()
        assertThat(allowed(schedule, at(friday, 15, 30, 59))).isTrue() // so theo phut như app
        assertThat(allowed(schedule, at(friday, 15, 31, 0))).isFalse()
    }

    @Test
    fun `ngoai gio thi tu choi`() {
        assertThat(allowed("Thứ 6 (13:30-15:30)", at(friday, 9, 0))).isFalse()
        assertThat(allowed("Thứ 6 (13:30-15:30)", at(friday, 23, 59))).isFalse()
        assertThat(allowed("Thứ 6 (13:30-15:30)", at(friday, 0, 0))).isFalse()
    }

    @Test
    fun `sai ngay thi tu choi du dung gio`() {
        assertThat(allowed("Thứ 2, Thứ 5 (00:00-23:59)", at(friday, 10, 0))).isFalse()
        assertThat(allowed("Chủ Nhật (00:00-23:59)", at(friday, 10, 0))).isFalse()
        assertThat(allowed("Chủ Nhật (00:00-23:59)", at(friday.plusDays(2), 10, 0))).isTrue()
    }

    @Test
    fun `ngoai startDate va endDate thi tu choi, hai dau bao gom, thieu mot dau thi khong gioi han phia do`() {
        val schedule = "Thứ 6 (00:00-23:59)"
        val now = at(friday, 10, 0)
        assertThat(allowed(schedule, now, start = friday.plusDays(1))).isFalse()
        assertThat(allowed(schedule, now, end = friday.minusDays(1))).isFalse()
        assertThat(allowed(schedule, now, start = friday, end = friday)).isTrue()
        assertThat(allowed(schedule, now, start = friday.minusDays(30), end = friday.plusDays(30))).isTrue()
        assertThat(allowed(schedule, now, start = friday.minusDays(30))).isTrue()
        assertThat(allowed(schedule, now, end = friday.plusDays(30))).isTrue()
        assertThat(allowed(schedule, now, start = friday.plusDays(7), end = friday.plusDays(30))).isFalse()
    }

    @Test
    fun `lich rong, khoang trang, null thi tu choi`() {
        assertThat(allowed(null, at(friday, 10, 0))).isFalse()
        assertThat(allowed("", at(friday, 10, 0))).isFalse()
        assertThat(allowed("     ", at(friday, 10, 0))).isFalse()
    }

    @Test
    fun `chuoi rac hoac sai dinh dang khong phan tich duoc`() {
        val garbage = listOf(
            "abc", "(", ")", "()", "(13:30-15:30)", "Thứ 6", "Thứ 6 ()", "Thứ 6 (13:30)", "Thứ 6 (13:30-)", "Thứ 6 (-15:30)",
            "Thứ 8 (13:30-15:30)", "Thứ 1 (13:30-15:30)", "Thứ 6, (13:30-15:30)", ", (13:30-15:30)", "Thứ 6 Thứ 2 (13:30-15:30)",
            "Thứ 6 (13:30-15:30) thừa", "Thứ 6 (13:30-15:30)(13:30-15:30)", "Thứ 6 ((13:30-15:30)", "Thứ 6 (13:30-15:30))",
            "Thứ 6 (13:30-14:00-15:30)", "Thứ 6 (7h30-9h)", "Thứ 6 (7:30-9:00)", "Thứ 6 (13.30-15.30)", "Thứ 6 (1330-1530)",
            "Thứ 6 (24:00-25:00)", "Thứ 6 (13:60-14:00)", "Thứ 6 (13:30-13:30)", "Thứ 6 (15:30-13:30)", "Thứ 6 (-1:30-15:30)",
            "Thứ 6 (١٣:٣٠-١٥:٣٠)", "Thứ 6 (13:30– 15:30)", "'; DROP TABLE classes; --", "%s%s%s%n",
        )
        for (text in garbage) {
            assertThat(ClassSchedule.parse(text)).`as`("parse(%s)", text).isNull()
            assertThat(allowed(text, at(friday, 14, 0))).`as`("allowed(%s)", text).isFalse()
        }
    }

    @Test
    fun `ten ngay dang to hop Unicode (NFD) van duoc nhan`() {
        val nfd = java.text.Normalizer.normalize("Thứ 6, Chủ Nhật (13:30-15:30)", java.text.Normalizer.Form.NFD)
        assertThat(nfd).isNotEqualTo("Thứ 6, Chủ Nhật (13:30-15:30)")
        assertThat(ClassSchedule.parse(nfd)!!.days).containsExactlyInAnyOrder(DayOfWeek.FRIDAY, DayOfWeek.SUNDAY)
    }

    @Test
    fun `chuoi qua dai bi tu choi nhanh, ke ca dang tan cong lap`() {
        val tooLong = "Thứ 6, ".repeat(100) + "(13:30-15:30)"
        assertThat(tooLong.length).isGreaterThan(ClassSchedule.MAX_LENGTH)
        assertThat(ClassSchedule.parse(tooLong)).isNull()
        assertThat(ClassSchedule.parse("x".repeat(1_000_000))).isNull()
        assertThat(ClassSchedule.parse("(".repeat(500_000))).isNull()
        assertThat(ClassSchedule.parse("Thứ 6 (13:30-15:30)" + " ".repeat(50))).isNotNull() // khoảng trắng đầu/cuối được cắt trước khi đo
        // Đúng trần độ dài vẫn phân tích được; vượt trần một ký tự thì không
        val base = "Thứ 6 (13:30-15:30)".length
        val atLimit = "Thứ 6" + " ".repeat(ClassSchedule.MAX_LENGTH - base) + " (13:30-15:30)"
        assertThat(atLimit.length).isEqualTo(ClassSchedule.MAX_LENGTH)
        assertThat(ClassSchedule.parse(atLimit)).isNotNull()
        val overLimit = "Thứ 6" + " ".repeat(ClassSchedule.MAX_LENGTH - base + 1) + " (13:30-15:30)"
        assertThat(overLimit.length).isEqualTo(ClassSchedule.MAX_LENGTH + 1)
        assertThat(ClassSchedule.parse(overLimit)).isNull()
    }
}
