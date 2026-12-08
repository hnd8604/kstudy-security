package vn.edu.actvn.kstudy.api.leave

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpMethod
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.audit.AuditService
import vn.edu.actvn.kstudy.api.classroom.ClassMember
import vn.edu.actvn.kstudy.api.classroom.ClassMemberRepository
import vn.edu.actvn.kstudy.api.classroom.CourseClass
import vn.edu.actvn.kstudy.api.classroom.CourseClassRepository
import vn.edu.actvn.kstudy.api.user.Role
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries

// Nền chung cho các test TẤN CÔNG module Đơn xin nghỉ (LeaveRequestTest là bộ test chức năng, giữ nguyên).
// Dữ liệu mẫu:
//   Lớp A (AT18A, giảng viên gv01): sinh viên sv01 (AT1), sv02 (AT2)
//   Lớp B (AT18B, giảng viên gv02): sinh viên sv04 (BT4)
//   sv03 không học lớp nào; admin.
abstract class LeaveAttackTestBase : IntegrationTest() {
    @Autowired lateinit var classes: CourseClassRepository
    @Autowired lateinit var members: ClassMemberRepository
    @Autowired lateinit var auditService: AuditService
    @Value("\${app.storage.dir}") lateinit var storageDir: String

    var classId = 0L
    var otherClassId = 0L
    var teacherId = 0L
    var otherTeacherId = 0L
    var studentId = 0L
    var classmateId = 0L
    var otherStudentId = 0L
    lateinit var teacher: String
    lateinit var otherTeacher: String
    lateinit var student: String
    lateinit var classmate: String
    lateinit var outsider: String
    lateinit var otherStudent: String
    lateinit var admin: String

    val reason = "Em bị sốt xuất huyết, có giấy của bệnh viện"
    val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + "SECRET-MARKER-NOI-DUNG-ANH".toByteArray()
    val pdf = "%PDF-1.4\nSECRET-MARKER-PDF\n%%EOF".toByteArray()
    val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + "JFIF-SECRET-MARKER".toByteArray()

    @BeforeEach
    fun setUpLeaveFixture() {
        cleanStorage()
        val gv1 = createUser("gv01", Role.TEACHER)
        val gv2 = createUser("gv02", Role.TEACHER)
        createUser("admin", Role.ADMIN)
        val sv1 = createUser("sv01", Role.STUDENT, "AT1")
        val sv2 = createUser("sv02", Role.STUDENT, "AT2")
        createUser("sv03", Role.STUDENT, "AT3")
        val sv4 = createUser("sv04", Role.STUDENT, "BT4")
        classId = classes.save(CourseClass("AT18A", "2026-2027", "301", gv1.id!!, clock.instant(), schedule = ALL_WEEK_SCHEDULE)).id!!
        otherClassId = classes.save(CourseClass("AT18B", "2026-2027", "302", gv2.id!!, clock.instant(), schedule = ALL_WEEK_SCHEDULE)).id!!
        members.saveAll(listOf(ClassMember(classId, sv1.id!!), ClassMember(classId, sv2.id!!), ClassMember(otherClassId, sv4.id!!)))
        teacherId = gv1.id!!; otherTeacherId = gv2.id!!
        studentId = sv1.id!!; classmateId = sv2.id!!; otherStudentId = sv4.id!!
        teacher = login("gv01"); otherTeacher = login("gv02"); admin = login("admin")
        student = login("sv01"); classmate = login("sv02"); outsider = login("sv03"); otherStudent = login("sv04")
    }

    @AfterEach
    fun cleanStorage() {
        Path.of(storageDir).toFile().deleteRecursively()
    }

    // ---- kết quả đã đọc xong (an toàn để mang ra khỏi thread) ----

    class Reply(val status: Int, val body: String, val headers: Map<String, String?>) {
        val code: String? get() = runCatching { JsonPath.read<String>(body, "$.code") }.getOrNull()
        override fun toString() = "HTTP $status $body"
    }

    fun ResultActions.reply(): Reply {
        val r = andReturn().response
        return Reply(r.status, r.getContentAsString(Charsets.UTF_8), r.headerNames.associateWith { r.getHeader(it) })
    }

    fun ResultActions.bodyText(): String = andReturn().response.getContentAsString(Charsets.UTF_8)

    fun ResultActions.bodyMap(): Map<String, Any?> = JsonPath.read(bodyText(), "$")

    // ---- gọi API ----

    class Upload(val name: String, val bytes: ByteArray, val contentType: String)

    fun file(name: String, bytes: ByteArray, contentType: String = "application/octet-stream") = Upload(name, bytes, contentType)

    fun session(sessionId: Long) = mapOf("reason" to reason, "sessionId" to sessionId)

    fun submit(classId: Long, data: Map<String, Any?>, token: String, vararg files: Upload): ResultActions {
        val builder = MockMvcRequestBuilders.multipart("/api/classes/$classId/leave-requests")
            .file(MockMultipartFile("data", null, "application/json", mapper.writeValueAsBytes(data)))
            .header("Authorization", "Bearer $token")
        files.forEach { builder.file(MockMultipartFile("files", it.name, it.contentType, it.bytes)) }
        return mockMvc.perform(builder)
    }

    fun call(method: HttpMethod, url: String, token: String? = null): ResultActions =
        mockMvc.perform(MockMvcRequestBuilders.request(method, url).apply { if (token != null) header("Authorization", "Bearer $token") })

    // Mỗi lớp chỉ có một phiên mở: phiên đang mở (nếu có) được đóng trước, nên sinh viên chưa điểm danh ở phiên cũ thành ABSENT
    fun openSession(forClass: Long = classId, token: String = teacher): Long {
        jdbc.queryForList("SELECT id FROM attendance_sessions WHERE class_id = ? AND closed_at IS NULL", Long::class.java, forClass)
            .forEach { post("/api/sessions/$it/close", token = token).andExpect(status().isOk) }
        val body = mapOf("durationMinutes" to 15, "lateAfterMinutes" to 10, "requireLocation" to false, "radiusMeters" to 100)
        return json<Int>(post("/api/classes/$forClass/sessions", body, token).andExpect(status().isCreated), "$.id").toLong()
    }

    // Gửi đơn (phải thành công) và trả về id đơn
    fun createRequest(token: String, data: Map<String, Any?>, vararg files: Upload, forClass: Long = classId): Long =
        json<Int>(submit(forClass, data, token, *files).andExpect(status().isCreated), "$.id").toLong()

    fun attendanceStatus(sessionId: Long, studentId: Long): String? =
        jdbc.queryForList("SELECT status FROM attendance_records WHERE session_id = ? AND student_id = ?", String::class.java, sessionId, studentId).firstOrNull()

    fun count(sql: String, vararg args: Any): Long = jdbc.queryForObject(sql, Long::class.java, *args)!!

    fun requestStatus(id: Long): String = jdbc.queryForObject("SELECT status FROM leave_requests WHERE id = ?", String::class.java, id)!!

    fun filesOnDisk(): List<Path> {
        val dir = Path.of(storageDir)
        return if (dir.exists()) dir.listDirectoryEntries() else emptyList()
    }

    // ---- đồng thời ----

    // Cho mọi task xuất phát cùng một lúc (chốt chặn bằng CountDownLatch) để tăng khả năng tranh chấp thật.
    // Kết quả KHÔNG phụ thuộc thứ tự thực thi: mọi assert phía gọi chỉ kiểm tra bất biến, nên không flaky.
    fun <T> runConcurrently(tasks: List<() -> T>): List<T> {
        val pool = Executors.newFixedThreadPool(tasks.size)
        try {
            val ready = CountDownLatch(tasks.size)
            val go = CountDownLatch(1)
            val futures = tasks.map { task -> pool.submit(Callable { ready.countDown(); go.await(); task() }) }
            assertThat(ready.await(30, TimeUnit.SECONDS)).describedAs("các thread chưa sẵn sàng").isTrue()
            go.countDown()
            return futures.map { it.get(90, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }

    // ---- kiểm tra header tải về ----

    fun assertSafeDownload(r: MockHttpServletResponse, expectedMime: String) {
        assertThat(r.status).isEqualTo(200)
        assertThat(r.getHeader("Content-Type")).isEqualTo(expectedMime)
        assertThat(r.getHeader("Content-Type")!!.lowercase()).doesNotContain("html", "xml", "javascript", "svg", "text/")
        assertThat(r.getHeader("X-Content-Type-Options")).isEqualTo("nosniff")
        assertThat(r.getHeader("Cache-Control")).containsIgnoringCase("no-store")
        assertThat(r.getHeader("Content-Disposition")).startsWith("attachment")
        assertThat(r.getHeader("Content-Security-Policy")).contains("default-src 'none'")
        assertThat(r.getHeader("Content-Length")).isEqualTo(r.contentAsByteArray.size.toString())
    }
}
