package vn.edu.actvn.kstudy.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.edu.actvn.kstudy.data.model.AppNotification
import vn.edu.actvn.kstudy.data.model.CourseClass
import java.util.Calendar

class NotificationRulesTest {

    private val now = 1_800_000_000_000L
    private val maths = CourseClass(id = "c1", name = "Toán cao cấp A1", teacherId = "t1", room = "Phòng 101")

    private fun day(year: Int, month: Int, dayOfMonth: Int, hour: Int, minute: Int): Calendar =
        Calendar.getInstance().apply {
            clear()
            set(year, month, dayOfMonth, hour, minute)
        }

    // --- Class reminders ---

    // 14/10/2026 is a Wednesday
    private val wednesdayNoon = day(2026, Calendar.OCTOBER, 14, 12, 0)

    @Test
    fun classReminders_areSetFifteenMinutesBeforeEachUpcomingLesson() {
        val classes = listOf(maths.copy(schedule = "Thứ 2, Thứ 5 (07:30-09:00)"))

        val reminders = NotificationRules.classReminders(classes, wednesdayNoon)

        assertEquals(
            listOf(
                day(2026, Calendar.OCTOBER, 15, 7, 15).timeInMillis, // Thursday
                day(2026, Calendar.OCTOBER, 19, 7, 15).timeInMillis // Monday of next week
            ),
            reminders.map { it.atMillis }
        )
        assertEquals("Sắp đến giờ lên lớp • Toán cao cấp A1", reminders[0].title)
        assertEquals("Bắt đầu lúc 07:30 tại Phòng 101, còn 15 phút nữa.", reminders[0].body)
    }

    @Test
    fun classReminders_lessonLaterToday_isRemindedToday() {
        val classes = listOf(maths.copy(schedule = "Thứ 4 (13:30-15:30)"))

        val reminder = NotificationRules.classReminders(classes, wednesdayNoon).single()

        assertEquals(day(2026, Calendar.OCTOBER, 14, 13, 15).timeInMillis, reminder.atMillis)
    }

    @Test
    fun classReminders_lessonAboutToStartOrAlreadyStarted_waitsForNextWeek() {
        val classes = listOf(maths.copy(schedule = "Thứ 4 (13:30-15:30)"))

        // 13:20: the lesson is still ahead, but the moment to remind (13:15) has passed
        assertTrue(NotificationRules.classReminders(classes, day(2026, Calendar.OCTOBER, 14, 13, 20)).isEmpty())
        // 14:00: today's lesson is under way, the next one is in a week
        assertEquals(
            listOf(day(2026, Calendar.OCTOBER, 21, 13, 15).timeInMillis),
            NotificationRules.classReminders(classes, day(2026, Calendar.OCTOBER, 14, 14, 0)).map { it.atMillis }
        )
    }

    @Test
    fun classReminders_roomIsWordedNaturallyOrLeftOut() {
        val reminders = NotificationRules.classReminders(
            listOf(
                maths.copy(name = "A", room = "101", schedule = "Thứ 5 (07:30-09:00)"),
                maths.copy(name = "B", room = "", schedule = "Thứ 5 (09:30-11:00)")
            ),
            wednesdayNoon
        )

        assertEquals("Bắt đầu lúc 07:30 tại phòng 101, còn 15 phút nữa.", reminders[0].body)
        assertEquals("Bắt đầu lúc 09:30, còn 15 phút nữa.", reminders[1].body)
    }

    @Test
    fun classReminders_classWithoutAUsableSchedule_hasNone() {
        val classes = listOf(maths.copy(schedule = ""), maths.copy(schedule = "Thứ 2"), maths.copy(schedule = "(07:30-09:00)"))

        assertTrue(NotificationRules.classReminders(classes, wednesdayNoon).isEmpty())
    }

    // --- The inbox and what the phone announces ---

    private fun notification(id: String, createdAt: Long = 0L, read: Boolean = false) =
        AppNotification(id = id, title = id, createdAt = createdAt, read = read)

    @Test
    fun newestFirst_ordersTheInbox() {
        val list = listOf(notification("1", 10), notification("3", 30), notification("2", 20))

        assertEquals(listOf("3", "2", "1"), NotificationRules.newestFirst(list).map { it.id })
    }

    // --- Những gì máy báo ra (id của server tăng dần theo thời gian) ---

    @Test
    fun planAnnouncements_firstTime_announcesEveryUnreadOldestFirstAndRemembersTheNewestId() {
        val list = listOf(notification("12"), notification("10"), notification("11", read = true))

        val plan = NotificationRules.planAnnouncements(list, lastId = null, canNotify = true)

        assertEquals(listOf("10", "12"), plan.post.map { it.id })
        assertEquals(12L, plan.newLastId)
    }

    @Test
    fun planAnnouncements_afterwards_onlyIdsAboveTheLastOnesAreNew() {
        val list = listOf(notification("9"), notification("10"), notification("11"), notification("12"))

        val plan = NotificationRules.planAnnouncements(list, lastId = 10L, canNotify = true)

        assertEquals(listOf("11", "12"), plan.post.map { it.id })
        assertEquals(12L, plan.newLastId)
    }

    @Test
    fun planAnnouncements_nothingNew_keepsTheLastId() {
        val plan = NotificationRules.planAnnouncements(listOf(notification("5")), lastId = 7L, canNotify = true)

        assertTrue(plan.post.isEmpty())
        assertEquals(7L, plan.newLastId)
        assertNull(NotificationRules.planAnnouncements(emptyList(), lastId = null, canNotify = true).newLastId)
    }

    @Test
    fun planAnnouncements_withoutPermission_doesNotMarkAnythingAsHandled() {
        // Thông báo đến lúc Android còn đang hỏi quyền người dùng: sau này vẫn phải được hiện
        val list = listOf(notification("1"), notification("2"))

        val blocked = NotificationRules.planAnnouncements(list, lastId = null, canNotify = false)
        assertTrue(blocked.post.isEmpty())
        assertNull(blocked.newLastId)

        val allowed = NotificationRules.planAnnouncements(list, blocked.newLastId, canNotify = true)
        assertEquals(listOf("1", "2"), allowed.post.map { it.id })
    }

    @Test
    fun planAnnouncements_readInTheAppInTheMeantime_isNotAnnounced() {
        val plan = NotificationRules.planAnnouncements(listOf(notification("3", read = true)), lastId = null, canNotify = true)

        assertTrue(plan.post.isEmpty())
        assertEquals(3L, plan.newLastId)
    }

    // --- Weekly reminders ---

    @Test
    fun nextWeek_isTheSameTimeSevenDaysLater() {
        val monday = day(2026, Calendar.OCTOBER, 19, 7, 15).timeInMillis

        assertEquals(
            day(2026, Calendar.OCTOBER, 26, 7, 15).timeInMillis,
            NotificationRules.nextWeek(monday, nowMillis = monday + 60_000)
        )
    }

    @Test
    fun nextWeek_afterThePhoneWasOffForWeeks_skipsToTheNextOneAhead() {
        val monday = day(2026, Calendar.OCTOBER, 19, 7, 15).timeInMillis
        val threeWeeksLater = day(2026, Calendar.NOVEMBER, 9, 12, 0).timeInMillis

        assertEquals(
            day(2026, Calendar.NOVEMBER, 16, 7, 15).timeInMillis,
            NotificationRules.nextWeek(monday, threeWeeksLater)
        )
    }

    @Test
    fun timeLabel_showsTheDayOnlyWhenItIsNotToday() {
        val nowAt = day(2026, Calendar.OCTOBER, 14, 15, 0).timeInMillis

        assertEquals("10:05", NotificationRules.timeLabel(day(2026, Calendar.OCTOBER, 14, 10, 5).timeInMillis, nowAt))
        assertEquals("13/10 22:40", NotificationRules.timeLabel(day(2026, Calendar.OCTOBER, 13, 22, 40).timeInMillis, nowAt))
        assertEquals("14/10 10:05", NotificationRules.timeLabel(day(2025, Calendar.OCTOBER, 14, 10, 5).timeInMillis, nowAt))
    }
}
