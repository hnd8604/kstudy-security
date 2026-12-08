package vn.edu.actvn.kstudy.api.common

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.assertj.core.api.Assertions.assertThat
import org.hibernate.exception.ConstraintViolationException
import org.hibernate.exception.DataException
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.user.Role
import java.sql.SQLException

// Thuần đơn vị (không cần Spring/DB) cho GlobalExceptionHandler: SQLState 22021 -> 400 và log không chứa giá trị khóa (R14).
class GlobalExceptionHandlerUnitTest {
    private val handler = GlobalExceptionHandler()

    private fun <T> captureLogs(block: () -> T): Pair<T, List<String>> {
        val logger = LoggerFactory.getLogger(GlobalExceptionHandler::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        val oldLevel = logger.level
        logger.level = Level.ALL
        logger.addAppender(appender)
        try {
            val result = block()
            return result to appender.list.map { it.formattedMessage + (it.throwableProxy?.message?.let { m -> " | $m" } ?: "") }
        } finally {
            logger.detachAppender(appender)
            logger.level = oldLevel
        }
    }

    @Test
    fun `vi pham rang buoc - chi log ten rang buoc va SQLState, khong log message co gia tri khoa`() {
        val pg = SQLException(
            "ERROR: duplicate key value violates unique constraint \"uq_leave_one_pending_per_session\"\n  Detail: Key (student_id, session_id)=(4242, 7777) already exists.",
            "23505",
        )
        val e = DataIntegrityViolationException("could not execute statement", ConstraintViolationException("x", pg, "uq_leave_one_pending_per_session"))

        val (response, logs) = captureLogs { handler.handleConstraint(e) }

        assertThat(response.statusCode.value()).isEqualTo(409)
        assertThat(response.body!!.code).isEqualTo("CONFLICT")
        val log = logs.joinToString("\n")
        assertThat(log).contains("uq_leave_one_pending_per_session", "23505")
        assertThat(log).doesNotContain("4242", "7777", "Key (", "already exists", "Detail")
        assertThat(response.body.toString()).doesNotContain("4242", "uq_leave")
    }

    // Info: handleOther từng log cả stack trace kèm message của mọi nguyên nhân; message của lỗi Postgres/Hibernate có thể chứa dữ liệu người dùng
    // ("Failing row contains (12, <lý do nghỉ>...)"). Nay chỉ log kiểu ngoại lệ và vị trí trong mã.
    @Test
    fun `loi khong mong muon - log khong chua message (co the chua dong du lieu nguoi dung), response van gon`() {
        val secret = "Failing row contains (12, 'Em bi benh ung thu giai doan 3', 77)"
        val e = RuntimeException("loi ngoai", java.sql.SQLException(secret, "23502"))

        val (response, logs) = captureLogs { handler.handleOther(e) }

        assertThat(response.statusCode.value()).isEqualTo(500)
        assertThat(response.body!!.code).isEqualTo("INTERNAL_ERROR")
        val log = logs.joinToString("\n")
        assertThat(log).contains("RuntimeException", "SQLException")
        assertThat(log).doesNotContain("Failing row", "ung thu", "loi ngoai", secret)
    }

    @Test
    fun `SQLState 22021 (ky tu NUL) tra 400 INVALID_INPUT thay vi 409, khong log gia tri`() {
        val pg = SQLException("ERROR: invalid byte sequence for encoding \"UTF8\": 0x00 (gia-tri-bi-mat-98765)", "22021")
        val e = DataIntegrityViolationException("could not execute statement", DataException("x", pg))

        val (response, logs) = captureLogs { handler.handleConstraint(e) }

        assertThat(response.statusCode.value()).isEqualTo(400)
        assertThat(response.body!!.code).isEqualTo("INVALID_INPUT")
        assertThat(logs.joinToString("\n")).contains("22021").doesNotContain("98765", "gia-tri-bi-mat")
    }

    @Test
    fun `ngoai le khong co JDBCException van tra 409 va khong ghi message goc`() {
        val e = DataIntegrityViolationException("Key (email)=(a@b.c) already exists")
        val (response, logs) = captureLogs { handler.handleConstraint(e) }
        assertThat(response.statusCode.value()).isEqualTo(409)
        assertThat(logs.joinToString("\n")).doesNotContain("a@b.c", "Key (")
    }
}

// 22021 lọt tới DB qua tham số tìm kiếm (không có DTO @Pattern): kết quả phải là 400 JSON gọn, không 409, không 500.
class NulParameterTest : IntegrationTest() {
    @Test
    fun `tim kiem nguoi dung voi ky tu NUL trong q tra 400 INVALID_INPUT, khong 409 khong 500, khong lo SQL`() {
        createUser("admin", Role.ADMIN)
        val token = login("admin")
        val r = mockMvc.perform(
            MockMvcRequestBuilders.get("/api/admin/users").param("q", "a\u0000b").header("Authorization", "Bearer $token")
        ).andReturn().response
        assertThat(r.status).describedAs(r.getContentAsString(Charsets.UTF_8)).isEqualTo(400)
        val body = r.getContentAsString(Charsets.UTF_8)
        assertThat(body).contains("INVALID_INPUT").doesNotContain("SELECT", "hibernate", "Exception", "users")
    }
}
