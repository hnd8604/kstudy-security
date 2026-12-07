package vn.edu.actvn.kstudy.api.attendance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.classroom.ClassMember
import vn.edu.actvn.kstudy.api.classroom.ClassMemberRepository
import vn.edu.actvn.kstudy.api.classroom.CourseClass
import vn.edu.actvn.kstudy.api.classroom.CourseClassRepository
import vn.edu.actvn.kstudy.api.leave.LeaveRequest
import vn.edu.actvn.kstudy.api.leave.LeaveRequestRepository
import vn.edu.actvn.kstudy.api.user.Role
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.sql.Connection
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

// X1 (bước 12, sửa lần 6): đua giữa ĐÓNG PHIÊN (ghi ABSENT cho ai chưa có bản ghi) và một thao tác khác đang GHI bản ghi điểm danh nhưng CHƯA commit
// (check-in, sửa tay SessionService.adjust, duyệt đơn nghỉ LeaveRequestService.review). Bản ghi chưa commit vô hình với closeInternal (READ COMMITTED), nên nó ghi ABSENT
// trùng khóa UNIQUE(session_id, student_id), chờ bên kia commit rồi vi phạm UNIQUE: cả giao dịch đóng bị hủy (409), phiên vẫn mở. Chiều ngược lại: check-in đọc phiên
// "còn mở" trước khi đóng phiên commit, rồi ghi PRESENT trùng ABSENT (409 thay vì 400 SESSION_CLOSED).
//
// XÁC ĐỊNH, không dựa sleep để sắp thứ tự: một trigger CHỈ TỒN TẠI TRONG TEST chặn mọi INSERT vào attendance_records thuộc một `method` cho tới khi test nhả khóa advisory
// của Postgres. Lượt A (thao tác có method đó) vì vậy dừng ĐÚNG sau khi đã ghi dòng, giao dịch còn mở; test chờ (thăm dò pg_locks tới khi điều kiện đúng, không đoán thời gian)
// rồi mới chạy lượt B, chờ B bị chặn, rồi mới nhả A.
class SessionCloseRaceTest : IntegrationTest() {
    @Autowired lateinit var classes: CourseClassRepository
    @Autowired lateinit var members: ClassMemberRepository
    @Autowired lateinit var leaveRequests: LeaveRequestRepository

    private val classLat = 21.0285110
    private val classLng = 105.8048170
    private val holdKey = 918_273_645L

    private var classId = 0L
    private var sessionId = 0L
    private var sv01 = 0L
    private var sv02 = 0L
    private lateinit var teacherToken: String
    private lateinit var studentToken: String
    private lateinit var studentKey: KeyPair
    private var holder: Connection? = null
    private val pool = Executors.newFixedThreadPool(2)

    @BeforeEach
    fun setUp() {
        val teacher = createUser("gv01", Role.TEACHER)
        sv01 = createUser("sv01", Role.STUDENT, "RC1").id!!
        sv02 = createUser("sv02", Role.STUDENT, "RC2").id!!
        classId = classes.save(CourseClass("RC18A", "2026-2027", "301", teacher.id!!, clock.instant(), schedule = ALL_WEEK_SCHEDULE)).id!!
        members.saveAll(listOf(ClassMember(classId, sv01), ClassMember(classId, sv02)))
        teacherToken = login("gv01")
        studentToken = login("sv01")
        studentKey = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        post("/api/devices", mapOf("publicKey" to Base64.getEncoder().encodeToString(studentKey.public.encoded), "name" to "Pixel"), studentToken)
        sessionId = json<Int>(
            post(
                "/api/classes/$classId/sessions",
                mapOf("durationMinutes" to 15, "lateAfterMinutes" to 10, "requireLocation" to false, "radiusMeters" to 100), teacherToken,
            ),
            "$.id",
        ).toLong()
    }

    @AfterEach
    fun tearDown() {
        pool.shutdownNow()
        release()
        jdbc.execute("DROP TRIGGER IF EXISTS trg_test_hold ON attendance_records")
        jdbc.execute("DROP FUNCTION IF EXISTS test_hold_insert()")
    }

    // Từ lúc này, mọi INSERT attendance_records có method = [method] dừng (sau khi dòng đã được ghi) tới khi release()
    private fun holdInsertsOf(method: String) {
        val conn = jdbc.dataSource!!.connection
        holder = conn
        conn.createStatement().use { it.execute("SELECT pg_advisory_lock($holdKey)") }
        jdbc.execute(
            "CREATE OR REPLACE FUNCTION test_hold_insert() RETURNS trigger AS \$\$ BEGIN " +
                "PERFORM pg_advisory_lock($holdKey); PERFORM pg_advisory_unlock($holdKey); RETURN NEW; END; \$\$ LANGUAGE plpgsql"
        )
        jdbc.execute(
            "CREATE TRIGGER trg_test_hold AFTER INSERT ON attendance_records FOR EACH ROW WHEN (NEW.method = '$method') EXECUTE FUNCTION test_hold_insert()"
        )
    }

    private fun release() {
        val conn = holder ?: return
        holder = null
        try {
            conn.createStatement().use { it.execute("SELECT pg_advisory_unlock_all()") }
        } finally {
            conn.close()
        }
    }

    private fun awaitCondition(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Hết 30 giây mà chưa thấy: $what" }
            Thread.sleep(5)
        }
    }

    // Lượt đang đứng chờ trigger (đã ghi dòng, giao dịch còn mở)
    private fun heldByTrigger() = jdbc.queryForObject(
        "SELECT count(*) FROM pg_locks WHERE locktype = 'advisory' AND NOT granted AND objid = ?", Long::class.java, holdKey,
    )!! > 0

    // Có một lượt khác (không phải trigger) đang chờ khóa dòng/giao dịch
    private fun someoneBlockedOnRows() = jdbc.queryForObject(
        "SELECT count(*) FROM pg_locks WHERE NOT granted AND locktype <> 'advisory'", Long::class.java,
    )!! > 0

    private data class Outcome(val status: Int, val body: String)

    private fun <T> async(block: () -> T): Future<T> = pool.submit(Callable { block() })

    private fun statusOf(result: org.springframework.test.web.servlet.ResultActions): Outcome =
        result.andReturn().response.let { Outcome(it.status, it.contentAsString) }

    private fun recordStatuses(): Map<Long, String> =
        jdbc.queryForList("SELECT student_id, status FROM attendance_records WHERE session_id = ?", sessionId).associate {
            (it["student_id"] as Number).toLong() to it["status"] as String
        }

    private fun closedAt() = jdbc.queryForObject("SELECT closed_at FROM attendance_sessions WHERE id = ?", java.sql.Timestamp::class.java, sessionId)

    private fun checkInRequest(): Map<String, Any> {
        val qr: String = json(get("/api/sessions/$sessionId/code", teacherToken), "$.qrToken")
        val timestamp = clock.millis()
        val message = listOf("KSTUDY-CHECKIN-V1", qr, "", String.format(java.util.Locale.ROOT, "%.7f", classLat), String.format(java.util.Locale.ROOT, "%.7f", classLng), timestamp.toString())
            .joinToString("\n")
        val signature = Base64.getEncoder().encodeToString(
            Signature.getInstance("SHA256withECDSA").run {
                initSign(studentKey.private); update(message.toByteArray()); sign()
            }
        )
        return mapOf(
            "qrToken" to qr, "latitude" to classLat, "longitude" to classLng, "accuracyMeters" to 10.0,
            "timestamp" to timestamp, "signature" to signature,
        )
    }

    private fun closeSession(): Outcome = statusOf(post("/api/sessions/$sessionId/close", token = teacherToken))

    @Test
    fun `X1 check-in chua commit khi giang vien dong phien thi dong phien doi roi thanh cong, sinh vien van PRESENT`() {
        val body = checkInRequest()
        holdInsertsOf("QR")
        val checkIn = async { statusOf(post("/api/attendance/check-in", body, studentToken)) }
        awaitCondition("check-in đã ghi bản ghi và đang chờ trigger") { heldByTrigger() }

        val close = async { closeSession() }
        awaitCondition("lượt đóng phiên bị chặn bởi check-in chưa commit") { someoneBlockedOnRows() }
        release()

        assertThat(checkIn.get(30, TimeUnit.SECONDS).status).describedAs("check-in").isEqualTo(200)
        val closed = close.get(30, TimeUnit.SECONDS)
        assertThat(closed.status).describedAs("đóng phiên phải thành công (không vi phạm UNIQUE): ${closed.body}").isEqualTo(200)
        assertThat(closedAt()).describedAs("phiên đã đóng").isNotNull()
        assertThat(recordStatuses()).containsEntry(sv01, "PRESENT").containsEntry(sv02, "ABSENT").hasSize(2)
    }

    @Test
    fun `X1 dong phien chua commit khi sinh vien diem danh thi check-in nhan SESSION_CLOSED thay vi 409`() {
        val body = checkInRequest()
        holdInsertsOf("AUTO")
        val close = async { closeSession() }
        awaitCondition("đóng phiên đã ghi ABSENT và đang chờ trigger") { heldByTrigger() }

        val checkIn = async { statusOf(post("/api/attendance/check-in", body, studentToken)) }
        // Hoặc check-in bị chặn chờ phiên (đúng), hoặc nó chạy xong ngay (code cũ: đọc phiên "còn mở" rồi ghi PRESENT)
        awaitCondition("check-in bị chặn hoặc đã xong") { checkIn.isDone || someoneBlockedOnRows() }
        release()

        assertThat(close.get(30, TimeUnit.SECONDS).status).describedAs("đóng phiên").isEqualTo(200)
        val rejected = checkIn.get(30, TimeUnit.SECONDS)
        assertThat(rejected.status).describedAs("check-in sau khi phiên đóng: ${rejected.body}").isEqualTo(400)
        assertThat(rejected.body).contains("SESSION_CLOSED")
        assertThat(recordStatuses()).describedAs("sinh viên không được vừa PRESENT vừa ABSENT").containsEntry(sv01, "ABSENT").containsEntry(sv02, "ABSENT")
    }

    @Test
    fun `X1 sua tay (adjust) tao ban ghi moi chua commit khi dong phien thi ca hai thanh cong, ket qua la gia tri sua tay`() {
        holdInsertsOf("MANUAL")
        val adjust = async {
            statusOf(put("/api/sessions/$sessionId/records/$sv02", mapOf("status" to "EXCUSED", "reason" to "Có giấy khám bệnh"), teacherToken))
        }
        awaitCondition("adjust đã ghi bản ghi và đang chờ trigger") { heldByTrigger() }

        val close = async { closeSession() }
        awaitCondition("lượt đóng phiên bị chặn bởi adjust chưa commit") { someoneBlockedOnRows() }
        release()

        assertThat(adjust.get(30, TimeUnit.SECONDS).status).describedAs("adjust").isEqualTo(200)
        val closed = close.get(30, TimeUnit.SECONDS)
        assertThat(closed.status).describedAs("đóng phiên: ${closed.body}").isEqualTo(200)
        assertThat(recordStatuses()).containsEntry(sv02, "EXCUSED").containsEntry(sv01, "ABSENT").hasSize(2)
    }

    @Test
    fun `X1 duyet don nghi tao ban ghi EXCUSED chua commit khi dong phien thi ca hai thanh cong`() {
        val leaveId = leaveRequests.save(LeaveRequest(classId, sv02, sessionId, null, "Ốm", clock.instant())).id!!
        holdInsertsOf("MANUAL")
        val approve = async { statusOf(post("/api/leave-requests/$leaveId/approve", mapOf("note" to "ok"), teacherToken)) }
        awaitCondition("duyệt đơn đã ghi bản ghi và đang chờ trigger") { heldByTrigger() }

        val close = async { closeSession() }
        awaitCondition("lượt đóng phiên bị chặn bởi duyệt đơn chưa commit") { someoneBlockedOnRows() }
        release()

        assertThat(approve.get(30, TimeUnit.SECONDS).status).describedAs("duyệt đơn").isEqualTo(200)
        val closed = close.get(30, TimeUnit.SECONDS)
        assertThat(closed.status).describedAs("đóng phiên: ${closed.body}").isEqualTo(200)
        assertThat(recordStatuses()).containsEntry(sv02, "EXCUSED").containsEntry(sv01, "ABSENT").hasSize(2)
        assertThat(jdbc.queryForObject("SELECT status FROM leave_requests WHERE id = ?", String::class.java, leaveId)).isEqualTo("APPROVED")
    }
}
