package vn.edu.actvn.kstudy.api.common

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.TestPropertySource
import vn.edu.actvn.kstudy.api.leave.LeaveAttackTestBase

// Bộ phân tích multipart do RequestBodyGuardFilter tự viết (GuardedRequest.parseParts) thay Tomcat, nên các lỗi định dạng multipart phải được đổi đúng sang 4xx như Tomcat/Spring
// từng làm, không rơi xuống handleOther (500 INTERNAL_ERROR kèm log "Lỗi không mong muốn"). Chỉ sinh viên đã đăng nhập tới được đường này (multipart ở nơi khác bị 415).
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = ["server.tomcat.connection-timeout=20s"])
class MalformedMultipartTest : LeaveAttackTestBase() {
    @Value("\${local.server.port}") var port = 0

    private fun send(contentType: String, body: ByteArray, from: String): RawResponse {
        RawConnection.open(port, from = from, soTimeoutMillis = 15_000).use { c ->
            c.send(
                "POST /api/classes/$classId/leave-requests HTTP/1.1\r\nHost: l\r\nAuthorization: Bearer $student\r\nConnection: close\r\n" +
                    "Content-Type: $contentType\r\nContent-Length: ${body.size}\r\n\r\n"
            )
            c.send(body)
            return c.readResponse() ?: error("không nhận được response")
        }
    }

    private fun assert4xxClean(r: RawResponse) {
        assertThat(r.status).describedAs("multipart hỏng phải là lỗi của client (4xx), không phải 500: $r").isBetween(400, 499)
        assertThat(JsonPath.read<String>(r.body, "$.code")).isNotBlank()
        assertThat(r.body).doesNotContain("Exception", "org.apache", "FileUpload", "jakarta")
        assertThat(count("SELECT count(*) FROM leave_requests")).describedAs("không tạo đơn").isZero()
    }

    @Test
    fun `multipart khong co boundary tra 4xx co ma loi, khong 500`() = assert4xxClean(send("multipart/form-data", "abc".toByteArray(), "127.0.0.41"))

    @Test
    fun `multipart co boundary nhung than khong dung dinh dang tra 4xx, khong 500`() =
        assert4xxClean(send("multipart/form-data; boundary=xyz", "day khong phai multipart".toByteArray(), "127.0.0.42"))

    @Test
    fun `header cua mot phan dai hon 512 byte tra 4xx, khong 500`() {
        val longHeader = "X-Padding: " + "a".repeat(800)
        val body = ("--xyz\r\nContent-Disposition: form-data; name=\"data\"\r\n$longHeader\r\n\r\n{}\r\n--xyz--\r\n").toByteArray()
        assert4xxClean(send("multipart/form-data; boundary=xyz", body, "127.0.0.43"))
    }

    @Test
    fun `phan data khong phai JSON tra 4xx, khong 500, khong tao don`() {
        val body = ("--xyz\r\nContent-Disposition: form-data; name=\"data\"; filename=\"d.json\"\r\nContent-Type: application/json\r\n\r\nkhong phai json\r\n--xyz--\r\n").toByteArray()
        assert4xxClean(send("multipart/form-data; boundary=xyz", body, "127.0.0.44"))
    }

    @Test
    fun `thieu phan data tra 4xx, khong 500`() {
        val body = ("--xyz\r\nContent-Disposition: form-data; name=\"files\"; filename=\"a.png\"\r\nContent-Type: image/png\r\n\r\nPNG\r\n--xyz--\r\n").toByteArray()
        assert4xxClean(send("multipart/form-data; boundary=xyz", body, "127.0.0.45"))
    }
}
