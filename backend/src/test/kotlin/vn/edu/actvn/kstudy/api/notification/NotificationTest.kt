package vn.edu.actvn.kstudy.api.notification

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpMethod
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.IllegalTransactionStateException
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import vn.edu.actvn.kstudy.api.attendance.SessionService
import vn.edu.actvn.kstudy.api.leave.LeaveAttackTestBase
import java.time.Duration

// Bước 15: thông báo. Khung dữ liệu của LeaveAttackTestBase: lớp A (gv01; sv01, sv02), lớp B (gv02; sv04), sv03 ngoài lớp, admin.
class NotificationTest : LeaveAttackTestBase() {
    @Autowired lateinit var notificationService: NotificationService
    @Autowired lateinit var sessionService: SessionService
    @Autowired lateinit var txManager: PlatformTransactionManager

    private fun recipients(type: String): List<Long> =
        jdbc.queryForList("SELECT user_id FROM notifications WHERE type = ? ORDER BY user_id", Long::class.java, type).filterNotNull()

    private fun total() = count("SELECT count(*) FROM notifications")

    private fun idOf(username: String): Long = jdbc.queryForObject("SELECT id FROM users WHERE username = ?", Long::class.java, username)!!

    private fun insertNotification(userId: Long, key: String, createdAt: String = "now()"): Long =
        jdbc.queryForObject(
            "INSERT INTO notifications (user_id, type, title, body, dedup_key, created_at) VALUES (?, 'ABSENCE', 't', 'b', ?, $createdAt) RETURNING id",
            Long::class.java, userId, key,
        )!!

    // ---------------- sự kiện ----------------

    @Test
    fun `mo phien bao dung mot lan cho moi sinh vien cua lop, khong bao giang vien, admin hay lop khac`() {
        val sessionId = openSession()
        assertThat(recipients("SESSION_OPENED")).containsExactly(studentId, classmateId)
        assertThat(total()).isEqualTo(2)
        val row = jdbc.queryForMap("SELECT title, body, dedup_key, read_at FROM notifications WHERE user_id = ?", studentId)
        assertThat(row["dedup_key"]).isEqualTo("opened:$sessionId")
        assertThat(row["body"].toString()).contains("AT18A")
        assertThat(row["read_at"]).isNull()
        // Lớp B mở phiên: chỉ sv04 nhận thêm
        openSession(otherClassId, otherTeacher)
        assertThat(recipients("SESSION_OPENED")).containsExactly(studentId, classmateId, otherStudentId)
    }

    @Test
    fun `tao lai cung su kien khong nhan doi va khong lam hong transaction cua su kien`() {
        val sessionId = openSession()
        val tx = TransactionTemplate(txManager)
        // Trong CÙNG một transaction: tạo lại thông báo trùng (bị bỏ qua), rồi vẫn ghi tiếp và commit được (Postgres không hủy transaction khi ON CONFLICT DO NOTHING)
        tx.executeWithoutResult {
            notificationService.sessionOpened(classId, sessionId)
            notificationService.sessionOpened(classId, sessionId)
            jdbc.update("UPDATE classes SET room = 'PHONG-MOI' WHERE id = ?", classId)
        }
        assertThat(total()).isEqualTo(2)
        assertThat(jdbc.queryForObject("SELECT room FROM classes WHERE id = ?", String::class.java, classId)).isEqualTo("PHONG-MOI")
    }

    @Test
    fun `su kien rollback thi khong co thong bao, goi ngoai transaction bi tu choi`() {
        val sessionId = openSession()
        jdbc.update("DELETE FROM notifications")
        val tx = TransactionTemplate(txManager)
        assertThatThrownBy {
            tx.executeWithoutResult {
                notificationService.sessionOpened(classId, sessionId + 100)
                assertThat(total()).describedAs("trong transaction đã thấy").isEqualTo(2)
                throw IllegalStateException("sự kiện thất bại")
            }
        }.isInstanceOf(IllegalStateException::class.java)
        assertThat(total()).isZero()
        // Không có transaction của sự kiện: không cho tạo (tránh thông báo mồ côi)
        assertThatThrownBy { notificationService.sessionOpened(classId, sessionId + 200) }.isInstanceOf(IllegalTransactionStateException::class.java)
    }

    @Test
    fun `dong phien bang tay bao vang chi cho sinh vien bi ghi ABSENT`() {
        val sessionId = openSession()
        put("/api/sessions/$sessionId/records/$studentId", mapOf("status" to "PRESENT", "reason" to "điểm danh hộ qua QR hỏng"), teacher).andExpect(status().isOk)
        post("/api/sessions/$sessionId/close", token = teacher).andExpect(status().isOk)
        assertThat(recipients("ABSENCE")).containsExactly(classmateId)
        val row = jdbc.queryForMap("SELECT title, body, dedup_key FROM notifications WHERE type = 'ABSENCE'")
        assertThat(row["dedup_key"]).isEqualTo("absence:$sessionId")
        assertThat(row["body"].toString()).contains("AT18A")
        // Đóng lần hai: 409 và không thêm thông báo
        post("/api/sessions/$sessionId/close", token = teacher).andExpect(status().isConflict)
        assertThat(recipients("ABSENCE")).hasSize(1)
    }

    @Test
    fun `tu dong dong phien het han cung bao vang`() {
        val sessionId = openSession()
        clock.advance(Duration.ofMinutes(20))
        assertThat(sessionService.closeExpired()).isEqualTo(1)
        assertThat(recipients("ABSENCE")).containsExactly(studentId, classmateId)
        assertThat(jdbc.queryForList("SELECT dedup_key FROM notifications WHERE type = 'ABSENCE'", String::class.java).distinct()).containsExactly("absence:$sessionId")
        // Chạy lại: phiên đã đóng, không nhân đôi
        assertThat(sessionService.closeExpired()).isZero()
        assertThat(recipients("ABSENCE")).hasSize(2)
    }

    @Test
    fun `mo phien moi khi phien cu het han chua dong thi dong phien cu bao vang va bao phien moi`() {
        val oldSession = openSession()
        clock.advance(Duration.ofMinutes(20)) // phiên cũ hết hạn nhưng chưa ai đóng
        teacher = login("gv01") // access token cũ (15 phút) đã hết hạn
        val body = mapOf("durationMinutes" to 15, "lateAfterMinutes" to 10, "requireLocation" to false, "radiusMeters" to 100)
        val newSession = json<Int>(post("/api/classes/$classId/sessions", body, teacher).andExpect(status().isCreated), "$.id").toLong()
        assertThat(jdbc.queryForList("SELECT dedup_key FROM notifications WHERE type = 'ABSENCE'", String::class.java).distinct()).containsExactly("absence:$oldSession")
        assertThat(recipients("ABSENCE")).containsExactly(studentId, classmateId)
        assertThat(jdbc.queryForList("SELECT dedup_key FROM notifications WHERE type = 'SESSION_OPENED' ORDER BY id", String::class.java).distinct())
            .containsExactly("opened:$oldSession", "opened:$newSession")
    }

    @Test
    fun `gui don bao giang vien cua lop, duyet va tu choi bao sinh vien chu don, khong lo ly do hay ghi chu`() {
        val leaveId = createRequest(student, mapOf("reason" to reason, "leaveDate" to "2026-12-05"))
        assertThat(recipients("LEAVE_SUBMITTED")).containsExactly(teacherId)
        val submitted = jdbc.queryForMap("SELECT title, body, dedup_key FROM notifications WHERE type = 'LEAVE_SUBMITTED'")
        assertThat(submitted["dedup_key"]).isEqualTo("leave:$leaveId")
        assertThat(submitted["body"].toString()).contains("AT18A").contains("05/12/2026")

        post("/api/leave-requests/$leaveId/approve", mapOf("note" to "GHI-CHU-BI-MAT-CUA-GIANG-VIEN"), teacher).andExpect(status().isOk)
        assertThat(recipients("LEAVE_DECIDED")).containsExactly(studentId)
        val decided = jdbc.queryForMap("SELECT title, body, dedup_key FROM notifications WHERE type = 'LEAVE_DECIDED'")
        assertThat(decided["dedup_key"]).isEqualTo("leave-decided:$leaveId")
        assertThat(decided["body"].toString()).contains("AT18A").contains("duyệt")

        val second = createRequest(classmate, mapOf("reason" to reason, "leaveDate" to "2026-12-06"))
        post("/api/leave-requests/$second/reject", mapOf("note" to "GHI-CHU-TU-CHOI-BI-MAT"), teacher).andExpect(status().isOk)
        assertThat(recipients("LEAVE_DECIDED")).containsExactly(studentId, classmateId)
        assertThat(jdbc.queryForObject("SELECT body FROM notifications WHERE type = 'LEAVE_DECIDED' AND user_id = ?", String::class.java, classmateId)).contains("từ chối")

        // Không nơi nào trong thông báo chứa lý do nghỉ hoặc ghi chú
        val all = jdbc.queryForList("SELECT title || ' ' || body FROM notifications", String::class.java).joinToString("\n")
        assertThat(all).doesNotContain("sốt xuất huyết", "BI-MAT", "bệnh viện")
        // Đơn gửi lỗi (lớp khác) không tạo thông báo; duyệt lần hai (409) không tạo thêm
        val before = total()
        post("/api/leave-requests/$leaveId/approve", mapOf("note" to "x"), teacher).andExpect(status().isConflict)
        submit(otherClassId, mapOf("reason" to reason, "leaveDate" to "2026-12-05"), student).andExpect(status().isNotFound)
        assertThat(total()).isEqualTo(before)
    }

    @Test
    fun `don gan voi phien cung duoc bao dung nguoi`() {
        val sessionId = openSession()
        post("/api/sessions/$sessionId/close", token = teacher).andExpect(status().isOk)
        val leaveId = createRequest(student, mapOf("reason" to reason, "sessionId" to sessionId))
        assertThat(recipients("LEAVE_SUBMITTED")).containsExactly(teacherId)
        post("/api/leave-requests/$leaveId/approve", token = teacher).andExpect(status().isOk)
        assertThat(recipients("LEAVE_DECIDED")).containsExactly(studentId)
    }

    // ---------------- API: chỉ của chính mình ----------------

    @Test
    fun `chi thay thong bao cua chinh minh, moi truoc, kem so chua doc`() {
        val a1 = insertNotification(studentId, "k1")
        val a2 = insertNotification(studentId, "k2")
        val b1 = insertNotification(classmateId, "k1")
        val r = get("/api/notifications", student).andExpect(status().isOk)
            .andExpect(jsonPath("$.items.length()").value(2)).andExpect(jsonPath("$.unread").value(2))
            .andExpect(jsonPath("$.items[0].id").value(a2)).andExpect(jsonPath("$.items[1].id").value(a1))
            .andExpect(jsonPath("$.items[0].read").value(false))
            .andExpect(jsonPath("$.items[0].type").value("ABSENCE"))
        assertThat(r.andReturn().response.contentAsString).doesNotContain("\"id\":$b1", "userId", "dedup")
        get("/api/notifications", classmate).andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.items[0].id").value(b1))
        get("/api/notifications", outsider).andExpect(jsonPath("$.items.length()").value(0)).andExpect(jsonPath("$.unread").value(0))
        get("/api/notifications").andExpect(status().isUnauthorized)
    }

    @Test
    fun `afterId tra cac thong bao moi hon, cu truoc, limit bi kep 1 den 100`() {
        val ids = (1..5).map { insertNotification(studentId, "k$it") }
        insertNotification(classmateId, "x")
        val r = get("/api/notifications?afterId=${ids[1]}", student).andExpect(status().isOk)
        assertThat(JsonPath.read<List<Int>>(r.andReturn().response.contentAsString, "$.items[*].id").map { it.toLong() }).containsExactly(ids[2], ids[3], ids[4])
        get("/api/notifications?afterId=${ids[4]}", student).andExpect(jsonPath("$.items.length()").value(0))
        // afterId = 0: mọi thông báo của mình, cũ trước
        assertThat(JsonPath.read<List<Int>>(get("/api/notifications?afterId=0&limit=2", student).andReturn().response.contentAsString, "$.items[*].id").map { it.toLong() })
            .containsExactly(ids[0], ids[1])
        get("/api/notifications?limit=2", student).andExpect(jsonPath("$.items.length()").value(2)).andExpect(jsonPath("$.items[0].id").value(ids[4]))
        get("/api/notifications?limit=0", student).andExpect(jsonPath("$.items.length()").value(1))
        get("/api/notifications?limit=100000", student).andExpect(jsonPath("$.items.length()").value(5))
        get("/api/notifications?limit=abc", student).andExpect(status().isBadRequest)
    }

    @Test
    fun `danh dau da doc chi anh huong thong bao cua minh, id cua nguoi khac bi bo qua lang le`() {
        val mine = insertNotification(studentId, "k1")
        val mine2 = insertNotification(studentId, "k2")
        val theirs = insertNotification(classmateId, "k1")
        post("/api/notifications/read", mapOf("ids" to listOf(mine, theirs, 987654)), student).andExpect(status().isNoContent)
        assertThat(jdbc.queryForObject("SELECT read_at IS NOT NULL FROM notifications WHERE id = ?", Boolean::class.java, mine)).isTrue()
        assertThat(jdbc.queryForObject("SELECT read_at IS NULL FROM notifications WHERE id = ?", Boolean::class.java, theirs)).describedAs("của người khác").isTrue()
        assertThat(jdbc.queryForObject("SELECT read_at IS NULL FROM notifications WHERE id = ?", Boolean::class.java, mine2)).isTrue()
        get("/api/notifications", student).andExpect(jsonPath("$.unread").value(1))

        post("/api/notifications/read", mapOf("all" to true), student).andExpect(status().isNoContent)
        assertThat(count("SELECT count(*) FROM notifications WHERE user_id = ? AND read_at IS NULL", studentId)).isZero()
        assertThat(jdbc.queryForObject("SELECT read_at IS NULL FROM notifications WHERE id = ?", Boolean::class.java, theirs)).isTrue()
        get("/api/notifications", student).andExpect(jsonPath("$.unread").value(0)).andExpect(jsonPath("$.items[0].read").value(true))
    }

    @Test
    fun `danh dau da doc voi du lieu sai la 400, qua 200 id la 400`() {
        post("/api/notifications/read", emptyMap<String, Any>(), student).andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        post("/api/notifications/read", mapOf("ids" to emptyList<Long>()), student).andExpect(status().isBadRequest)
        post("/api/notifications/read", mapOf("ids" to (1..201).map { it.toLong() }), student).andExpect(status().isBadRequest)
        post("/api/notifications/read", mapOf("ids" to (1..200).map { it.toLong() }), student).andExpect(status().isNoContent)
        post("/api/notifications/read", mapOf("all" to true)).andExpect(status().isUnauthorized)
    }

    @Test
    fun `xoa thong bao cua nguoi khac la 404 va khong mat, xoa cua minh la 204`() {
        val mine = insertNotification(studentId, "k1")
        val theirs = insertNotification(classmateId, "k1")
        call(HttpMethod.DELETE, "/api/notifications/$theirs", student).andExpect(status().isNotFound)
        call(HttpMethod.DELETE, "/api/notifications/99999", student).andExpect(status().isNotFound)
        call(HttpMethod.DELETE, "/api/notifications/$theirs", admin).andExpect(status().isNotFound) // admin cũng không xóa được của người khác
        assertThat(total()).isEqualTo(2)
        call(HttpMethod.DELETE, "/api/notifications/$mine", student).andExpect(status().isNoContent)
        call(HttpMethod.DELETE, "/api/notifications/$mine", student).andExpect(status().isNotFound)
        assertThat(count("SELECT count(*) FROM notifications WHERE id = ?", theirs)).isEqualTo(1)
        call(HttpMethod.DELETE, "/api/notifications/$theirs").andExpect(status().isUnauthorized)
    }

    @Test
    fun `xoa tat ca chi xoa cua chinh minh`() {
        insertNotification(studentId, "k1"); insertNotification(studentId, "k2")
        val theirs = insertNotification(classmateId, "k1")
        call(HttpMethod.DELETE, "/api/notifications", student).andExpect(status().isNoContent)
        assertThat(count("SELECT count(*) FROM notifications WHERE user_id = ?", studentId)).isZero()
        assertThat(count("SELECT count(*) FROM notifications WHERE id = ?", theirs)).isEqualTo(1)
        call(HttpMethod.DELETE, "/api/notifications").andExpect(status().isUnauthorized)
    }

    @Test
    fun `client khong tao duoc thong bao cho ai, ke ca cho chinh minh`() {
        for (token in listOf(student, teacher, admin)) {
            mockMvc.perform(
                MockMvcRequestBuilders.post("/api/notifications").header("Authorization", "Bearer $token")
                    .contentType("application/json").content("""{"userId":$studentId,"type":"ABSENCE","title":"giả","body":"giả"}"""),
            ).andExpect(status().is4xxClientError)
            put("/api/notifications/1", mapOf("title" to "x"), token).andExpect(status().is4xxClientError)
        }
        assertThat(total()).isZero()
    }

    // ---------------- dọn thông báo cũ ----------------

    @Test
    fun `job don xoa thong bao cu hon 90 ngay va giu thong bao moi hon`() {
        val old = insertNotification(studentId, "old", "now() - interval '91 days'")
        val recent = insertNotification(studentId, "recent", "now() - interval '89 days'")
        // Đồng hồ ứng dụng là MutableClock (2026-12-04), còn created_at ở trên theo đồng hồ DB: đặt lại theo đồng hồ ứng dụng cho chắc
        jdbc.update("UPDATE notifications SET created_at = ? WHERE id = ?", java.sql.Timestamp.from(clock.instant().minus(Duration.ofDays(91))), old)
        jdbc.update("UPDATE notifications SET created_at = ? WHERE id = ?", java.sql.Timestamp.from(clock.instant().minus(Duration.ofDays(89))), recent)
        assertThat(notificationService.purgeExpired()).isEqualTo(1)
        assertThat(jdbc.queryForList("SELECT id FROM notifications", Long::class.java)).containsExactly(recent)
        assertThat(notificationService.purgeExpired()).isZero()
    }

    @Test
    fun `xoa nguoi dung thi xoa luon thong bao cua ho (ON DELETE CASCADE)`() {
        insertNotification(outsiderId(), "k1")
        jdbc.update("DELETE FROM users WHERE id = ?", outsiderId())
        assertThat(total()).isZero()
    }

    private fun outsiderId() = idOf("sv03")
}
