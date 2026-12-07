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

// Bật app.security.reject-developer-options (và TẮT chặn root/emulator để chắc hai cấu hình độc lập):
// máy báo developerOptions=true bị 403 DEVELOPER_OPTIONS và có audit CHECKIN_REJECTED.
@TestPropertySource(properties = ["app.security.reject-developer-options=true", "app.security.reject-compromised-device=false"])
class DeveloperOptionsPolicyTest : IntegrationTest() {
    @Autowired lateinit var classes: CourseClassRepository
    @Autowired lateinit var members: ClassMemberRepository

    private val classLat = 21.0285110
    private val classLng = 105.8048170
    private var classId = 0L
    private lateinit var teacherToken: String
    private lateinit var studentToken: String
    private lateinit var key: KeyPair

    @BeforeEach
    fun setUp() {
        val teacher = createUser("gv01", Role.TEACHER)
        val student = createUser("sv01", Role.STUDENT, "AT1")
        classId = classes.save(CourseClass("AT18A", "2026-2027", "301", teacher.id!!, clock.instant(), schedule = ALL_WEEK_SCHEDULE)).id!!
        members.save(ClassMember(classId, student.id!!))
        teacherToken = login("gv01")
        studentToken = login("sv01")
        key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        post("/api/devices", mapOf("publicKey" to Base64.getEncoder().encodeToString(key.public.encoded), "name" to "Pixel"), studentToken)
            .andExpect(status().isOk)
    }

    @Test
    fun `bat cau hinh thi may bat Developer Options bi tu choi va co audit`() {
        val qr = openSessionAndGetQr()
        checkIn(qr, developerOptions = true)
            .andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("DEVELOPER_OPTIONS"))
        assertThat(jdbc.queryForList("SELECT details::jsonb ->> 'reason' FROM audit_logs WHERE action = 'CHECKIN_REJECTED'", String::class.java))
            .containsExactly("DEVELOPER_OPTIONS")
        // Tắt Developer Options thì điểm danh được (root/emulator không bị chặn vì đã tắt cấu hình đó)
        checkIn(qr, developerOptions = false).andExpect(status().isOk)
    }

    private fun openSessionAndGetQr(): String {
        val body = mapOf(
            "durationMinutes" to 15, "lateAfterMinutes" to 10, "requireLocation" to true,
            "latitude" to classLat, "longitude" to classLng, "radiusMeters" to 100,
        )
        val id = json<Int>(post("/api/classes/$classId/sessions", body, teacherToken).andExpect(status().isCreated), "$.id")
        return json(get("/api/sessions/$id/code", teacherToken), "$.qrToken")
    }

    private fun checkIn(qr: String, developerOptions: Boolean): ResultActions {
        val lat = classLat + 0.0002
        val timestamp = clock.millis()
        val message = listOf(
            "KSTUDY-CHECKIN-V1", qr, "",
            String.format(Locale.ROOT, "%.7f", lat), String.format(Locale.ROOT, "%.7f", classLng), timestamp.toString(),
        ).joinToString("\n")
        val signature = Base64.getEncoder().encodeToString(
            Signature.getInstance("SHA256withECDSA").run { initSign(key.private); update(message.toByteArray()); sign() },
        )
        val body = mapOf(
            "qrToken" to qr, "latitude" to lat, "longitude" to classLng, "accuracyMeters" to 10.0,
            "mockLocation" to false, "rooted" to true, "emulator" to false, "developerOptions" to developerOptions,
            "timestamp" to timestamp, "signature" to signature,
        )
        return post("/api/attendance/check-in", body, studentToken)
    }
}
