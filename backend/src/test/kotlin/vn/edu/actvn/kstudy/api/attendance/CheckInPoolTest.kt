package vn.edu.actvn.kstudy.api.attendance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.classroom.ClassMember
import vn.edu.actvn.kstudy.api.classroom.ClassMemberRepository
import vn.edu.actvn.kstudy.api.classroom.CourseClass
import vn.edu.actvn.kstudy.api.classroom.CourseClassRepository
import vn.edu.actvn.kstudy.api.user.Role
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// R1: điểm danh bị từ chối KHÔNG được cần hai connection DB cùng lúc. Trước đây checkIn() là @Transactional (giữ 1 connection)
// rồi gọi audit REQUIRES_NEW (xin connection thứ hai): pool chỉ có 1 connection thì tự chờ chính mình tới hết thời gian chờ,
// trả 500 và mất dòng audit CHECKIN_REJECTED; với pool bình thường thì vài chục lượt bị từ chối cùng lúc cũng làm cạn pool.
// Test chạy với pool đúng 1 connection (chờ tối đa 3 giây) để lỗi lộ ra ngay.
@TestPropertySource(properties = ["spring.datasource.hikari.maximum-pool-size=1", "spring.datasource.hikari.connection-timeout=3000"])
class CheckInPoolTest : IntegrationTest() {
    @Autowired lateinit var classes: CourseClassRepository
    @Autowired lateinit var members: ClassMemberRepository

    private val classLat = 21.0285110
    private val classLng = 105.8048170

    private var classId = 0L
    private lateinit var teacherToken: String
    private lateinit var studentToken: String
    private lateinit var studentKey: KeyPair
    private var sessionId = 0L

    @BeforeEach
    fun setUp() {
        val teacher = createUser("gv01", Role.TEACHER)
        val student = createUser("sv01", Role.STUDENT, "PL1")
        classId = classes.save(CourseClass("PL18A", "2026-2027", "301", teacher.id!!, clock.instant(), schedule = ALL_WEEK_SCHEDULE)).id!!
        members.saveAll(listOf(ClassMember(classId, student.id!!)))

        teacherToken = login("gv01")
        studentToken = login("sv01")
        studentKey = newKeyPair()
        post("/api/devices", mapOf("publicKey" to publicKeyOf(studentKey), "name" to "Pixel 8"), studentToken).andExpect(status().isOk)
        val opened = post(
            "/api/classes/$classId/sessions",
            mapOf("durationMinutes" to 15, "lateAfterMinutes" to 10, "requireLocation" to true, "latitude" to classLat, "longitude" to classLng, "radiusMeters" to 100),
            teacherToken,
        ).andExpect(status().isCreated)
        sessionId = json<Int>(opened, "$.id").toLong()
    }

    @Test
    fun `moi ly do tu choi tuan tu tren pool 1 connection khong 500 va van ghi audit CHECKIN_REJECTED`() {
        val qr = currentQr()
        val cases = listOf(
            Triple("BAD_SIGNATURE", 403) { checkIn(qr, key = newKeyPair()) },
            Triple("STALE_REQUEST", 400) { checkIn(qr, timestamp = clock.millis() - 300_000) },
            Triple("INVALID_QR", 400) { checkIn(qr.substringBeforeLast('.') + ".AAAA") },
            Triple("OUT_OF_RANGE", 403) { checkIn(qr, lat = classLat + 0.01) },
            Triple("MOCK_LOCATION", 403) { checkIn(qr, mockLocation = true) },
            Triple("COMPROMISED_DEVICE", 403) { checkIn(qr, rooted = true) },
        )
        cases.forEach { (code, httpStatus, call) ->
            call().andExpect(status().`is`(httpStatus)).andExpect(jsonPath("$.code").value(code))
        }
        assertThat(rejectedReasons()).containsExactlyInAnyOrder(*cases.map { it.first }.toTypedArray())
        assertThat(count("SELECT count(*) FROM attendance_records")).isZero()
    }

    @Test
    fun `nhieu luot bi tu choi dong thoi tren pool 1 connection khong luot nao 500, audit du so luot`() {
        val qr = currentQr()
        val threads = 6
        val perThread = 3
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val start = CountDownLatch(1)
            val futures = List(threads) {
                pool.submit(Callable {
                    start.await()
                    List(perThread) { checkIn(qr, key = newKeyPair()).andReturn().response.status }
                })
            }
            start.countDown()
            val statuses = futures.flatMap { it.get(60, TimeUnit.SECONDS) }
            assertThat(statuses).describedAs("mọi lượt bị từ chối đều phải là 403 BAD_SIGNATURE, không có 500").containsOnly(403)
        } finally {
            pool.shutdownNow()
        }
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'CHECKIN_REJECTED'")).isEqualTo((threads * perThread).toLong())
    }

    @Test
    fun `diem danh thanh cong va ALREADY_CHECKED_IN van chay tren pool 1 connection`() {
        val qr = currentQr()
        checkIn(qr).andExpect(status().isOk).andExpect(jsonPath("$.status").value("PRESENT"))
        checkIn(qr).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("ALREADY_CHECKED_IN"))
        assertThat(count("SELECT count(*) FROM attendance_records")).isEqualTo(1)
    }

    // ---- helpers ----

    private fun count(sql: String) = jdbc.queryForObject(sql, Long::class.java)!!

    private fun rejectedReasons(): List<String?> =
        jdbc.queryForList("SELECT details::jsonb ->> 'reason' FROM audit_logs WHERE action = 'CHECKIN_REJECTED'", String::class.java)

    private fun currentQr(): String = json(get("/api/sessions/$sessionId/code", teacherToken), "$.qrToken")

    private fun checkIn(
        qr: String,
        lat: Double = classLat + 0.0002,
        lng: Double = classLng,
        mockLocation: Boolean = false,
        rooted: Boolean = false,
        timestamp: Long = clock.millis(),
        key: KeyPair = studentKey,
    ): ResultActions {
        val message = listOf(
            "KSTUDY-CHECKIN-V1", qr, "",
            String.format(Locale.ROOT, "%.7f", lat), String.format(Locale.ROOT, "%.7f", lng), timestamp.toString(),
        ).joinToString("\n")
        val body = mapOf(
            "qrToken" to qr, "latitude" to lat, "longitude" to lng, "accuracyMeters" to 10.0,
            "mockLocation" to mockLocation, "rooted" to rooted, "emulator" to false,
            "timestamp" to timestamp, "signature" to sign(key, message),
        )
        return post("/api/attendance/check-in", body, studentToken)
    }

    private fun newKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    private fun publicKeyOf(keyPair: KeyPair): String = Base64.getEncoder().encodeToString(keyPair.public.encoded)

    private fun sign(keyPair: KeyPair, message: String): String =
        Base64.getEncoder().encodeToString(
            Signature.getInstance("SHA256withECDSA").run {
                initSign(keyPair.private)
                update(message.toByteArray())
                sign()
            }
        )
}
